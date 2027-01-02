package github.kasuminova.sectorbench.metrics;

import java.util.Arrays;

public final class FrameSampleRecorder {

    public record FrameStats(
            int frameCount,
            double wallSeconds,
            double simSeconds,
            double avgFps,
            double medianFps,
            double low1PercentFps,
            double low01PercentFps,
            double avgFrameMs,
            double p50FrameMs,
            double p95FrameMs,
            double p99FrameMs,
            double maxFrameMs,
            double stdevFrameMs,
            double consecutiveDeltaP95Ms,
            int framesOver33Ms,
            int framesOver50Ms,
            double simSpeedPct
    ) {

        public static FrameStats empty() {
            return new FrameStats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }

    }

    private double[] frameMs;
    private int      count;
    private double   totalFrameMs;
    private double   totalSimSeconds;
    private int      framesOver33Ms;
    private int      framesOver50Ms;

    public FrameSampleRecorder(int initialCapacity) {
        this.frameMs = new double[Math.max(16, initialCapacity)];
    }

    public void record(double frameDurationMs, double simAdvanceSeconds) {
        if (frameDurationMs <= 0.0 || Double.isNaN(frameDurationMs) || Double.isInfinite(frameDurationMs)) {
            return;
        }
        if (count == frameMs.length) {
            frameMs = Arrays.copyOf(frameMs, frameMs.length * 2);
        }
        frameMs[count++] = frameDurationMs;
        totalFrameMs += frameDurationMs;
        if (simAdvanceSeconds > 0.0 && !Double.isNaN(simAdvanceSeconds)) {
            totalSimSeconds += simAdvanceSeconds;
        }
        if (frameDurationMs > 33.333333) {
            framesOver33Ms++;
        }
        if (frameDurationMs > 50.0) {
            framesOver50Ms++;
        }
    }

    public int count() {
        return count;
    }

    public double currentAvgFps() {
        return count > 0 && totalFrameMs > 0.0 ? count / (totalFrameMs / 1000.0) : 0.0;
    }

    public void reset() {
        count = 0;
        totalFrameMs = 0.0;
        totalSimSeconds = 0.0;
        framesOver33Ms = 0;
        framesOver50Ms = 0;
    }

    public FrameStats summarize() {
        if (count == 0 || totalFrameMs <= 0.0) {
            return FrameStats.empty();
        }

        double[] sorted = Arrays.copyOf(frameMs, count);
        Arrays.sort(sorted);

        double wallSec = totalFrameMs / 1000.0;
        double avgMs = totalFrameMs / count;
        double avgFps = count / wallSec;

        double p50Ms = percentileSorted(sorted, 0.50);
        double p95Ms = percentileSorted(sorted, 0.95);
        double p99Ms = percentileSorted(sorted, 0.99);
        double maxMs = sorted[count - 1];
        double medianFps = p50Ms > 0.0 ? 1000.0 / p50Ms : 0.0;

        double low1Fps = worstTailFps(sorted, 0.01);
        double low01Fps = worstTailFps(sorted, 0.001);

        double varianceSum = 0.0;
        for (int i = 0; i < count; i++) {
            double diff = frameMs[i] - avgMs;
            varianceSum += diff * diff;
        }
        double stdevMs = Math.sqrt(varianceSum / count);

        double deltaP95Ms = 0.0;
        if (count >= 2) {
            double[] deltas = new double[count - 1];
            for (int i = 1; i < count; i++) {
                deltas[i - 1] = Math.abs(frameMs[i] - frameMs[i - 1]);
            }
            Arrays.sort(deltas);
            deltaP95Ms = percentileSorted(deltas, 0.95);
        }

        double simSpeedPct = (totalSimSeconds / wallSec) * 100.0;

        return new FrameStats(
                count,
                wallSec,
                totalSimSeconds,
                avgFps,
                medianFps,
                low1Fps,
                low01Fps,
                avgMs,
                p50Ms,
                p95Ms,
                p99Ms,
                maxMs,
                stdevMs,
                deltaP95Ms,
                framesOver33Ms,
                framesOver50Ms,
                simSpeedPct);
    }

    public boolean detectFpsCap(double targetCapFps) {
        if (count < 120 || targetCapFps <= 0.0) {
            return false;
        }
        double targetMs = 1000.0 / targetCapFps;
        double lower = targetMs * 0.94;
        double upper = targetMs * 1.06;
        int nearCap = 0;
        for (int i = 0; i < count; i++) {
            double ms = frameMs[i];
            if (ms >= lower && ms <= upper) {
                nearCap++;
            }
        }
        return (double) nearCap / count >= 0.85;
    }

    private static double percentileSorted(double[] sorted, double ratio) {
        int n = sorted.length;
        if (n == 1) {
            return sorted[0];
        }
        double pos = ratio * (n - 1);
        int lo = (int) Math.floor(pos);
        int hi = Math.min(n - 1, lo + 1);
        double frac = pos - lo;
        return sorted[lo] + (sorted[hi] - sorted[lo]) * frac;
    }

    private static double worstTailFps(double[] sorted, double tailFraction) {
        int tailCount = Math.max(1, (int) Math.ceil(sorted.length * tailFraction));
        double sumMs = 0.0;
        for (int i = sorted.length - tailCount; i < sorted.length; i++) {
            sumMs += sorted[i];
        }
        double avgTailMs = sumMs / tailCount;
        return avgTailMs > 0.0 ? 1000.0 / avgTailMs : 0.0;
    }

}
