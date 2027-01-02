package github.kasuminova.ssoptimizer.common.frame;

final class FrameSleepPacer {

    private static final long LINUX_INITIAL_MARGIN_NS = 200_000L;
    private static final long LINUX_MIN_MARGIN_NS     = 100_000L;
    private static final long LINUX_MAX_MARGIN_NS     = 500_000L;
    private static final long LINUX_SAFETY_PAD_NS     = 60_000L;
    private static final long LINUX_MIN_SLEEP_STEP_NS = 80_000L;

    private static final long WIN_HIGH_RES_INITIAL_MARGIN_NS = 650_000L;
    private static final long WIN_HIGH_RES_MIN_MARGIN_NS     = 350_000L;
    private static final long WIN_HIGH_RES_MAX_MARGIN_NS     = 1_500_000L;
    private static final long WIN_HIGH_RES_SAFETY_PAD_NS     = 120_000L;
    private static final long WIN_HIGH_RES_MIN_SLEEP_STEP_NS = 200_000L;

    private static final long WIN_FALLBACK_INITIAL_MARGIN_NS = 1_500_000L;
    private static final long WIN_FALLBACK_MIN_MARGIN_NS     = 800_000L;
    private static final long WIN_FALLBACK_MAX_MARGIN_NS     = 2_500_000L;
    private static final long WIN_FALLBACK_SAFETY_PAD_NS     = 200_000L;
    private static final long WIN_FALLBACK_MIN_SLEEP_STEP_NS = 500_000L;

    private final long initialMarginNs;
    private final long minMarginNs;
    private final long maxMarginNs;
    private final long safetyPadNs;
    private final long minSleepStepNs;
    private long       marginNs;

    FrameSleepPacer(final long initialMarginNs,
                    final long minMarginNs,
                    final long maxMarginNs,
                    final long safetyPadNs,
                    final long minSleepStepNs) {
        this.initialMarginNs = initialMarginNs;
        this.minMarginNs = minMarginNs;
        this.maxMarginNs = maxMarginNs;
        this.safetyPadNs = safetyPadNs;
        this.minSleepStepNs = minSleepStepNs;
        this.marginNs = initialMarginNs;
    }

    static FrameSleepPacer forPlatform(final boolean windows, final boolean platformHighResTimer) {
        if (!windows) {
            return new FrameSleepPacer(
                    LINUX_INITIAL_MARGIN_NS,
                    LINUX_MIN_MARGIN_NS,
                    LINUX_MAX_MARGIN_NS,
                    LINUX_SAFETY_PAD_NS,
                    LINUX_MIN_SLEEP_STEP_NS
            );
        }
        if (platformHighResTimer) {
            return new FrameSleepPacer(
                    WIN_HIGH_RES_INITIAL_MARGIN_NS,
                    WIN_HIGH_RES_MIN_MARGIN_NS,
                    WIN_HIGH_RES_MAX_MARGIN_NS,
                    WIN_HIGH_RES_SAFETY_PAD_NS,
                    WIN_HIGH_RES_MIN_SLEEP_STEP_NS
            );
        }
        return new FrameSleepPacer(
                WIN_FALLBACK_INITIAL_MARGIN_NS,
                WIN_FALLBACK_MIN_MARGIN_NS,
                WIN_FALLBACK_MAX_MARGIN_NS,
                WIN_FALLBACK_SAFETY_PAD_NS,
                WIN_FALLBACK_MIN_SLEEP_STEP_NS
        );
    }

    void reset() {
        marginNs = initialMarginNs;
    }

    long currentMarginNs() {
        return marginNs;
    }

    long nextSleepNanos(final long remainingNs) {
        final long sleepNs = remainingNs - marginNs;
        return sleepNs >= minSleepStepNs ? sleepNs : 0L;
    }

    void recordSleepSample(final long requestedNs, final long actualNs) {
        if (requestedNs <= 0L || actualNs < 0L) {
            return;
        }
        final long overshootNs = Math.max(0L, actualNs - requestedNs);
        final long cappedOvershootNs = Math.min(overshootNs, maxMarginNs);
        final long targetMarginNs = clamp(cappedOvershootNs + safetyPadNs, minMarginNs, maxMarginNs);
        if (targetMarginNs > marginNs) {
            marginNs += Math.max(1L, (targetMarginNs - marginNs) >>> 1);
        } else if (targetMarginNs < marginNs) {
            marginNs -= Math.max(1L, (marginNs - targetMarginNs) >>> 4);
        }
    }

    private static long clamp(final long value, final long min, final long max) {
        return Math.max(min, Math.min(max, value));
    }

}
