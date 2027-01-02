package github.kasuminova.ssoptimizer.common.diagnostics;

import org.jspecify.annotations.Nullable;

import java.util.Objects;

final class FreezeWatchdogState {

    static final int          DEFAULT_MAX_CONSECUTIVE_SAMPLES = 3;
    static final int          DEFAULT_MAX_SESSION_REPORTS     = 20;
    static final long         DEFAULT_MAX_POLL_GAP_NANOS      = 5_000_000_000L;
    private static final long MIN_FIRST_BACKOFF_NANOS         = 30_000_000_000L;
    private static final long MIN_SECOND_BACKOFF_NANOS        = 60_000_000_000L;

    enum FreezeKind {

        LOGIC_THREAD("logic", "逻辑线程无响应"),
        RENDER_THREAD("render", "渲染线程无响应"),
        BOTH_THREADS("both", "逻辑线程与渲染线程同时无响应");

        private final String fileTag;
        private final String displayLabel;

        FreezeKind(final String fileTag, final String displayLabel) {
            this.fileTag = fileTag;
            this.displayLabel = displayLabel;
        }

        String fileTag() {
            return fileTag;
        }

        String displayLabel() {
            return displayLabel;
        }

    }

    record SampleInput(
            boolean enabled,
            boolean monitoringActive,
            long thresholdNanos,
            boolean hasLogicHeartbeat,
            long logicLastHeartbeatNanos,
            boolean hasRenderSnapshot,
            boolean renderThreadAlive,
            boolean renderShutdownRequested,
            boolean renderTaskActive,
            long renderTaskStartedNanos
    ) {
    }

    sealed interface Decision permits Decision.None, Decision.EmitReport, Decision.Recovered {

        record None() implements Decision {

            static final None INSTANCE = new None();

        }

        record EmitReport(
                FreezeKind kind,
                int sampleIndex,
                long logicStallNanos,
                long renderStallNanos,
                long totalFreezeNanos
        ) implements Decision {
        }

        record Recovered(
                FreezeKind previousKind,
                long totalFreezeNanos,
                int emittedSamples
        ) implements Decision {
        }

    }

    private final int  maxConsecutiveSamples;
    private final int  maxSessionReports;
    private final long maxPollGapNanos;

    private boolean monitoringWasActive;
    private long    monitoringActivatedNanos;
    private boolean hasLastEvaluate;
    private long    lastEvaluateNanos;

    private boolean incidentActive;
    private long    incidentStartNanos;
    private int     consecutiveSamples;
    private long    lastEmitNanos;
    private long    currentBackoffNanos;
    private int     sessionEmittedReports;

    private @Nullable FreezeKind lastKind;

    FreezeWatchdogState() {
        this(DEFAULT_MAX_CONSECUTIVE_SAMPLES, DEFAULT_MAX_SESSION_REPORTS, DEFAULT_MAX_POLL_GAP_NANOS);
    }

    FreezeWatchdogState(final int maxConsecutiveSamples,
                        final int maxSessionReports,
                        final long maxPollGapNanos) {
        if (maxConsecutiveSamples < 1 || maxSessionReports < 1 || maxPollGapNanos < 0L) {
            throw new IllegalArgumentException(
                    "invalid watchdog limits: consecutive=" + maxConsecutiveSamples
                            + ", session=" + maxSessionReports + ", maxPollGap=" + maxPollGapNanos);
        }
        this.maxConsecutiveSamples = maxConsecutiveSamples;
        this.maxSessionReports = maxSessionReports;
        this.maxPollGapNanos = maxPollGapNanos;
    }

    Decision evaluate(final long nowNanos, final SampleInput input) {
        Objects.requireNonNull(input, "input");
        if (!input.enabled() || !input.monitoringActive() || input.thresholdNanos() <= 0L) {
            monitoringWasActive = false;
            monitoringActivatedNanos = 0L;
            hasLastEvaluate = false;
            lastEvaluateNanos = 0L;
            clearIncident();
            return Decision.None.INSTANCE;
        }
        if (!monitoringWasActive) {
            monitoringWasActive = true;
            monitoringActivatedNanos = nowNanos;
            hasLastEvaluate = true;
            lastEvaluateNanos = nowNanos;
        } else if (hasLastEvaluate && maxPollGapNanos > 0L
                && elapsedNanos(nowNanos, lastEvaluateNanos) > maxPollGapNanos) {
            // 两次轮询间隔远超预期意味着整个进程经历系统休眠、调试器暂停或长停顿，重置基线避免唤醒瞬间误报。
            monitoringActivatedNanos = nowNanos;
            lastEvaluateNanos = nowNanos;
            clearIncident();
            return Decision.None.INSTANCE;
        } else {
            lastEvaluateNanos = nowNanos;
            hasLastEvaluate = true;
        }

        final long thresholdNanos = input.thresholdNanos();
        final long effectiveLogicBase = input.hasLogicHeartbeat()
                ? latestNanos(input.logicLastHeartbeatNanos(), monitoringActivatedNanos)
                : monitoringActivatedNanos;
        final long logicStallNanos = elapsedNanos(nowNanos, effectiveLogicBase);
        final boolean logicStalled = logicStallNanos >= thresholdNanos;

        final long renderStallNanos;
        if (input.hasRenderSnapshot() && input.renderTaskActive()) {
            final long effectiveRenderBase = latestNanos(input.renderTaskStartedNanos(), monitoringActivatedNanos);
            renderStallNanos = elapsedNanos(nowNanos, effectiveRenderBase);
        } else {
            renderStallNanos = 0L;
        }
        final boolean renderExitedUnexpectedly = input.hasRenderSnapshot()
                && !input.renderShutdownRequested()
                && !input.renderThreadAlive();
        final boolean renderStalled = renderStallNanos >= thresholdNanos || renderExitedUnexpectedly;

        final FreezeKind currentKind = classify(logicStalled, renderStalled);
        if (currentKind == null) {
            if (!incidentActive) {
                return Decision.None.INSTANCE;
            }
            final FreezeKind previousKind = lastKind;
            final long totalFreezeNanos = elapsedNanos(nowNanos, incidentStartNanos);
            final int emitted = consecutiveSamples;
            clearIncident();
            return emitted > 0 && previousKind != null
                    ? new Decision.Recovered(previousKind, totalFreezeNanos, emitted)
                    : Decision.None.INSTANCE;
        }

        final long dominantStallNanos = Math.max(logicStallNanos, renderStallNanos);
        if (!incidentActive) {
            incidentActive = true;
            incidentStartNanos = nowNanos - dominantStallNanos;
            consecutiveSamples = 0;
            lastEmitNanos = 0L;
            currentBackoffNanos = 0L;
        }
        lastKind = currentKind;

        if (consecutiveSamples >= maxConsecutiveSamples || sessionEmittedReports >= maxSessionReports) {
            return Decision.None.INSTANCE;
        }
        if (consecutiveSamples > 0 && elapsedNanos(nowNanos, lastEmitNanos) < currentBackoffNanos) {
            return Decision.None.INSTANCE;
        }

        consecutiveSamples++;
        sessionEmittedReports++;
        lastEmitNanos = nowNanos;
        currentBackoffNanos = computeBackoffNanos(thresholdNanos, consecutiveSamples);
        final long totalFreezeNanos = Math.max(dominantStallNanos, elapsedNanos(nowNanos, incidentStartNanos));
        return new Decision.EmitReport(currentKind, consecutiveSamples, logicStallNanos, renderStallNanos, totalFreezeNanos);
    }

    int sessionEmittedReports() {
        return sessionEmittedReports;
    }

    /**
     * 报告采集与写盘本身可能耗时数秒，完成后推进轮询时间锚点，避免下轮被误判为系统休眠。
     */
    void markEvaluateAnchor(final long nowNanos) {
        if (hasLastEvaluate) {
            lastEvaluateNanos = nowNanos;
        }
    }

    private void clearIncident() {
        incidentActive = false;
        incidentStartNanos = 0L;
        lastKind = null;
        consecutiveSamples = 0;
        lastEmitNanos = 0L;
        currentBackoffNanos = 0L;
    }

    private static @Nullable FreezeKind classify(final boolean logicStalled, final boolean renderStalled) {
        if (logicStalled && renderStalled) {
            return FreezeKind.BOTH_THREADS;
        }
        if (logicStalled) {
            return FreezeKind.LOGIC_THREAD;
        }
        if (renderStalled) {
            return FreezeKind.RENDER_THREAD;
        }
        return null;
    }

    private static long elapsedNanos(final long nowNanos, final long startNanos) {
        final long diff = nowNanos - startNanos;
        return diff > 0L ? diff : 0L;
    }

    private static long latestNanos(final long firstNanos, final long secondNanos) {
        return (firstNanos - secondNanos) >= 0L ? firstNanos : secondNanos;
    }

    private static long computeBackoffNanos(final long thresholdNanos, final int emittedSampleIndex) {
        if (emittedSampleIndex <= 1) {
            return Math.max(MIN_FIRST_BACKOFF_NANOS, saturatedMultiply(thresholdNanos, 2L));
        }
        final long scaled = saturatedMultiply(thresholdNanos, 1L << Math.min(emittedSampleIndex, 4));
        return Math.max(MIN_SECOND_BACKOFF_NANOS, scaled);
    }

    private static long saturatedMultiply(final long a, final long b) {
        if (a <= 0L || b <= 0L) {
            return 0L;
        }
        return a > Long.MAX_VALUE / b ? Long.MAX_VALUE : a * b;
    }

}
