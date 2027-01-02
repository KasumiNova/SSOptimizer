package github.kasuminova.ssoptimizer.common.diagnostics.crash;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import github.kasuminova.ssoptimizer.api.mod.SsoModCatalogQuery;
import github.kasuminova.ssoptimizer.api.mod.SsoModMetadata;
import github.kasuminova.ssoptimizer.api.mod.SsoModRecord;
import github.kasuminova.ssoptimizer.bootstrap.ServiceRegistry;
import github.kasuminova.ssoptimizer.common.config.ConfigOption;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.diagnostics.FreezeReportFormatter;
import github.kasuminova.ssoptimizer.common.diagnostics.RenderHealthSnapshot;
import github.kasuminova.ssoptimizer.common.profiler.GameFlowPhase;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class CrashReportFormatter {

    private static final Logger LOGGER = Logger.getLogger(CrashReportFormatter.class);

    private static final DateTimeFormatter REPORT_TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS XXX", Locale.ROOT);

    private static final int MAX_STACK_FRAMES_PER_THROWABLE = 120;

    private static final int MAX_CAUSE_DEPTH     = 12;
    private static final int MAX_SUSPECT_CLASSES = 6;

    private CrashReportFormatter() {
    }

    public record ModDetail(
            String id,
            String name,
            String version,
            String author,
            String gameVersion,
            boolean utility,
            boolean totalConversion,
            String pluginClass
    ) {
    }

    public record ReportInput(
            Instant timestamp,
            CrashScenario scenario,
            @Nullable String stateClassName,
            @Nullable String extraSummary,
            @Nullable Throwable throwable,
            int recoveryCount,
            @Nullable Thread crashingThread,
            @Nullable Thread logicThread,
            @Nullable RenderHealthSnapshot renderHealth,
            GameFrameTelemetry.@Nullable RuntimeDiagnosticSnapshot runtime,
            FreezeReportFormatter.@Nullable CapturedThreads threads,
            @Nullable List<ModDetail> gameMods,
            @Nullable List<SsoModRecord> ssoMods,
            @Nullable String cpuModel
    ) {
    }

    public static String format(final ReportInput input) {
        final StringBuilder sb = new StringBuilder(24 * 1024);
        final Throwable error = input.throwable();
        final Thread logicThread = input.logicThread();
        final RenderHealthSnapshot renderHealth = input.renderHealth();
        final Thread renderThread = renderHealth != null ? renderHealth.renderThread() : null;
        final Thread crashingThread = input.crashingThread();
        final GameFrameTelemetry.RuntimeDiagnosticSnapshot runtime = input.runtime();
        final FreezeReportFormatter.CapturedThreads threads = input.threads();
        final String stateClassName = input.stateClassName();
        final String extraSummary = input.extraSummary();
        final String cpuModel = input.cpuModel();

        final long logicThreadId = logicThread != null ? logicThread.threadId() : -1L;
        final long renderThreadId = renderThread != null ? renderThread.threadId() : -1L;

        sb.append("================================================================================\n");
        sb.append("Starsector / SSOptimizer Crash Report\n");
        sb.append("================================================================================\n");
        sb.append("崩溃时间        : ").append(REPORT_TIMESTAMP.format(input.timestamp().atZone(ZoneId.systemDefault()))).append('\n');
        sb.append("崩溃场景        : ").append(input.scenario().displayName())
                .append(" (").append(input.scenario().name()).append(")\n");
        sb.append("可恢复性        : ").append(input.scenario().recoverable() ? "可尝试恢复" : "不可恢复").append('\n');
        sb.append("会话已恢复次数  : ").append(input.recoveryCount()).append('\n');
        if (stateClassName != null && !stateClassName.isEmpty()) {
            sb.append("触发游戏状态    : ").append(stateClassName).append('\n');
        }
        if (crashingThread != null) {
            sb.append("异常发生线程    : ").append(crashingThread.getName())
                    .append(" (#").append(crashingThread.threadId()).append(")\n");
        }
        if (runtime != null) {
            sb.append("当前遥测阶段    : ").append(formatPhase(runtime))
                    .append(" | 最新逻辑帧号: ").append(runtime.latestFrameId()).append('\n');
        }
        sb.append("异常摘要        : ").append(formatShortError(error, extraSummary)).append('\n');

        final List<String> clues = extractSuspectFrames(error);
        if (!clues.isEmpty()) {
            sb.append("堆栈首要线索    :\n");
            for (final String clue : clues) {
                sb.append("  - ").append(clue).append('\n');
            }
        }
        if (extraSummary != null && !extraSummary.isBlank()) {
            sb.append("附加说明        : ").append(extraSummary.trim()).append('\n');
        }
        sb.append('\n');

        appendExceptionSection(sb, error);
        if (runtime != null) {
            FreezeReportFormatter.appendEnvironmentSection(sb, runtime);
            if (cpuModel != null && !cpuModel.isBlank()) {
                sb.append("CPU 型号        : ").append(cpuModel).append('\n');
            }
            sb.append("进程已运行时长  : ").append(formatUptimeMillis(ManagementFactory.getRuntimeMXBean().getUptime())).append('\n');
            sb.append("工作目录        : ").append(System.getProperty("user.dir", "unknown")).append('\n');
            sb.append('\n');
            FreezeReportFormatter.appendMemoryAndRenderSection(sb, runtime, renderHealth);
        }
        appendGameModsSection(sb, input.gameMods(), runtime);
        appendSsoModsSection(sb, input.ssoMods());
        appendSsoConfigSection(sb);
        if (threads != null) {
            appendDeadlockSummary(sb, threads);
            FreezeReportFormatter.appendThreadDumpsSection(sb, logicThreadId, renderThreadId, threads);
        }
        return sb.toString();
    }

    public static String formatShortError(final @Nullable Throwable throwable, final @Nullable String extraSummary) {
        if (throwable == null) {
            return (extraSummary != null && !extraSummary.isBlank()) ? firstLine(extraSummary) : "(无异常对象)";
        }
        final Throwable root = findRootCause(throwable);
        final String primary = describeThrowable(throwable);
        if (root != throwable) {
            return primary + " | Root cause: " + describeThrowable(root);
        }
        return primary;
    }

    public static String formatStackTracePreview(final @Nullable Throwable throwable, final int maxLines) {
        if (throwable == null) {
            return "(无异常堆栈)";
        }
        final StringWriter writer = new StringWriter(2048);
        throwable.printStackTrace(new PrintWriter(writer));
        final String[] lines = writer.toString().replace("\r\n", "\n").split("\n");
        final int limit = Math.min(lines.length, Math.max(1, maxLines));
        final StringBuilder sb = new StringBuilder(limit * 80);
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(lines[i]);
        }
        if (lines.length > limit) {
            sb.append("\n... (其余 ").append(lines.length - limit).append(" 行请查看压缩包内 crash-report.txt)");
        }
        return sb.toString();
    }

    public static List<String> extractSuspectFrames(final @Nullable Throwable throwable) {
        if (throwable == null) {
            return List.of();
        }
        final Set<String> suspects = new LinkedHashSet<>();
        final Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = throwable;
        int depth = 0;
        while (current != null && depth < MAX_CAUSE_DEPTH && visited.add(current)) {
            final StackTraceElement[] stack = current.getStackTrace();
            if (stack != null) {
                for (final StackTraceElement frame : stack) {
                    if (frame == null) {
                        continue;
                    }
                    final String cls = frame.getClassName();
                    if (isFrameworkFrame(cls)) {
                        continue;
                    }
                    suspects.add(frame.toString());
                    if (suspects.size() >= MAX_SUSPECT_CLASSES) {
                        return List.copyOf(suspects);
                    }
                }
            }
            current = current.getCause();
            depth++;
        }
        return List.copyOf(suspects);
    }

    public static List<ModDetail> collectEnabledGameMods() {
        try {
            final SettingsAPI settings = Global.getSettings();
            if (settings == null) {
                return List.of();
            }
            final ModManagerAPI modManager = settings.getModManager();
            if (modManager == null) {
                return List.of();
            }
            final List<ModSpecAPI> enabled = modManager.getEnabledModsCopy();
            if (enabled == null || enabled.isEmpty()) {
                return List.of();
            }
            final List<ModDetail> result = new ArrayList<>(enabled.size());
            for (final ModSpecAPI mod : enabled) {
                if (mod == null) {
                    continue;
                }
                result.add(new ModDetail(
                        nonNull(mod.getId()),
                        nonNull(mod.getName()),
                        nonNull(mod.getVersion()),
                        nonNull(mod.getAuthor()),
                        nonNull(mod.getGameVersion()),
                        mod.isUtility(),
                        mod.isTotalConversion(),
                        nonNull(mod.getModPluginClassName())
                ));
            }
            return List.copyOf(result);
        } catch (final Throwable t) {
            LOGGER.warn("[SSOptimizer] 收集已启用游戏模组清单失败", t);
            return List.of();
        }
    }

    public static List<SsoModRecord> collectSsoMods() {
        try {
            final SsoModCatalogQuery query = ServiceRegistry.getOrNull(SsoModCatalogQuery.class);
            if (query == null) {
                return List.of();
            }
            final List<SsoModRecord> records = query.records();
            return records != null ? List.copyOf(records) : List.of();
        } catch (final Throwable t) {
            LOGGER.warn("[SSOptimizer] 收集 SSO 模组清单失败", t);
            return List.of();
        }
    }

    public static String detectCpuModel() {
        final Path cpuInfo = Path.of("/proc/cpuinfo");
        if (Files.isRegularFile(cpuInfo)) {
            try {
                for (final String line : Files.readAllLines(cpuInfo, StandardCharsets.UTF_8)) {
                    if (line.startsWith("model name")) {
                        final int colon = line.indexOf(':');
                        if (colon >= 0 && colon + 1 < line.length()) {
                            return line.substring(colon + 1).trim();
                        }
                    }
                }
            } catch (final IOException e) {
                LOGGER.debug("[SSOptimizer] 读取 /proc/cpuinfo 失败: " + e.getMessage());
            }
        }
        final String processorId = System.getenv("PROCESSOR_IDENTIFIER");
        return processorId != null ? processorId.trim() : "";
    }

    private static void appendExceptionSection(final StringBuilder sb, final @Nullable Throwable throwable) {
        sb.append("--------------------------------------------------------------------------------\n");
        sb.append("[异常堆栈详情]\n");
        sb.append("--------------------------------------------------------------------------------\n");
        if (throwable == null) {
            sb.append("(本次报告未捕获到 Java 异常对象)\n\n");
            return;
        }
        final Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        appendThrowableChain(sb, throwable, "", visited, 0);
        sb.append('\n');
    }

    private static void appendThrowableChain(final StringBuilder sb,
                                             final @Nullable Throwable current,
                                             final String prefix,
                                             final Set<Throwable> visited,
                                             final int depth) {
        if (current == null) {
            return;
        }
        if (depth >= MAX_CAUSE_DEPTH) {
            sb.append(prefix).append("... (异常链超过最大深度 ").append(MAX_CAUSE_DEPTH).append("，已截断)\n");
            return;
        }
        if (!visited.add(current)) {
            sb.append(prefix).append("[CIRCULAR REFERENCE: ").append(describeThrowable(current)).append("]\n");
            return;
        }
        sb.append(prefix).append(describeThrowable(current)).append('\n');
        final StackTraceElement[] stack = current.getStackTrace();
        if (stack != null) {
            final int limit = Math.min(stack.length, MAX_STACK_FRAMES_PER_THROWABLE);
            for (int i = 0; i < limit; i++) {
                sb.append(prefix).append("    at ").append(stack[i]).append('\n');
            }
            if (stack.length > limit) {
                sb.append(prefix).append("    ... (其余 ").append(stack.length - limit).append(" 帧已省略)\n");
            }
        }
        final Throwable[] suppressed = current.getSuppressed();
        if (suppressed != null) {
            for (final Throwable sup : suppressed) {
                sb.append(prefix).append("Suppressed: ");
                appendThrowableChain(sb, sup, prefix + "  ", visited, depth + 1);
            }
        }
        final Throwable cause = current.getCause();
        if (cause != null) {
            sb.append(prefix).append("Caused by: ");
            appendThrowableChain(sb, cause, prefix, visited, depth + 1);
        }
    }

    private static void appendGameModsSection(final StringBuilder sb,
                                              final @Nullable List<ModDetail> detailedMods,
                                              final GameFrameTelemetry.@Nullable RuntimeDiagnosticSnapshot runtime) {
        sb.append("--------------------------------------------------------------------------------\n");
        if (detailedMods != null && !detailedMods.isEmpty()) {
            sb.append("[已启用游戏模组列表] (共 ").append(detailedMods.size()).append(" 个)\n");
            sb.append("--------------------------------------------------------------------------------\n");
            for (final ModDetail mod : detailedMods) {
                sb.append("  - ").append(mod.id()).append('@').append(mod.version());
                if (!mod.name().isEmpty()) {
                    sb.append(" [").append(mod.name()).append(']');
                }
                if (!mod.author().isEmpty()) {
                    sb.append(" by ").append(mod.author());
                }
                if (!mod.gameVersion().isEmpty()) {
                    sb.append(" (game=").append(mod.gameVersion()).append(')');
                }
                if (mod.utility()) {
                    sb.append(" [utility]");
                }
                if (mod.totalConversion()) {
                    sb.append(" [totalConversion]");
                }
                sb.append('\n');
            }
            sb.append('\n');
            return;
        }
        final List<String> fallbackMods = runtime != null ? runtime.enabledMods() : List.of();
        sb.append("[已启用游戏模组列表] (共 ").append(fallbackMods.size()).append(" 个)\n");
        sb.append("--------------------------------------------------------------------------------\n");
        if (fallbackMods.isEmpty()) {
            sb.append("(无已启用模组或当前阶段不可读)\n\n");
            return;
        }
        for (final String mod : fallbackMods) {
            sb.append("  - ").append(mod).append('\n');
        }
        sb.append('\n');
    }

    private static void appendSsoModsSection(final StringBuilder sb, final @Nullable List<SsoModRecord> ssoMods) {
        sb.append("--------------------------------------------------------------------------------\n");
        sb.append("[SSOptimizer 扩展模组列表] (共 ").append(ssoMods != null ? ssoMods.size() : 0).append(" 个)\n");
        sb.append("--------------------------------------------------------------------------------\n");
        if (ssoMods == null || ssoMods.isEmpty()) {
            sb.append("(未加载独立 SSOMod)\n\n");
            return;
        }
        for (final SsoModRecord record : ssoMods) {
            final SsoModMetadata meta = record.metadata();
            sb.append("  - ").append(meta.id()).append('@').append(meta.version());
            if (!meta.name().isEmpty()) {
                sb.append(" [").append(meta.name()).append(']');
            }
            sb.append(" state=").append(record.state());
            if (!record.detail().isEmpty()) {
                sb.append(" (").append(record.detail()).append(')');
            }
            sb.append('\n');
        }
        sb.append('\n');
    }

    private static void appendSsoConfigSection(final StringBuilder sb) {
        sb.append("--------------------------------------------------------------------------------\n");
        sb.append("[SSOptimizer 当前配置]\n");
        sb.append("--------------------------------------------------------------------------------\n");
        try {
            final SsoConfigData data = SsoConfig.current();
            for (final ConfigOption option : SsoConfigSchema.allOptions()) {
                sb.append("  ").append(option.key()).append(" = ").append(data.getValue(option)).append('\n');
            }
        } catch (final RuntimeException e) {
            sb.append("  (读取配置失败: ").append(e.getMessage()).append(")\n");
        }
        sb.append('\n');
    }

    private static void appendDeadlockSummary(final StringBuilder sb,
                                              final FreezeReportFormatter.CapturedThreads threads) {
        if (threads.deadlockedThreadIds().isEmpty()) {
            return;
        }
        sb.append("--------------------------------------------------------------------------------\n");
        sb.append("[死锁检测警告] 检测到 ").append(threads.deadlockedThreadIds().size()).append(" 条线程存在 JVM 级锁死锁\n");
        sb.append("--------------------------------------------------------------------------------\n");
        for (final Long id : threads.deadlockedThreadIds()) {
            final ThreadInfo info = threads.byId().get(id);
            if (info != null) {
                sb.append("  - #").append(id).append(' ').append(info.getThreadName())
                        .append(" [").append(info.getThreadState()).append("]\n");
            }
        }
        sb.append('\n');
    }

    private static Throwable findRootCause(final Throwable throwable) {
        final Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = throwable;
        Throwable cause = current.getCause();
        int depth = 0;
        while (cause != null && depth < MAX_CAUSE_DEPTH && visited.add(current)) {
            current = cause;
            cause = current.getCause();
            depth++;
        }
        return current;
    }

    private static String describeThrowable(final Throwable t) {
        final String msg = t.getMessage();
        if (msg == null || msg.isBlank()) {
            return t.getClass().getName();
        }
        return t.getClass().getName() + ": " + firstLine(msg);
    }

    private static boolean isFrameworkFrame(final String className) {
        return className.startsWith("java.")
                || className.startsWith("javax.")
                || className.startsWith("jdk.")
                || className.startsWith("sun.")
                || className.startsWith("org.lwjgl.")
                || className.startsWith("org.spongepowered.");
    }

    private static String formatPhase(final GameFrameTelemetry.RuntimeDiagnosticSnapshot runtime) {
        final GameFlowPhase rootPhase = runtime.rootPhase();
        final GameFlowPhase nestedPhase = runtime.nestedPhase();
        final String root = rootPhase != null ? rootPhase.name() : "UNKNOWN";
        if (nestedPhase != null) {
            return root + " / " + nestedPhase.name();
        }
        return root;
    }

    private static String formatUptimeMillis(final long millis) {
        final long totalSec = Math.max(0L, millis / 1000L);
        final long hours = totalSec / 3600L;
        final long minutes = (totalSec % 3600L) / 60L;
        final long seconds = totalSec % 60L;
        return String.format(Locale.ROOT, "%02d:%02d:%02d (%d ms)", hours, minutes, seconds, millis);
    }

    private static String firstLine(final String text) {
        final int newline = text.indexOf('\n');
        final String line = newline >= 0 ? text.substring(0, newline) : text;
        return line.trim();
    }

    private static String nonNull(final @Nullable String value) {
        return value != null ? value.trim() : "";
    }

}
