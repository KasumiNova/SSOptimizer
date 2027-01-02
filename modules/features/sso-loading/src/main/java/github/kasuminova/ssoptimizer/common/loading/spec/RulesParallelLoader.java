package github.kasuminova.ssoptimizer.common.loading.spec;

import com.fs.starfarer.api.campaign.rules.Option;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.Pair;
import com.fs.starfarer.campaign.rules.Operator;
import com.fs.starfarer.campaign.rules.Rule;
import com.fs.starfarer.campaign.rules.RuleExpression;
import com.fs.starfarer.loading.scripts.ScriptStore;
import github.kasuminova.ssoptimizer.common.concurrent.StartupWorkers;
import org.apache.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 并行解析 {@code rules.csv} 行并按原始行序注册到 {@code Rules} 规则表。
 * 消除了行内循环反复触发的正则编译、{@code CountingMap} 装箱计数以及同触发器下的 O(N^2) 重名扫描。
 */
public final class RulesParallelLoader {

    private static final Logger        LOGGER   = Logger.getLogger(RulesParallelLoader.class);
    private static final AtomicBoolean REPORTED = new AtomicBoolean();

    private static final int CHUNK_SIZE         = 128;
    private static final int PARALLEL_THRESHOLD = CHUNK_SIZE * 2;

    private static final String MULTIPLE_USES          = new String();
    private static final String TEXT_VARIANT_DELIMITER = "\nOR\n";

    private RulesParallelLoader() {
    }

    public static void loadRulesIntoSets(final JSONArray rows,
                                         final Map<String, Collection<Rule>> rulesByTrigger,
                                         final @Nullable List<Pair<Rule, String>> perFileRules,
                                         final @Nullable Logger log)
            throws JSONException {
        loadRulesInternal(rows, rulesByTrigger, perFileRules, true,
                log != null && log.isInfoEnabled() ? log::info : null);
    }

    public static void loadRulesIntoLists(final JSONArray rows,
                                          final Map<String, Collection<Rule>> rulesByTrigger,
                                          final @Nullable Logger log)
            throws JSONException {
        loadRulesInternal(rows, rulesByTrigger, null, false,
                log != null && log.isInfoEnabled() ? log::info : null);
    }

    static void loadRulesInternal(final JSONArray rows,
                                  final Map<String, Collection<Rule>> rulesByTrigger,
                                  final @Nullable List<Pair<Rule, String>> perFileRules,
                                  final boolean useLinkedHashSet,
                                  final @Nullable Consumer<String> infoLogger)
            throws JSONException {
        final int totalRows = rows.length();
        if (totalRows == 0) {
            return;
        }
        if (REPORTED.compareAndSet(false, true)) {
            LOGGER.debug("[SSOptimizer] Parallel rules.csv loader active (rows=" + totalRows
                    + ", mode=" + (useLinkedHashSet ? "set" : "list") + ")");
        }

        final List<ChunkResult> chunks;
        final BooleanSupplier aborted = SpecLoadScheduler.currentAbortSignal();
        if (totalRows < PARALLEL_THRESHOLD || StartupWorkers.isStartupWorkerThread()) {
            final ChunkResult single = new ChunkResult(0, totalRows);
            parseChunk(rows, single, aborted);
            chunks = List.of(single);
        } else {
            // 在 SpecDag 线程先行构建命令类快照，避免各工作槽位在 StartupWorkers 上并发等待或退回串行扫描。
            RuleCommandClassResolver.warmUpFromSettings();

            final int chunkCount = (totalRows + CHUNK_SIZE - 1) / CHUNK_SIZE;
            chunks = new ArrayList<>(chunkCount);
            for (int start = 0; start < totalRows; start += CHUNK_SIZE) {
                chunks.add(new ChunkResult(start, Math.min(start + CHUNK_SIZE, totalRows)));
            }

            final int defaultWorkers = StartupWorkers.defaultParallelism();
            // 占用 3/4 StartupWorkers 槽位加速关键路径 rules，同时保留余量给同期后台预热任务。
            final int maxWorkers = Math.max(2, (defaultWorkers * 3) / 4);
            StartupWorkers.forEachBounded(
                    chunks,
                    maxWorkers,
                    aborted,
                    chunk -> parseChunk(rows, chunk, aborted)
            );
            if (aborted.getAsBoolean()) {
                throw new SpecLoadScheduler.TaskAbortedException("Spec loading aborted while loading rules");
            }
        }

        final Map<String, Set<String>> seenIdsByTrigger = new HashMap<>(256);
        final Map<String, String> globalVarUsage = new HashMap<>(Math.max(256, totalRows));

        for (int c = 0; c < chunks.size(); c++) {
            final ChunkResult chunk = chunks.get(c);
            final List<ParsedRule> parsedRules = chunk.rules;
            for (int i = 0; i < parsedRules.size(); i++) {
                final ParsedRule entry = parsedRules.get(i);
                if (infoLogger != null) {
                    infoLogger.accept("Loading rule: " + entry.id);
                }

                Collection<Rule> bucket = rulesByTrigger.get(entry.trigger);
                Set<String> seenIds = seenIdsByTrigger.get(entry.trigger);
                if (seenIds == null) {
                    seenIds = new HashSet<>(bucket != null ? Math.max(16, bucket.size() * 2) : 16);
                    if (bucket != null) {
                        for (final Rule existing : bucket) {
                            seenIds.add(existing.getId());
                        }
                    }
                    seenIdsByTrigger.put(entry.trigger, seenIds);
                }
                if (!seenIds.add(entry.id)) {
                    throw new RuntimeException("Duplicate rule id: " + entry.id);
                }

                if (entry.scriptClasses != null) {
                    for (int s = 0; s < entry.scriptClasses.size(); s++) {
                        ScriptStore.registerScriptClass(entry.scriptClasses.get(s));
                    }
                }

                if (bucket == null) {
                    bucket = useLinkedHashSet ? new LinkedHashSet<>() : new ArrayList<>();
                    rulesByTrigger.put(entry.trigger, bucket);
                }
                bucket.add(entry.rule);
                if (perFileRules != null) {
                    perFileRules.add(new Pair<>(entry.rule, entry.trigger));
                }
            }

            if (chunk.failure != null) {
                rethrowChunkFailure(chunk.failure);
            }

            mergeVariableUsage(globalVarUsage, chunk.varUsage);
        }

        final List<String> singleUseVars = collectSingleUseVariables(globalVarUsage);
        for (int i = 0; i < singleUseVars.size(); i++) {
            final String key = singleUseVars.get(i);
            System.out.println("WARNING: variable [" + key + "] only used once; rule id: ["
                    + globalVarUsage.get(key) + "]");
        }
    }

    private static void parseChunk(final JSONArray rows,
                                   final ChunkResult chunk,
                                   final BooleanSupplier aborted) {
        final List<ParsedRule> rules = chunk.rules;
        final Map<String, String> varUsage = chunk.varUsage;
        for (int i = chunk.start; i < chunk.end; i++) {
            if (aborted.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                return;
            }
            try {
                final ParsedRule parsed = parseRow(rows.getJSONObject(i), varUsage);
                if (parsed != null) {
                    rules.add(parsed);
                }
            } catch (final JSONException | RuntimeException e) {
                chunk.failure = e;
                return;
            }
        }
    }

    private static @Nullable ParsedRule parseRow(final JSONObject row, final Map<String, String> varUsage) throws JSONException {
        final String id = row.getString("id");
        if (id.startsWith("#")) {
            return null;
        }
        final String trigger = row.getString("trigger");
        final String conditions = stripCrAndTrim(row.getString("conditions"));
        final Rule rule = new Rule(id, trigger, replaceNewlinesWithSpaces(conditions));

        parseConditions(id, conditions, rule, varUsage);

        final String text = row.optString("text", null);
        if (text != null) {
            splitTextVariants(stripTrailingRegexWhitespace(text), rule.getText());
        }

        final String options = stripCrAndTrim(row.getString("options"));
        parseOptions(id, options, rule);

        final String script = stripCrAndTrim(row.getString("script"));
        final List<String> scriptClasses = parseScript(id, script, rule, varUsage);

        return new ParsedRule(id, trigger, rule, scriptClasses);
    }

    private static void parseConditions(final String ruleId,
                                        final String conditions,
                                        final Rule rule,
                                        final Map<String, String> varUsage) {
        final List<RuleExpression> target = rule.getConditions();
        forEachActiveExpressionLine(conditions, trimmed -> {
            final RuleExpression exp = new RuleExpression(trimmed);
            target.add(exp);
            if (exp.getOperatorEnum() == Operator.ASSIGNMENT) {
                throw new RuntimeException("rule [" + ruleId
                        + "] has = ('assignment') operator in its conditions, this is most likely an error");
            }
            collectExpressionVariables(exp, ruleId, varUsage);
        });
    }

    private static void parseOptions(final String ruleId, final String options, final Rule rule) {
        if (options.isEmpty()) {
            return;
        }
        final List<Option> target = rule.getOptions();
        final int len = options.length();
        int lineStart = 0;
        while (lineStart <= len) {
            int lineEnd = options.indexOf('\n', lineStart);
            if (lineEnd < 0) {
                lineEnd = len;
            }
            if (lineEnd > lineStart) {
                final int firstNonWs = skipLeadingAsciiWhitespace(options, lineStart, lineEnd);
                if (firstNonWs >= lineEnd || options.charAt(firstNonWs) != '#') {
                    target.add(parseOptionLine(ruleId, options.substring(lineStart, lineEnd)));
                }
            }
            lineStart = lineEnd + 1;
        }
    }

    private static @Nullable List<String> parseScript(final String ruleId,
                                                      final String script,
                                                      final Rule rule,
                                                      final Map<String, String> varUsage) {
        if (script.isEmpty()) {
            return null;
        }
        final List<RuleExpression> target = rule.getScript();
        final List<String> scriptClasses = new ArrayList<>(4);
        forEachActiveExpressionLine(script, trimmed -> {
            final RuleExpression exp = new RuleExpression(trimmed);
            target.add(exp);
            if (exp.getOperatorEnum() == Operator.EQUAL) {
                throw new RuntimeException("rule [" + ruleId
                        + "] has == ('equals') operator in its script, this is most likely an error");
            }
            final String commandClass = exp.getCommandClass();
            if (commandClass != null) {
                scriptClasses.add(commandClass);
            }
            collectExpressionVariables(exp, ruleId, varUsage);
        });
        return scriptClasses.isEmpty() ? null : scriptClasses;
    }

    /**
     * 按原版 {@code text.split("\\n")} + {@code line.isEmpty()} + {@code line.trim().startsWith("#")} 语义遍历有效表达式行。
     * 注意纯空白行（{@code line.isEmpty() == false}）会以空串传给回调，保留原版抛 {@code RuleException} 的行为。
     */
    static void forEachActiveExpressionLine(final String text, final Consumer<String> consumer) {
        if (text.isEmpty()) {
            return;
        }
        final int len = text.length();
        int lineStart = 0;
        while (lineStart <= len) {
            int lineEnd = text.indexOf('\n', lineStart);
            if (lineEnd < 0) {
                lineEnd = len;
            }
            if (lineEnd > lineStart) {
                final String trimmed = trimSlice(text, lineStart, lineEnd);
                if (!trimmed.startsWith("#")) {
                    consumer.accept(trimmed);
                }
            }
            lineStart = lineEnd + 1;
        }
    }

    private static void collectExpressionVariables(final RuleExpression exp,
                                                   final String ruleId,
                                                   final Map<String, String> varUsage) {
        final Misc.Token first = exp.getFirst();
        if (first != null && first.isVariable()) {
            recordVariableUsage(varUsage, first.string, ruleId);
        }
        final Misc.Token second = exp.getSecond();
        if (second != null && second.isVariable()) {
            recordVariableUsage(varUsage, second.string, ruleId);
        }
        final List<Misc.Token> params = exp.getCommandParams();
        if (params != null) {
            for (int i = 0; i < params.size(); i++) {
                final Misc.Token token = params.get(i);
                if (token.isVariable()) {
                    recordVariableUsage(varUsage, token.string, ruleId);
                }
            }
        }
    }

    static String stripCrAndTrim(final String raw) {
        if (raw.indexOf('\r') < 0) {
            return raw.trim();
        }
        final int len = raw.length();
        final StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            final char c = raw.charAt(i);
            if (c != '\r') {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }

    static String replaceNewlinesWithSpaces(final String text) {
        return text.indexOf('\n') < 0 ? text : text.replace('\n', ' ');
    }

    /**
     * 与 Java 默认正则 {@code \s+$}（匹配空格、制表、换行、回车、换页与垂直制表符）等价。
     */
    static String stripTrailingRegexWhitespace(final String text) {
        int end = text.length();
        while (end > 0 && isRegexWhitespace(text.charAt(end - 1))) {
            end--;
        }
        return end == text.length() ? text : text.substring(0, end);
    }

    private static boolean isRegexWhitespace(final char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == '\u000B';
    }

    /**
     * 与 {@code text.split("\nOR\n")}（limit=0）语义完全一致。
     */
    static void splitTextVariants(final String text, final List<String> out) {
        int idx = text.indexOf(TEXT_VARIANT_DELIMITER);
        if (idx < 0) {
            out.add(text);
            return;
        }
        final List<String> parts = new ArrayList<>(4);
        int start = 0;
        while (idx >= 0) {
            parts.add(text.substring(start, idx));
            start = idx + TEXT_VARIANT_DELIMITER.length();
            idx = text.indexOf(TEXT_VARIANT_DELIMITER, start);
        }
        parts.add(text.substring(start));

        int count = parts.size();
        while (count > 0 && parts.get(count - 1).isEmpty()) {
            count--;
        }
        for (int i = 0; i < count; i++) {
            out.add(parts.get(i));
        }
    }

    /**
     * 与原版 {@code line.split(Pattern.quote(":"))}（limit=0）的选项切分及校验完全一致。
     */
    static Option parseOptionLine(final String ruleId, final String line) {
        final List<String> parts = splitColonLimitZero(line);
        final Option option = new Option();
        if (parts.size() == 2) {
            option.order = 0f;
            option.id = parts.get(0);
            option.text = parts.get(1);
        } else {
            option.order = Float.parseFloat(parts.get(0));
            option.id = parts.get(1);
            option.text = parts.get(2);
        }
        if (option.id.startsWith("$")) {
            throw new RuntimeException("Option id starts with $ for rule [" + ruleId + "], this is likely a typo");
        }
        return option;
    }

    static List<String> splitColonLimitZero(final String line) {
        final int first = line.indexOf(':');
        if (first < 0) {
            return List.of(line);
        }
        final List<String> parts = new ArrayList<>(4);
        int start = 0;
        int colon = first;
        while (colon >= 0) {
            parts.add(line.substring(start, colon));
            start = colon + 1;
            colon = line.indexOf(':', start);
        }
        parts.add(line.substring(start));

        int count = parts.size();
        while (count > 0 && parts.get(count - 1).isEmpty()) {
            count--;
        }
        return count == parts.size() ? parts : parts.subList(0, count);
    }

    static void recordVariableUsage(final Map<String, String> usage, final String rawVariable, final String ruleId) {
        final String varName = rawVariable.indexOf("entity.") >= 0
                ? rawVariable.replace("entity.", "")
                : rawVariable;
        if (varName.indexOf("tag:") >= 0 || varName.indexOf("$market.mc:") >= 0) {
            return;
        }
        final String existing = usage.get(varName);
        if (existing == MULTIPLE_USES) {
            return;
        }
        usage.put(varName, existing == null ? ruleId : MULTIPLE_USES);
    }

    static void mergeVariableUsage(final Map<String, String> target, final Map<String, String> partial) {
        for (final Map.Entry<String, String> entry : partial.entrySet()) {
            final String key = entry.getKey();
            final String existing = target.get(key);
            if (existing == MULTIPLE_USES) {
                continue;
            }
            if (existing == null) {
                target.put(key, entry.getValue());
            } else {
                target.put(key, MULTIPLE_USES);
            }
        }
    }

    static List<String> collectSingleUseVariables(final Map<String, String> usage) {
        final List<String> result = new ArrayList<>();
        for (final Map.Entry<String, String> entry : usage.entrySet()) {
            if (entry.getValue() != MULTIPLE_USES) {
                result.add(entry.getKey());
            }
        }
        Collections.sort(result);
        return result;
    }

    private static String trimSlice(final String s, final int start, final int end) {
        int left = start;
        int right = end;
        while (left < right && s.charAt(left) <= ' ') {
            left++;
        }
        while (right > left && s.charAt(right - 1) <= ' ') {
            right--;
        }
        return left == right ? "" : s.substring(left, right);
    }

    private static int skipLeadingAsciiWhitespace(final String s, final int start, final int end) {
        int left = start;
        while (left < end && s.charAt(left) <= ' ') {
            left++;
        }
        return left;
    }

    private static void rethrowChunkFailure(final Throwable failure) throws JSONException {
        if (failure instanceof JSONException jsonException) {
            throw jsonException;
        }
        if (failure instanceof RuntimeException runtimeException) {
            throw runtimeException;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        throw new RuntimeException(failure);
    }

    private static final class ParsedRule {

        final String id;
        final String trigger;
        final Rule   rule;

        final @Nullable List<String> scriptClasses;

        ParsedRule(final String id, final String trigger, final Rule rule, final @Nullable List<String> scriptClasses) {
            this.id = id;
            this.trigger = trigger;
            this.rule = rule;
            this.scriptClasses = scriptClasses;
        }

    }

    private static final class ChunkResult {

        final int start;
        final int end;
        @Nullable
        Throwable failure;

        final List<ParsedRule>    rules;
        final Map<String, String> varUsage;

        ChunkResult(final int start, final int end) {
            this.start = start;
            this.end = end;
            this.rules = new ArrayList<>(end - start);
            this.varUsage = new HashMap<>(Math.max(32, (end - start) * 2));
        }

    }

}
