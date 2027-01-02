package github.kasuminova.ssoptimizer.common.frame;

final class FramePacerState {

    static final double VSYNC_MATCH_TOLERANCE_HZ = 1.5;
    static final double VSYNC_FAST_FRAME_RATIO   = 0.90;

    static final int VSYNC_FAST_FRAME_FALLBACK_THRESHOLD = 8;

    enum Mode {
        PASSTHROUGH,
        HARDWARE_VSYNC,
        SOFTWARE_PACER
    }

    record Config(
            double targetFps,
            boolean vsyncEnabled,
            double refreshRateHz,
            boolean windowMinimized,
            int presentationEpoch
    ) {
    }

    record Decision(Mode mode, boolean shouldWait, long waitUntilNs, boolean skipVanillaSleep) {

        static final Decision PASSTHROUGH = new Decision(Mode.PASSTHROUGH, false, 0L, false);
        static final Decision HARDWARE_VSYNC = new Decision(Mode.HARDWARE_VSYNC, false, 0L, true);
        static final Decision SOFTWARE_IMMEDIATE = new Decision(Mode.SOFTWARE_PACER, false, 0L, true);

    }

    private double  lastTargetFps         = Double.NaN;
    private boolean lastVsyncEnabled;
    private double  lastRefreshRateHz     = Double.NaN;
    private boolean lastWindowMinimized;
    private int     lastPresentationEpoch = Integer.MIN_VALUE;

    private Mode    activeMode = Mode.PASSTHROUGH;
    private boolean hardwareVsyncFallback;
    private int     consecutiveFastFrames;
    private boolean hasDeadline;
    private long    nextDeadlineNs;
    private boolean hasLastPresentDone;
    private long    lastPresentDoneNs;

    void reset() {
        lastTargetFps = Double.NaN;
        lastVsyncEnabled = false;
        lastRefreshRateHz = Double.NaN;
        lastWindowMinimized = false;
        lastPresentationEpoch = Integer.MIN_VALUE;
        activeMode = Mode.PASSTHROUGH;
        hardwareVsyncFallback = false;
        consecutiveFastFrames = 0;
        hasDeadline = false;
        nextDeadlineNs = 0L;
        hasLastPresentDone = false;
        lastPresentDoneNs = 0L;
    }

    Decision beforePresent(final long nowNs, final Config config) {
        if (!Double.isFinite(config.targetFps()) || config.targetFps() <= 0.0) {
            reset();
            return Decision.PASSTHROUGH;
        }
        if (hasConfigChanged(config)) {
            syncConfigAndResetProbe(config);
        }

        final boolean hardwareEligible = isHardwareVsyncEligible(config);
        if (hardwareEligible && !hardwareVsyncFallback) {
            activeMode = Mode.HARDWARE_VSYNC;
            hasDeadline = false;
            nextDeadlineNs = 0L;
            return Decision.HARDWARE_VSYNC;
        }

        activeMode = Mode.SOFTWARE_PACER;
        if (!hasDeadline || nextDeadlineNs - nowNs <= 0L) {
            return Decision.SOFTWARE_IMMEDIATE;
        }
        return new Decision(Mode.SOFTWARE_PACER, true, nextDeadlineNs, true);
    }

    void onPresentSubmit(final long submitNs, final Config config) {
        if (activeMode != Mode.SOFTWARE_PACER
                || !Double.isFinite(config.targetFps())
                || config.targetFps() <= 0.0) {
            return;
        }
        final long targetPeriodNs = Math.max(1L, Math.round(1_000_000_000.0 / config.targetFps()));
        if (!hasDeadline) {
            nextDeadlineNs = submitNs + targetPeriodNs;
            hasDeadline = true;
        } else {
            final long candidate = nextDeadlineNs + targetPeriodNs;
            if (candidate - submitNs <= (targetPeriodNs >>> 1)) {
                nextDeadlineNs = submitNs + targetPeriodNs;
            } else {
                nextDeadlineNs = candidate;
            }
        }
    }

    void afterPresent(final long nowNs, final Config config) {
        if (activeMode != Mode.HARDWARE_VSYNC
                || !Double.isFinite(config.targetFps())
                || config.targetFps() <= 0.0) {
            return;
        }
        if (hasLastPresentDone && config.refreshRateHz() > 0.0) {
            final long intervalNs = nowNs - lastPresentDoneNs;
            final long expectedVsyncPeriodNs = Math.max(1L, Math.round(1_000_000_000.0 / config.refreshRateHz()));
            final long fastThresholdNs = Math.round(expectedVsyncPeriodNs * VSYNC_FAST_FRAME_RATIO);
            if (intervalNs >= 0L && intervalNs < fastThresholdNs) {
                consecutiveFastFrames++;
                if (consecutiveFastFrames >= VSYNC_FAST_FRAME_FALLBACK_THRESHOLD) {
                    // 驱动忽略 SwapInterval（如控制面板强关垂直同步或 Fast Sync）时切回高精度软件限帧。
                    final long targetPeriodNs = Math.max(1L, Math.round(1_000_000_000.0 / config.targetFps()));
                    hardwareVsyncFallback = true;
                    activeMode = Mode.SOFTWARE_PACER;
                    nextDeadlineNs = nowNs + targetPeriodNs;
                    hasDeadline = true;
                }
            } else {
                consecutiveFastFrames = 0;
            }
        }
        lastPresentDoneNs = nowNs;
        hasLastPresentDone = true;
    }

    boolean isHardwareVsyncFallback() {
        return hardwareVsyncFallback;
    }

    private boolean hasConfigChanged(final Config config) {
        return config.presentationEpoch() != lastPresentationEpoch
                || config.vsyncEnabled() != lastVsyncEnabled
                || config.windowMinimized() != lastWindowMinimized
                || Double.isNaN(lastTargetFps)
                || Math.abs(config.targetFps() - lastTargetFps) > 0.01
                || Double.isNaN(lastRefreshRateHz)
                || Math.abs(config.refreshRateHz() - lastRefreshRateHz) > 0.05;
    }

    private void syncConfigAndResetProbe(final Config config) {
        lastTargetFps = config.targetFps();
        lastVsyncEnabled = config.vsyncEnabled();
        lastRefreshRateHz = config.refreshRateHz();
        lastWindowMinimized = config.windowMinimized();
        lastPresentationEpoch = config.presentationEpoch();
        hardwareVsyncFallback = false;
        consecutiveFastFrames = 0;
        hasDeadline = false;
        nextDeadlineNs = 0L;
        hasLastPresentDone = false;
        lastPresentDoneNs = 0L;
    }

    static boolean isHardwareVsyncEligible(final Config config) {
        if (!config.vsyncEnabled() || config.windowMinimized()) {
            return false;
        }
        final double hz = config.refreshRateHz();
        if (!Double.isFinite(hz) || hz <= 0.0) {
            return false;
        }
        return config.targetFps() >= hz - VSYNC_MATCH_TOLERANCE_HZ;
    }

}
