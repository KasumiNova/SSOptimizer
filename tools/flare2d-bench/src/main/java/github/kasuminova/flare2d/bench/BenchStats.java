package github.kasuminova.flare2d.bench;

import org.jspecify.annotations.Nullable;

import java.util.Arrays;

/**
 * 单组基准实验的汇总统计（CPU 提交耗时、硬件 GPU 耗时、合批与像素校验状态）。
 */
public record BenchStats(
        String suite,
        String caseName,
        int frames,
        double cpuAvgMs,
        double cpuP50Ms,
        double cpuP95Ms,
        double gpuAvgMs,
        double gpuP50Ms,
        double gpuP95Ms,
        double drawsPerFrame,
        double batchesPerFrame,
        double uploadMbPerFrame,
        String breaksSummary,
        String verifyStatus,
        String note
) {

    public static BenchStats fromSamples(final String suite,
                                         final String caseName,
                                         final long[] cpuNsSamples,
                                         final long @Nullable [] gpuNsSamples,
                                         final double drawsPerFrame,
                                         final double batchesPerFrame,
                                         final double uploadMbPerFrame,
                                         final @Nullable String breaksSummary,
                                         final @Nullable String verifyStatus,
                                         final @Nullable String note) {
        final double[] cpuMs = toSortedMs(cpuNsSamples);
        final double[] gpuMs = toSortedMs(gpuNsSamples);
        return new BenchStats(
                suite,
                caseName,
                cpuNsSamples.length,
                average(cpuMs),
                percentile(cpuMs, 0.50),
                percentile(cpuMs, 0.95),
                gpuMs.length == 0 ? Double.NaN : average(gpuMs),
                gpuMs.length == 0 ? Double.NaN : percentile(gpuMs, 0.50),
                gpuMs.length == 0 ? Double.NaN : percentile(gpuMs, 0.95),
                drawsPerFrame,
                batchesPerFrame,
                uploadMbPerFrame,
                breaksSummary == null ? "" : breaksSummary,
                verifyStatus == null ? "-" : verifyStatus,
                note == null ? "" : note
        );
    }

    public double batchRatio() {
        if (batchesPerFrame <= 0.0) {
            return 0.0;
        }
        return drawsPerFrame / batchesPerFrame;
    }

    public double cpuUsPerBatch() {
        if (batchesPerFrame <= 0.0) {
            return Double.NaN;
        }
        return (cpuAvgMs * 1000.0) / batchesPerFrame;
    }

    private static double[] toSortedMs(final long @Nullable [] samplesNs) {
        if (samplesNs == null || samplesNs.length == 0) {
            return new double[0];
        }
        final double[] ms = new double[samplesNs.length];
        for (int i = 0; i < samplesNs.length; i++) {
            ms[i] = samplesNs[i] / 1_000_000.0;
        }
        Arrays.sort(ms);
        return ms;
    }

    private static double average(final double[] sorted) {
        if (sorted.length == 0) {
            return Double.NaN;
        }
        double sum = 0.0;
        for (final double v : sorted) {
            sum += v;
        }
        return sum / sorted.length;
    }

    private static double percentile(final double[] sorted, final double p) {
        if (sorted.length == 0) {
            return Double.NaN;
        }
        final int idx = Math.min(sorted.length - 1, Math.max(0, (int) Math.ceil(sorted.length * p) - 1));
        return sorted[idx];
    }

}
