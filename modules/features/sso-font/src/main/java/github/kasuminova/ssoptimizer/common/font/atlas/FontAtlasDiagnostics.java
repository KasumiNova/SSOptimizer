package github.kasuminova.ssoptimizer.common.font.atlas;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import org.apache.log4j.Logger;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

public final class FontAtlasDiagnostics {
    private static final Logger     LOGGER                  = Logger.getLogger(FontAtlasDiagnostics.class);
    private static final long       LOG_INTERVAL_NANOS      = 5_000_000_000L;

    private static final LongAdder  HITS                = new LongAdder();
    private static final LongAdder  MISSES              = new LongAdder();
    private static final LongAdder  PAGES_CREATED       = new LongAdder();
    private static final LongAdder  PAGES_EVICTED       = new LongAdder();
    private static final LongAdder  UPLOAD_BYTES        = new LongAdder();
    private static final LongAdder  UPLOAD_RECTS        = new LongAdder();
    private static final LongAdder  RASTERIZE_FAILURES  = new LongAdder();
    private static final AtomicLong NEXT_LOG_NANOS      = new AtomicLong();

    private FontAtlasDiagnostics() {
    }

    public static boolean isEnabled() {
        return SsoConfig.getBoolean(SsoConfigSchema.LOG_VERBOSE) || LOGGER.isDebugEnabled();
    }

    public static void recordHit() {
        if (isEnabled()) {
            HITS.increment();
        }
    }

    public static void recordMiss() {
        if (isEnabled()) {
            MISSES.increment();
        }
    }

    public static void recordPageCreated() {
        if (isEnabled()) {
            PAGES_CREATED.increment();
            maybeLogSummary(System.nanoTime());
        }
    }

    public static void recordPageEvicted() {
        if (isEnabled()) {
            PAGES_EVICTED.increment();
        }
    }

    public static void recordUpload(final long bytes, final int rects) {
        if (isEnabled()) {
            UPLOAD_BYTES.add(bytes);
            UPLOAD_RECTS.add(rects);
        }
    }

    public static void recordRasterizeFailure() {
        if (isEnabled()) {
            RASTERIZE_FAILURES.increment();
        }
    }

    public static String snapshotSummary() {
        return String.format(Locale.ROOT,
                "[SSOptimizer] Font atlas: hits=%d misses=%d pagesCreated=%d pagesEvicted=%d uploadBytes=%d uploadRects=%d rasterizeFailures=%d",
                HITS.sum(), MISSES.sum(), PAGES_CREATED.sum(), PAGES_EVICTED.sum(),
                UPLOAD_BYTES.sum(), UPLOAD_RECTS.sum(), RASTERIZE_FAILURES.sum());
    }

    public static void resetForTests() {
        HITS.reset();
        MISSES.reset();
        PAGES_CREATED.reset();
        PAGES_EVICTED.reset();
        UPLOAD_BYTES.reset();
        UPLOAD_RECTS.reset();
        RASTERIZE_FAILURES.reset();
        NEXT_LOG_NANOS.set(0L);
    }

    private static void maybeLogSummary(final long now) {
        final long scheduled = NEXT_LOG_NANOS.get();
        if (scheduled != 0L && now < scheduled) {
            return;
        }
        if (!NEXT_LOG_NANOS.compareAndSet(scheduled, now + LOG_INTERVAL_NANOS)) {
            return;
        }
        LOGGER.debug(snapshotSummary());
    }
}
