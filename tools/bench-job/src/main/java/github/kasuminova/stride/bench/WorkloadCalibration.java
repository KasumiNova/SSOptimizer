package github.kasuminova.stride.bench;

/**
 * 确定性的微秒级 CPU 负载生成器。
 * 启动期标定每微秒所需的位运算迭代次数，避免在微秒级任务中反复调用 {@code System.nanoTime()} 污染调度延迟。
 */
public final class WorkloadCalibration {

    public static volatile long sink;

    private static final int ITERS_PER_US = calibrateItersPerMicrosecond();

    /**
     * S2 异构 LPT 战斗 AI 负载（48 个任务按耗时降序：4×250µs + 12×80µs + 32×15µs）。
     */
    public static final int[] S2_LPT_MICROS = buildS2LptMicros();

    /**
     * S4 多屏障帧内三组任务耗时：AI（40 任务）、Autofire（24 任务）、Fast-time（16 任务）。
     */
    public static final int[] S4_AI_MICROS        = buildPattern(4, 50, 12, 15, 24, 5);
    public static final int[] S4_AUTOFIRE_MICROS  = buildPattern(6, 12, 18, 4, 0, 0);
    public static final int[] S4_FAST_TIME_MICROS = buildPattern(4, 18, 12, 4, 0, 0);

    private WorkloadCalibration() {
    }

    public static int itersForMicros(final int micros) {
        return Math.max(1, micros * ITERS_PER_US);
    }

    public static long burnMicros(final int micros) {
        return burnIters(micros * ITERS_PER_US);
    }

    public static long burnIters(final int iters) {
        long x = 0x9E3779B97F4A7C15L ^ iters;
        for (int i = 0; i < iters; i++) {
            x ^= (x << 13);
            x ^= (x >>> 7);
            x ^= (x << 17);
        }
        return x;
    }

    private static int calibrateItersPerMicrosecond() {
        long acc = 0L;
        for (int i = 0; i < 5; i++) {
            acc ^= burnIters(200_000);
        }
        final int probeIters = 2_000_000;
        long bestNs = Long.MAX_VALUE;
        for (int i = 0; i < 5; i++) {
            final long t0 = System.nanoTime();
            acc ^= burnIters(probeIters);
            final long elapsed = System.nanoTime() - t0;
            if (elapsed < bestNs) {
                bestNs = elapsed;
            }
        }
        sink = acc;
        final double itersPerNs = (double) probeIters / Math.max(1L, bestNs);
        return Math.max(10, (int) Math.round(itersPerNs * 1_000.0));
    }

    private static int[] buildS2LptMicros() {
        return buildPattern(4, 250, 12, 80, 32, 15);
    }

    private static int[] buildPattern(final int c1, final int m1,
                                      final int c2, final int m2,
                                      final int c3, final int m3) {
        final int[] arr = new int[c1 + c2 + c3];
        int p = 0;
        for (int i = 0; i < c1; i++) {
            arr[p++] = m1;
        }
        for (int i = 0; i < c2; i++) {
            arr[p++] = m2;
        }
        for (int i = 0; i < c3; i++) {
            arr[p++] = m3;
        }
        return arr;
    }

}
