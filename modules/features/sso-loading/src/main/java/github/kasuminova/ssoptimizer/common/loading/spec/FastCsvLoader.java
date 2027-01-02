package github.kasuminova.ssoptimizer.common.loading.spec;

import com.fs.starfarer.launcher.ModManager;
import com.fs.starfarer.loading.LoadingUtils;
import com.fs.util.ResourceLoader;
import com.fs.util.container.Pair;
import github.kasuminova.ssoptimizer.common.concurrent.StartupWorkers;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceSourceFormatter;
import github.kasuminova.ssoptimizer.common.logging.LoadingTraceContext;
import org.apache.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.SsoJsonAccess;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 并行读取并线性合并多模组 CSV 资源，保留原版 {@code LoadingUtils.readCSV} 的覆写、去重、顺序与异常语义。
 */
public final class FastCsvLoader {

    private static final Logger FALLBACK_LOGGER = Logger.getLogger(FastCsvLoader.class);

    private FastCsvLoader() {
    }

    public static JSONArray readCsv(final List<String> mergeKeys,
                                    final String path,
                                    final boolean merge,
                                    final boolean replaceSmartQuotes,
                                    final @Nullable Logger logger)
            throws IOException, JSONException {
        final List<Pair<ResourceLoader.ResourceSpec, InputStream>> streams = ResourceLoader.getInstance().openResourceStreams(path);
        if (streams.isEmpty()) {
            return new JSONArray();
        }

        final List<Pair<ResourceLoader.ResourceSpec, InputStream>> activeStreams = applyFullOverrides(streams, path);
        if (LoadingTraceContext.isTrackingActive()) {
            final boolean fullOverride = activeStreams != streams;
            LoadingTraceContext.recordResourceAccess(
                    "CSV",
                    path,
                    ResourceSourceFormatter.formatStreams(activeStreams),
                    fullOverride,
                    null
            );
        }
        final int streamCount = activeStreams.size();
        final String rowSourceKey = LoadingUtils.rowSourceKey;

        final List<CsvStreamWork> works = new ArrayList<>(streamCount);
        for (int i = 0; i < streamCount; i++) {
            final Pair<ResourceLoader.ResourceSpec, InputStream> entry = activeStreams.get(i);
            works.add(new CsvStreamWork(entry.one, entry.two));
        }

        final Logger log = logger != null ? logger : FALLBACK_LOGGER;
        final Consumer<String> infoLogger = log.isInfoEnabled() ? log::info : null;
        try {
            final boolean parallel = streamCount > 1
                    && SpecLoadScheduler.isEnabled()
                    && !StartupWorkers.isStartupWorkerThread();
            if (parallel) {
                final BooleanSupplier aborted = SpecLoadScheduler.currentAbortSignal();
                final int maxWorkers = Math.min(streamCount, Math.max(2, StartupWorkers.defaultParallelism() / 2));
                StartupWorkers.forEachBounded(
                        works,
                        maxWorkers,
                        aborted,
                        work -> processStream(work, replaceSmartQuotes, rowSourceKey)
                );
                if (aborted.getAsBoolean()) {
                    throw new SpecLoadScheduler.TaskAbortedException("Spec loading aborted while reading CSV: " + path);
                }
            } else {
                for (int i = 0; i < streamCount; i++) {
                    final CsvStreamWork work = works.get(i);
                    processStream(work, replaceSmartQuotes, rowSourceKey);
                    if (work.failure != null) {
                        if (infoLogger != null) {
                            infoLogger.accept("Loading CSV data from [" + work.spec.type + ":" + work.spec.path + "]");
                        }
                        recordFailedCsvStream(path, work.spec);
                        rethrowStreamFailure(work.failure);
                    }
                }
            }

            return mergeParsedTables(works, mergeKeys, path, merge, rowSourceKey, infoLogger);
        } finally {
            closeUnconsumedStreams(works, 0);
        }
    }

    private static List<Pair<ResourceLoader.ResourceSpec, InputStream>> applyFullOverrides(
            final List<Pair<ResourceLoader.ResourceSpec, InputStream>> streams,
            final String path)
            throws IOException {
        try {
            for (int i = 0; i < streams.size(); i++) {
                final Pair<ResourceLoader.ResourceSpec, InputStream> entry = streams.get(i);
                final ResourceLoader.ResourceSpec spec = entry.one;
                if (spec.excluded && spec.data != null) {
                    final ModManager.ModSpec modSpec = (ModManager.ModSpec) spec.data;
                    if (modSpec.getFullOverrides().contains(path)) {
                        IOException closeError = null;
                        for (int j = 0; j < streams.size(); j++) {
                            final Pair<ResourceLoader.ResourceSpec, InputStream> other = streams.get(j);
                            if (other.two != entry.two && other.two != null) {
                                try {
                                    other.two.close();
                                } catch (final IOException e) {
                                    if (closeError == null) {
                                        closeError = e;
                                    } else {
                                        closeError.addSuppressed(e);
                                    }
                                }
                            }
                        }
                        if (closeError != null) {
                            closeQuietly(entry.two, spec.path);
                            throw closeError;
                        }
                        final List<Pair<ResourceLoader.ResourceSpec, InputStream>> single = new ArrayList<>(1);
                        single.add(entry);
                        return single;
                    }
                }
            }
            return streams;
        } catch (final RuntimeException | Error e) {
            for (int i = 0; i < streams.size(); i++) {
                final Pair<ResourceLoader.ResourceSpec, InputStream> entry = streams.get(i);
                closeQuietly(entry.two, entry.one != null ? entry.one.path : path);
            }
            throw e;
        }
    }

    private static void closeQuietly(final @Nullable InputStream stream, final @Nullable String label) {
        if (stream == null) {
            return;
        }
        try {
            stream.close();
        } catch (final IOException e) {
            FALLBACK_LOGGER.warn("[SSOptimizer] 关闭 CSV 输入流失败: " + label, e);
        }
    }

    private static void processStream(final CsvStreamWork work,
                                      final boolean replaceSmartQuotes,
                                      final String rowSourceKey) {
        if (work.consumed) {
            return;
        }
        work.consumed = true;
        try {
            String text = LoadingTextResourceReader.read(work.stream);
            if (text == null) {
                work.rows = new JSONArray();
                return;
            }
            if (replaceSmartQuotes) {
                text = SmartQuotesReplacer.replace(text);
            }
            work.rows = FastCsvParser.parseCsvWithReservedKey(text, rowSourceKey);
        } catch (final IOException | JSONException | RuntimeException e) {
            work.failure = e;
        }
    }

    static JSONArray mergeParsedTables(final List<CsvStreamWork> works,
                                       final List<String> mergeKeys,
                                       final String path,
                                       final boolean merge,
                                       final String rowSourceKey,
                                       final @Nullable Consumer<String> infoLogger)
            throws IOException, JSONException {
        final int streamCount = works.size();
        int estimatedTotalRows = 0;
        for (int i = 0; i < streamCount; i++) {
            final CsvStreamWork work = works.get(i);
            final JSONArray workRows = work.rows;
            if (workRows != null) {
                estimatedTotalRows += workRows.length();
            }
        }

        final boolean moveLastToFront = merge && streamCount > 1;
        final List<JSONObject> modRows = new ArrayList<>(estimatedTotalRows);
        final JSONArray lastRows = works.get(streamCount - 1).rows;
        final List<JSONObject> coreRows = moveLastToFront
                ? new ArrayList<>(lastRows != null ? lastRows.length() : 0)
                : null;

        final int mergeKeyCount = mergeKeys.size();
        final String singleMergeKey = mergeKeyCount == 1 ? mergeKeys.get(0) : null;
        final Set<String> globalSeen = mergeKeyCount > 0
                ? new HashSet<>(Math.max(16, estimatedTotalRows * 2))
                : null;
        final StringBuilder keyBuf = mergeKeyCount > 1 ? new StringBuilder(64) : null;

        for (int i = 0; i < streamCount; i++) {
            final CsvStreamWork work = works.get(i);
            final ResourceLoader.ResourceSpec spec = work.spec;
            if (infoLogger != null) {
                infoLogger.accept("Loading CSV data from [" + spec.type + ":" + spec.path + "]");
            }
            if (work.failure != null) {
                recordFailedCsvStream(path, work.spec);
                rethrowStreamFailure(work.failure);
            }
            final JSONArray rows = work.rows;
            if (rows == null) {
                continue;
            }
            final int rowCount = rows.length();
            if (rowCount == 0) {
                continue;
            }

            final List<JSONObject> target = (coreRows != null && i == streamCount - 1) ? coreRows : modRows;
            final String rowSource = spec.path + "/" + path;
            final Set<String> perFileSeen = mergeKeyCount > 0
                    ? new HashSet<>(Math.max(16, rowCount * 2))
                    : null;

            for (int r = 0; r < rowCount; r++) {
                final JSONObject row = rows.getJSONObject(r);
                if (singleMergeKey != null && perFileSeen != null && globalSeen != null) {
                    final String val = row.getString(singleMergeKey);
                    if (val.isEmpty()) {
                        continue;
                    }
                    if (!perFileSeen.add(val)) {
                        LoadingTraceContext.setCurrentRowSource(rowSource);
                        throw new RuntimeException(
                                "Duplicate key [" + val + " |] while loading [" + path + " from [" + spec.path + "]"
                        );
                    }
                    if (!globalSeen.add(val)) {
                        continue;
                    }
                } else if (keyBuf != null && perFileSeen != null && globalSeen != null) {
                    keyBuf.setLength(0);
                    boolean allEmpty = true;
                    for (int k = 0; k < mergeKeyCount; k++) {
                        final String val = row.getString(mergeKeys.get(k));
                        keyBuf.append(val).append(" |");
                        allEmpty &= val.isEmpty();
                    }
                    if (allEmpty) {
                        continue;
                    }
                    final String compositeKey = keyBuf.toString();
                    if (!perFileSeen.add(compositeKey)) {
                        LoadingTraceContext.setCurrentRowSource(rowSource);
                        throw new RuntimeException(
                                "Duplicate key [" + compositeKey + "] while loading [" + path + " from [" + spec.path + "]"
                        );
                    }
                    if (!globalSeen.add(compositeKey)) {
                        continue;
                    }
                }

                row.put(rowSourceKey, rowSource);
                target.add(row);
            }
        }

        final int coreSize = coreRows != null ? coreRows.size() : 0;
        final int modSize = modRows.size();
        final JSONArray result = SsoJsonAccess.newArrayWithCapacity(coreSize + modSize);
        if (coreRows != null) {
            for (int i = 0; i < coreSize; i++) {
                result.put(coreRows.get(i));
            }
        }
        for (int i = 0; i < modSize; i++) {
            result.put(modRows.get(i));
        }
        return result;
    }

    private static void closeUnconsumedStreams(final List<CsvStreamWork> works, final int fromIndex) {
        for (int i = fromIndex; i < works.size(); i++) {
            final CsvStreamWork work = works.get(i);
            if (!work.consumed && work.stream != null) {
                work.consumed = true;
                try {
                    work.stream.close();
                } catch (final IOException e) {
                    FALLBACK_LOGGER.warn("[SSOptimizer] 关闭未消费的 CSV 输入流失败: " + work.spec.path, e);
                }
            }
        }
    }

    private static void recordFailedCsvStream(final String path, final ResourceLoader.@Nullable ResourceSpec spec) {
        if (!LoadingTraceContext.isTrackingActive() || spec == null) {
            return;
        }
        LoadingTraceContext.recordResourceAccess(
                "CSV",
                path,
                List.of(ResourceSourceFormatter.formatSpec(spec)),
                false,
                "CSV 文件解析失败"
        );
    }

    private static void rethrowStreamFailure(final Throwable failure) throws IOException, JSONException {
        if (failure instanceof IOException ioException) {
            throw ioException;
        }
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

    static final class CsvStreamWork {

        final ResourceLoader.ResourceSpec spec;

        final @Nullable InputStream stream;

        volatile boolean consumed;

        @Nullable
        JSONArray rows;
        @Nullable
        Throwable failure;

        CsvStreamWork(final ResourceLoader.ResourceSpec spec, final @Nullable InputStream stream) {
            this.spec = spec;
            this.stream = stream;
        }

    }

}
