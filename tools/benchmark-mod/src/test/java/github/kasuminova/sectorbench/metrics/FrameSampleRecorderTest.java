package github.kasuminova.sectorbench.metrics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameSampleRecorderTest {

    @Test
    void computesPercentilesTailLowFpsConsecutiveDeltaAndSimSpeed() {
        FrameSampleRecorder recorder = new FrameSampleRecorder(16);
        for (int i = 0; i < 98; i++) {
            recorder.record(10.0, 0.010);
        }
        recorder.record(50.0, 0.040);
        recorder.record(100.0, 0.050);
        recorder.record(0.0, 0.01);
        recorder.record(-5.0, 0.01);
        recorder.record(Double.NaN, 0.01);
        recorder.record(Double.POSITIVE_INFINITY, 0.01);

        FrameSampleRecorder.FrameStats stats = recorder.summarize();
        assertEquals(100, stats.frameCount());
        double expectedWallSec = (98 * 10.0 + 50.0 + 100.0) / 1000.0;
        assertEquals(expectedWallSec, stats.wallSeconds(), 1e-6);
        assertEquals(100.0 / expectedWallSec, stats.avgFps(), 1e-4);
        assertEquals(100.0, stats.medianFps(), 1e-4);
        assertEquals(10.0, stats.p50FrameMs(), 1e-4);
        assertEquals(100.0, stats.maxFrameMs(), 1e-4);
        assertEquals(10.0, stats.low1PercentFps(), 1e-4);
        assertEquals(10.0, stats.low01PercentFps(), 1e-4);
        assertEquals(2, stats.framesOver33Ms());
        assertEquals(1, stats.framesOver50Ms());
        double expectedSim = (98 * 0.010 + 0.040 + 0.050) / expectedWallSec * 100.0;
        assertEquals(expectedSim, stats.simSpeedPct(), 1e-3);
        assertTrue(stats.stdevFrameMs() > 0.0);
        assertEquals(0.0, stats.consecutiveDeltaP95Ms(), 1e-4);
    }

    @Test
    void detectsFpsCapAndSupportsResetReuse() {
        FrameSampleRecorder recorder = new FrameSampleRecorder(32);
        for (int i = 0; i < 200; i++) {
            recorder.record(16.6667, 0.0166667);
        }
        assertTrue(recorder.detectFpsCap(60.0));
        assertFalse(recorder.detectFpsCap(120.0));

        recorder.reset();
        assertEquals(0, recorder.count());
        assertEquals(0.0, recorder.currentAvgFps(), 1e-6);

        for (int i = 0; i < 200; i++) {
            recorder.record(8.0 + (i % 5) * 2.0, 0.010);
        }
        assertFalse(recorder.detectFpsCap(60.0));
        assertTrue(recorder.currentAvgFps() > 80.0);
    }

}
