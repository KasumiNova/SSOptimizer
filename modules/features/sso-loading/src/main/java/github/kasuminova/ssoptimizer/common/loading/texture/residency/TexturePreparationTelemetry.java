package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public final class TexturePreparationTelemetry {

    private static final Logger LOGGER           = Logger.getLogger(TexturePreparationTelemetry.class);
    private static final int    TOP_PREFIX_LIMIT = 6;

    private static final AtomicLong    PEAK_READY_BYTES     = new AtomicLong();
    private static final AtomicInteger PREPARED_DEFERRED    = new AtomicInteger();
    private static final AtomicInteger PREPARED_READY       = new AtomicInteger();
    private static final AtomicLong    PREPARED_READY_BYTES = new AtomicLong();

    private static final AtomicInteger DROPPED_BEFORE_DECODE       = new AtomicInteger();
    private static final AtomicLong    DROPPED_BEFORE_DECODE_BYTES = new AtomicLong();
    private static final AtomicInteger DROPPED_AFTER_DECODE        = new AtomicInteger();
    private static final AtomicLong    DROPPED_AFTER_DECODE_BYTES  = new AtomicLong();

    private static final AtomicInteger CONSUMED_READY_HIT   = new AtomicInteger();
    private static final AtomicLong    CONSUMED_READY_BYTES = new AtomicLong();
    private static final AtomicInteger CONSUMED_DEFERRED    = new AtomicInteger();

    private static final AtomicInteger CONSUMED_REDECODE_EAGER      = new AtomicInteger();
    private static final AtomicInteger CONSUMED_REDECODE_COMPRESSED = new AtomicInteger();

    private static final AtomicInteger FOREGROUND_CLAIMED       = new AtomicInteger();
    private static final AtomicInteger UNCONSUMED_CLEARED       = new AtomicInteger();
    private static final AtomicLong    UNCONSUMED_CLEARED_BYTES = new AtomicLong();

    private static final ConcurrentHashMap<String, Bucket> DROPPED_BY_PREFIX    = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Bucket> REDECODED_BY_PREFIX  = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Bucket> UNCONSUMED_BY_PREFIX = new ConcurrentHashMap<>();

    private static final class Bucket {

        final AtomicInteger count = new AtomicInteger();
        final AtomicLong    bytes = new AtomicLong();

    }

    public record Snapshot(
            long peakReadyBytes,
            int preparedDeferred,
            int preparedReady,
            long preparedReadyBytes,
            int droppedBeforeDecode,
            long droppedBeforeDecodeBytes,
            int droppedAfterDecode,
            long droppedAfterDecodeBytes,
            int consumedReadyHit,
            long consumedReadyBytes,
            int consumedDeferred,
            int consumedReDecodeEager,
            int consumedReDecodeCompressed,
            int foregroundClaimed,
            int unconsumedCleared,
            long unconsumedClearedBytes,
            String topDroppedPrefixes,
            String topReDecodedPrefixes,
            String topUnconsumedPrefixes
    ) {

        public boolean hasActivity() {
            return preparedDeferred > 0
                    || preparedReady > 0
                    || droppedBeforeDecode > 0
                    || droppedAfterDecode > 0
                    || consumedReadyHit > 0
                    || consumedDeferred > 0
                    || consumedReDecodeEager > 0
                    || consumedReDecodeCompressed > 0
                    || foregroundClaimed > 0
                    || unconsumedCleared > 0;
        }

    }

    private TexturePreparationTelemetry() {
    }

    public static void recordPreparedDeferred() {
        PREPARED_DEFERRED.incrementAndGet();
    }

    public static void recordPreparedReady(final long bytes, final long currentReadyBytes) {
        PREPARED_READY.incrementAndGet();
        if (bytes > 0L) {
            PREPARED_READY_BYTES.addAndGet(bytes);
        }
        updatePeak(currentReadyBytes);
    }

    public static void recordDroppedBeforeDecode(final @Nullable String path, final long estimatedBytes) {
        DROPPED_BEFORE_DECODE.incrementAndGet();
        if (estimatedBytes > 0L) {
            DROPPED_BEFORE_DECODE_BYTES.addAndGet(estimatedBytes);
        }
        recordPrefix(DROPPED_BY_PREFIX, path, Math.max(0L, estimatedBytes));
    }

    public static void recordDroppedAfterDecode(final @Nullable String path, final long bytes) {
        DROPPED_AFTER_DECODE.incrementAndGet();
        if (bytes > 0L) {
            DROPPED_AFTER_DECODE_BYTES.addAndGet(bytes);
        }
        recordPrefix(DROPPED_BY_PREFIX, path, Math.max(0L, bytes));
    }

    public static void recordConsumedReadyHit(final long bytes) {
        CONSUMED_READY_HIT.incrementAndGet();
        if (bytes > 0L) {
            CONSUMED_READY_BYTES.addAndGet(bytes);
        }
    }

    public static void recordConsumedDeferred() {
        CONSUMED_DEFERRED.incrementAndGet();
    }

    public static void recordConsumedReDecodeEager(final @Nullable String path, final long estimatedBytes) {
        CONSUMED_REDECODE_EAGER.incrementAndGet();
        recordPrefix(REDECODED_BY_PREFIX, path, Math.max(0L, estimatedBytes));
    }

    public static void recordConsumedReDecodeCompressed(final @Nullable String path, final long estimatedBytes) {
        CONSUMED_REDECODE_COMPRESSED.incrementAndGet();
        recordPrefix(REDECODED_BY_PREFIX, path, Math.max(0L, estimatedBytes));
    }

    public static void recordForegroundClaimed() {
        FOREGROUND_CLAIMED.incrementAndGet();
    }

    public static void recordUnconsumedCleared(final @Nullable String path, final long bytes) {
        UNCONSUMED_CLEARED.incrementAndGet();
        if (bytes > 0L) {
            UNCONSUMED_CLEARED_BYTES.addAndGet(bytes);
        }
        recordPrefix(UNCONSUMED_BY_PREFIX, path, Math.max(0L, bytes));
    }

    public static Snapshot snapshot() {
        return new Snapshot(
                PEAK_READY_BYTES.get(),
                PREPARED_DEFERRED.get(),
                PREPARED_READY.get(),
                PREPARED_READY_BYTES.get(),
                DROPPED_BEFORE_DECODE.get(),
                DROPPED_BEFORE_DECODE_BYTES.get(),
                DROPPED_AFTER_DECODE.get(),
                DROPPED_AFTER_DECODE_BYTES.get(),
                CONSUMED_READY_HIT.get(),
                CONSUMED_READY_BYTES.get(),
                CONSUMED_DEFERRED.get(),
                CONSUMED_REDECODE_EAGER.get(),
                CONSUMED_REDECODE_COMPRESSED.get(),
                FOREGROUND_CLAIMED.get(),
                UNCONSUMED_CLEARED.get(),
                UNCONSUMED_CLEARED_BYTES.get(),
                formatTopPrefixes(DROPPED_BY_PREFIX, TOP_PREFIX_LIMIT),
                formatTopPrefixes(REDECODED_BY_PREFIX, TOP_PREFIX_LIMIT),
                formatTopPrefixes(UNCONSUMED_BY_PREFIX, TOP_PREFIX_LIMIT)
        );
    }

    public static void emitSnapshot(final String trigger,
                                    final long budgetBytes,
                                    final long currentReadyBytes,
                                    final boolean logInfo) {
        final Snapshot s = snapshot();
        if (!s.hasActivity()) {
            return;
        }
        GameFrameTelemetry.recordTexturePrepStats(
                trigger,
                budgetBytes,
                s.peakReadyBytes(),
                currentReadyBytes,
                s.preparedDeferred(),
                s.preparedReady(),
                s.preparedReadyBytes(),
                s.droppedBeforeDecode(),
                s.droppedBeforeDecodeBytes(),
                s.droppedAfterDecode(),
                s.droppedAfterDecodeBytes(),
                s.consumedReadyHit(),
                s.consumedReadyBytes(),
                s.consumedDeferred(),
                s.consumedReDecodeEager(),
                s.consumedReDecodeCompressed(),
                s.foregroundClaimed(),
                s.unconsumedCleared(),
                s.unconsumedClearedBytes(),
                s.topDroppedPrefixes(),
                s.topReDecodedPrefixes(),
                s.topUnconsumedPrefixes()
        );
        if (logInfo) {
            LOGGER.info("[SSOptimizer][TexturePrep] trigger=" + trigger
                    + " budget=" + formatMiB(budgetBytes)
                    + " peak=" + formatMiB(s.peakReadyBytes())
                    + " prepared(deferred=" + s.preparedDeferred()
                    + ", ready=" + s.preparedReady() + "/" + formatMiB(s.preparedReadyBytes())
                    + ") dropped(beforeDecode=" + s.droppedBeforeDecode() + "/" + formatMiB(s.droppedBeforeDecodeBytes())
                    + ", afterDecode=" + s.droppedAfterDecode() + "/" + formatMiB(s.droppedAfterDecodeBytes())
                    + ") consumed(readyHit=" + s.consumedReadyHit() + "/" + formatMiB(s.consumedReadyBytes())
                    + ", deferred=" + s.consumedDeferred()
                    + ", reDecodeEager=" + s.consumedReDecodeEager()
                    + ", reDecodeCompressed=" + s.consumedReDecodeCompressed()
                    + ", fgClaimed=" + s.foregroundClaimed()
                    + ") unconsumedCleared=" + s.unconsumedCleared() + "/" + formatMiB(s.unconsumedClearedBytes())
                    + (s.topDroppedPrefixes().isEmpty() ? "" : " topDropped=[" + s.topDroppedPrefixes() + "]")
                    + (s.topReDecodedPrefixes().isEmpty() ? "" : " topReDecoded=[" + s.topReDecodedPrefixes() + "]")
                    + (s.topUnconsumedPrefixes().isEmpty() ? "" : " topUnconsumed=[" + s.topUnconsumedPrefixes() + "]"));
        }
    }

    public static void reset() {
        PEAK_READY_BYTES.set(0L);
        PREPARED_DEFERRED.set(0);
        PREPARED_READY.set(0);
        PREPARED_READY_BYTES.set(0L);
        DROPPED_BEFORE_DECODE.set(0);
        DROPPED_BEFORE_DECODE_BYTES.set(0L);
        DROPPED_AFTER_DECODE.set(0);
        DROPPED_AFTER_DECODE_BYTES.set(0L);
        CONSUMED_READY_HIT.set(0);
        CONSUMED_READY_BYTES.set(0L);
        CONSUMED_DEFERRED.set(0);
        CONSUMED_REDECODE_EAGER.set(0);
        CONSUMED_REDECODE_COMPRESSED.set(0);
        FOREGROUND_CLAIMED.set(0);
        UNCONSUMED_CLEARED.set(0);
        UNCONSUMED_CLEARED_BYTES.set(0L);
        DROPPED_BY_PREFIX.clear();
        REDECODED_BY_PREFIX.clear();
        UNCONSUMED_BY_PREFIX.clear();
    }

    static String classifyPrefix(final @Nullable String path) {
        if (path == null || path.isBlank()) {
            return "unknown";
        }
        final String normalized = path.replace('\\', '/');
        int start = 0;
        while (start < normalized.length() && normalized.charAt(start) == '/') {
            start++;
        }
        final int firstSlash = normalized.indexOf('/', start);
        if (firstSlash < 0) {
            return "root";
        }
        final int secondSlash = normalized.indexOf('/', firstSlash + 1);
        if (secondSlash < 0) {
            return normalized.substring(start, firstSlash);
        }
        return normalized.substring(start, secondSlash);
    }

    static String formatTopPrefixes(final Map<String, Bucket> map, final int limit) {
        if (map.isEmpty() || limit <= 0) {
            return "";
        }
        final List<Map.Entry<String, Bucket>> entries = new ArrayList<>(map.entrySet());
        entries.sort(Comparator.<Map.Entry<String, Bucket>>comparingLong(e -> e.getValue().bytes.get()).reversed()
                .thenComparing(Comparator.<Map.Entry<String, Bucket>>comparingInt(e -> e.getValue().count.get()).reversed())
                .thenComparing(Map.Entry::getKey));
        final StringBuilder sb = new StringBuilder();
        final int count = Math.min(limit, entries.size());
        for (int i = 0; i < count; i++) {
            final Map.Entry<String, Bucket> e = entries.get(i);
            final int c = e.getValue().count.get();
            final long b = e.getValue().bytes.get();
            if (c <= 0 && b <= 0L) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(e.getKey()).append(':').append(c);
            if (b > 0L) {
                sb.append('(').append(formatMiB(b)).append(')');
            }
        }
        return sb.toString();
    }

    private static void recordPrefix(final ConcurrentHashMap<String, Bucket> map, final @Nullable String path, final long bytes) {
        final String prefix = classifyPrefix(path);
        final Bucket bucket = map.computeIfAbsent(prefix, ignored -> new Bucket());
        bucket.count.incrementAndGet();
        if (bytes > 0L) {
            bucket.bytes.addAndGet(bytes);
        }
    }

    private static void updatePeak(final long candidate) {
        if (candidate <= 0L) {
            return;
        }
        long current;
        while ((current = PEAK_READY_BYTES.get()) < candidate) {
            if (PEAK_READY_BYTES.compareAndSet(current, candidate)) {
                return;
            }
        }
    }

    private static String formatMiB(final long bytes) {
        return String.format(Locale.ROOT, "%.1fMiB", bytes / (1024.0 * 1024.0));
    }

}
