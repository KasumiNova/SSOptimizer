package github.kasuminova.ssoptimizer.common.loading.spec;

import com.fs.starfarer.loading.LoadingUtils;
import github.kasuminova.ssoptimizer.common.concurrent.StartupWorkers;
import github.kasuminova.ssoptimizer.common.logging.LoadingTraceContext;
import org.apache.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONException;

import java.io.IOException;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

public final class SpecSpreadsheetPreloader {

    private static final Logger        LOGGER   = Logger.getLogger(SpecSpreadsheetPreloader.class);
    private static final AtomicBoolean REPORTED = new AtomicBoolean();

    private static final List<CsvKey> CRITICAL_CHAIN_SPREADSHEETS = List.of(
            new CsvKey("id", "data/weapons/weapon_data.csv", false),
            new CsvKey("id", "data/hulls/ship_data.csv", false),
            new CsvKey("id", "data/hulls/wing_data.csv", false),
            new CsvKey("id", "data/shipsystems/ship_systems.csv", false),
            new CsvKey("faction", "data/world/factions/factions.csv", true)
    );

    private static final Cache GLOBAL_CACHE = new Cache(
            StartupWorkers::submit,
            SpecSpreadsheetPreloader::readVanillaCsv,
            SpecSpreadsheetPreloader::isCurrentTaskAborted
    );

    private SpecSpreadsheetPreloader() {
    }

    public static void preloadCriticalChain() {
        if (StartupWorkers.isStartupWorkerThread()) {
            LOGGER.warn("[SSOptimizer] SpecSpreadsheetPreloader 在 StartupWorkers 线程中被调用，已跳过异步预读以避免死锁");
            return;
        }
        GLOBAL_CACHE.preload(CRITICAL_CHAIN_SPREADSHEETS);
    }

    public static JSONArray readCsvMerged(final String keyColumn, final String path)
            throws IOException, JSONException {
        return GLOBAL_CACHE.consumeOrRead(keyColumn, path, false);
    }

    public static JSONArray readCsv(final String keyColumn, final String path, final boolean reverseOrder)
            throws IOException, JSONException {
        return GLOBAL_CACHE.consumeOrRead(keyColumn, path, reverseOrder);
    }

    public static void clear() {
        GLOBAL_CACHE.clear();
    }

    private static JSONArray readVanillaCsv(final CsvKey key) throws IOException, JSONException {
        if (!key.reverseOrder()) {
            return LoadingUtils.readCSVMerged(key.keyColumn(), key.path());
        }
        return LoadingUtils.readCSV(key.keyColumn(), key.path(), true);
    }

    private static boolean isCurrentTaskAborted() {
        return SpecLoadScheduler.isCurrentTaskAborted() || Thread.currentThread().isInterrupted();
    }

    static final class Cache {

        private final Function<Callable<JSONArray>, Future<JSONArray>> submitter;

        private final CsvReader       reader;
        private final BooleanSupplier aborted;

        private final ConcurrentHashMap<CsvKey, PreloadedCsv> preloaded = new ConcurrentHashMap<>();

        Cache(final Function<Callable<JSONArray>, Future<JSONArray>> submitter,
              final CsvReader reader,
              final BooleanSupplier aborted) {
            this.submitter = Objects.requireNonNull(submitter, "submitter");
            this.reader = Objects.requireNonNull(reader, "reader");
            this.aborted = Objects.requireNonNull(aborted, "aborted");
        }

        void preload(final List<CsvKey> keys) {
            clear();
            for (final CsvKey key : keys) {
                final AtomicReference<LoadingTraceContext.CapturedTrace> capturedRef = new AtomicReference<>(LoadingTraceContext.CapturedTrace.EMPTY);
                final Future<JSONArray> future = submitter.apply(() -> {
                    final LoadingTraceContext.CaptureSession capture = LoadingTraceContext.beginCapture();
                    try {
                        return reader.read(key);
                    } finally {
                        capturedRef.set(capture.finish());
                    }
                });
                final PreloadedCsv previous = preloaded.put(key, new PreloadedCsv(future, capturedRef));
                if (previous != null) {
                    previous.future().cancel(true);
                }
            }
        }

        JSONArray consumeOrRead(final String keyColumn, final String path, final boolean reverseOrder)
                throws IOException, JSONException {
            final CsvKey key = new CsvKey(keyColumn, path, reverseOrder);
            final PreloadedCsv entry = preloaded.remove(key);
            if (entry == null) {
                return reader.read(key);
            }
            final Future<JSONArray> future = entry.future();
            if (aborted.getAsBoolean()) {
                future.cancel(true);
                throw new SpecLoadScheduler.TaskAbortedException("Spec loading aborted while awaiting CSV " + path);
            }
            try {
                final JSONArray result = future.get();
                LoadingTraceContext.replayCaptured(entry.capturedAccesses().get());
                if (REPORTED.compareAndSet(false, true)) {
                    LOGGER.debug("[SSOptimizer] Parallel spec CSV preloading active");
                }
                return result;
            } catch (final InterruptedException e) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                if (aborted.getAsBoolean()) {
                    throw new SpecLoadScheduler.TaskAbortedException("Spec loading aborted while awaiting CSV " + path);
                }
                throw new IOException("Interrupted while reading preloaded CSV " + path, e);
            } catch (final CancellationException e) {
                if (aborted.getAsBoolean()) {
                    throw new SpecLoadScheduler.TaskAbortedException("Spec loading aborted while awaiting CSV " + path);
                }
                throw e;
            } catch (final ExecutionException e) {
                LoadingTraceContext.replayCaptured(entry.capturedAccesses().get());
                rethrowFailure(path, e.getCause() != null ? e.getCause() : e);
                throw new AssertionError("unreachable");
            }
        }

        void clear() {
            final Iterator<Map.Entry<CsvKey, PreloadedCsv>> iterator = preloaded.entrySet().iterator();
            while (iterator.hasNext()) {
                final Map.Entry<CsvKey, PreloadedCsv> entry = iterator.next();
                iterator.remove();
                entry.getValue().future().cancel(true);
            }
        }

        int size() {
            return preloaded.size();
        }

    }

    private record PreloadedCsv(
            Future<JSONArray> future,
            AtomicReference<LoadingTraceContext.CapturedTrace> capturedAccesses
    ) {
    }

    private static void rethrowFailure(final String path, final Throwable failure) throws IOException, JSONException {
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
        throw new IOException("Unexpected preloaded CSV read failure for " + path, failure);
    }

    @FunctionalInterface
    interface CsvReader { JSONArray read(CsvKey key) throws IOException, JSONException; }

    record CsvKey(String keyColumn, String path, boolean reverseOrder) {
    }

}
