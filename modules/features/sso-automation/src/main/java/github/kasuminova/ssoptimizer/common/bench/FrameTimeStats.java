package github.kasuminova.ssoptimizer.common.bench;

import java.util.Arrays;

/**
 * 战斗帧时间统计计算（毫秒输入），计算平均帧率、分位帧时间以及 1% / 0.1% Low 帧率。
 */
public record FrameTimeStats(
        int frameCount,
        double totalSec,
        double avgFps,
        double medianFps,
        double p1LowFps,
        double p01LowFps,
        double avgFrameMs,
        double p50FrameMs,
        double p95FrameMs,
        double p99FrameMs,
        double maxFrameMs
) {

    public static final FrameTimeStats EMPTY = new FrameTimeStats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);

    public static FrameTimeStats compute(final double[] frameTimesMs, final int count, final double measuredSec) {
        if (count <= 0 || measuredSec <= 0.0) {
            return EMPTY;
        }
        final double[] sorted = Arrays.copyOf(frameTimesMs, count);
        Arrays.sort(sorted);

        double sumMs = 0.0;
        for (int i = 0; i < count; i++) {
            sumMs += sorted[i];
        }
        final double avgFrameMs = sumMs / count;
        final double avgFps = count / measuredSec;
        final double p50Ms = percentile(sorted, 0.50);
        final double p95Ms = percentile(sorted, 0.95);
        final double p99Ms = percentile(sorted, 0.99);
        final double maxMs = sorted[count - 1];
        final double medianFps = p50Ms > 0.0 ? 1000.0 / p50Ms : 0.0;
        final double p1LowFps = tailLowFps(sorted, 0.01);
        final double p01LowFps = tailLowFps(sorted, 0.001);

        return new FrameTimeStats(
                count, measuredSec, avgFps, medianFps, p1LowFps, p01LowFps,
                avgFrameMs, p50Ms, p95Ms, p99Ms, maxMs
        );
    }

    private static double percentile(final double[] sorted, final double p) {
        final int idx = Math.min(sorted.length - 1, Math.max(0, (int) Math.ceil(sorted.length * p) - 1));
        return sorted[idx];
    }

    private static double tailLowFps(final double[] sorted, final double fraction) {
        final int tailCount = Math.max(1, (int) Math.ceil(sorted.length * fraction));
        double sumMs = 0.0;
        for (int i = sorted.length - tailCount; i < sorted.length; i++) {
            sumMs += sorted[i];
        }
        final double meanSlowMs = sumMs / tailCount;
        return meanSlowMs > 0.0 ? 1000.0 / meanSlowMs : 0.0;
    }

}
