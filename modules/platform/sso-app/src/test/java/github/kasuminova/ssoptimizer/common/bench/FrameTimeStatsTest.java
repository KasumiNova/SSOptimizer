package github.kasuminova.ssoptimizer.common.bench;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FrameTimeStatsTest {

    @Test
    void computesPercentilesAndTailLowFps() {
        double[] samples = new double[100];
        for (int i = 0; i < 95; i++) {
            samples[i] = 10.0;
        }
        for (int i = 95; i < 99; i++) {
            samples[i] = 20.0;
        }
        samples[99] = 50.0;

        FrameTimeStats stats = FrameTimeStats.compute(samples, 100, 1.08);

        assertEquals(100, stats.frameCount());
        assertEquals(100.0 / 1.08, stats.avgFps(), 0.01);
        assertEquals(10.0, stats.p50FrameMs(), 0.001);
        assertEquals(10.0, stats.p95FrameMs(), 0.001);
        assertEquals(20.0, stats.p99FrameMs(), 0.001);
        assertEquals(50.0, stats.maxFrameMs(), 0.001);
        assertEquals(100.0, stats.medianFps(), 0.01);
        // Slowest 1% of 100 frames = 1 frame (50ms -> 20 FPS)
        assertEquals(20.0, stats.p1LowFps(), 0.01);
        assertEquals(20.0, stats.p01LowFps(), 0.01);
    }

    @Test
    void distinguishesOnePercentAndPointOnePercentLowFps() {
        double[] samples = new double[1000];
        for (int i = 0; i < 990; i++) {
            samples[i] = 10.0;
        }
        for (int i = 990; i < 999; i++) {
            samples[i] = 20.0;
        }
        samples[999] = 100.0;

        FrameTimeStats stats = FrameTimeStats.compute(samples, 1000, 10.18);

        assertEquals(1000, stats.frameCount());
        // Slowest 0.1% = 1 frame (100ms -> 10 FPS)
        assertEquals(10.0, stats.p01LowFps(), 0.01);
        // Slowest 1% = 10 frames (9*20 + 100 = 280ms -> mean 28ms -> 35.714 FPS)
        assertEquals(1000.0 / 28.0, stats.p1LowFps(), 0.01);
        assertEquals(10.0, stats.p99FrameMs(), 0.001);
        assertEquals(100.0, stats.maxFrameMs(), 0.001);
    }

    @Test
    void emptyInputReturnsZeroStats() {
        FrameTimeStats stats = FrameTimeStats.compute(new double[0], 0, 0.0);
        assertEquals(0, stats.frameCount());
        assertEquals(0.0, stats.avgFps(), 0.001);
        assertEquals(0.0, stats.p1LowFps(), 0.001);
    }

}
