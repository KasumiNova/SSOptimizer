package github.kasuminova.ssoptimizer.common.frame;

import java.util.Locale;
import java.util.Objects;
import java.util.function.LongSupplier;

public final class FrameIdleSampler {

    static final long WINDOW_NANOS        = 1_000_000_000L;
    static final long MAX_FRAME_GAP_NANOS = 500_000_000L;

    private static volatile LongSupplier logicBackpressureNanosSupplier = () -> 0L;
    private static volatile LongSupplier renderIdleNanosSupplier        = () -> 0L;

    private boolean initialized;
    private long    lastFrameNanos;
    private long    lastLogicIdleTotalNanos;
    private long    lastRenderIdleTotalNanos;
    private long    windowElapsedNanos;
    private long    windowLogicIdleNanos;
    private long    windowRenderIdleNanos;
    private int     windowFrames;
    private int     fps;
    private int     logicIdlePercent;
    private int     renderIdlePercent;

    public static void configureRenderQueueMetrics(final LongSupplier logicBackpressureSupplier,
                                                   final LongSupplier renderIdleSupplier) {
        logicBackpressureNanosSupplier = Objects.requireNonNull(logicBackpressureSupplier, "logicBackpressureSupplier");
        renderIdleNanosSupplier = Objects.requireNonNull(renderIdleSupplier, "renderIdleSupplier");
    }

    public boolean recordFrameNow() {
        final long nowNanos = System.nanoTime();
        final long logicIdleTotalNanos = FramePacer.logicSleepIdleNanos() + logicBackpressureNanosSupplier.getAsLong();
        final long renderIdleTotalNanos = renderIdleNanosSupplier.getAsLong();
        return recordFrame(nowNanos, logicIdleTotalNanos, renderIdleTotalNanos);
    }

    boolean recordFrame(final long nowNanos,
                        final long logicIdleTotalNanos,
                        final long renderIdleTotalNanos) {
        if (!initialized) {
            initialized = true;
            lastFrameNanos = nowNanos;
            lastLogicIdleTotalNanos = logicIdleTotalNanos;
            lastRenderIdleTotalNanos = renderIdleTotalNanos;
            return false;
        }
        final long dtNanos = nowNanos - lastFrameNanos;
        final long dLogicNanos = Math.max(0L, logicIdleTotalNanos - lastLogicIdleTotalNanos);
        final long dRenderNanos = Math.max(0L, renderIdleTotalNanos - lastRenderIdleTotalNanos);
        lastFrameNanos = nowNanos;
        lastLogicIdleTotalNanos = logicIdleTotalNanos;
        lastRenderIdleTotalNanos = renderIdleTotalNanos;

        if (dtNanos <= 0L || dtNanos > MAX_FRAME_GAP_NANOS) {
            resetWindow();
            return false;
        }

        windowElapsedNanos += dtNanos;
        windowLogicIdleNanos += dLogicNanos;
        windowRenderIdleNanos += dRenderNanos;
        windowFrames++;

        if (windowElapsedNanos < WINDOW_NANOS) {
            return false;
        }

        fps = windowFrames;
        logicIdlePercent = toClampedPercent(windowLogicIdleNanos, windowElapsedNanos);
        renderIdlePercent = toClampedPercent(windowRenderIdleNanos, windowElapsedNanos);
        resetWindow();
        return true;
    }

    public int fps() {
        return fps;
    }

    public int logicIdlePercent() {
        return logicIdlePercent;
    }

    public int renderIdlePercent() {
        return renderIdlePercent;
    }

    public static String formatHudText(final int fps,
                                       final int logicIdlePercent,
                                       final int renderIdlePercent) {
        return String.format(
                Locale.ROOT,
                "FPS: %3d, Logic Idle: %3d%%, Render Idle: %3d%%",
                fps,
                logicIdlePercent,
                renderIdlePercent
        );
    }

    private void resetWindow() {
        windowElapsedNanos = 0L;
        windowLogicIdleNanos = 0L;
        windowRenderIdleNanos = 0L;
        windowFrames = 0;
    }

    private static int toClampedPercent(final long idleNanos, final long elapsedNanos) {
        if (idleNanos <= 0L || elapsedNanos <= 0L) {
            return 0;
        }
        if (idleNanos >= elapsedNanos) {
            return 100;
        }
        final long rounded = Math.round((idleNanos * 100.0) / elapsedNanos);
        return (int) Math.max(0L, Math.min(100L, rounded));
    }

}
