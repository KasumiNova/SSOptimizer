package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionProgressTracker.ProgressSnapshot;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionSupport.Format;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TextureCompressionProgressTrackerTest {

    @Test
    void estimateWorkUnitsScalesWithMipLevelsFormatAndQuality() {
        final long bc1Fast = TextureCompressionProgressTracker.estimateWorkUnits(
                256, 256, 1, Format.BC1, NativeTextureCompressor.QUALITY_FAST);
        final long bc3Normal = TextureCompressionProgressTracker.estimateWorkUnits(
                256, 256, 1, Format.BC3, NativeTextureCompressor.QUALITY_NORMAL);
        final long bc7Normal = TextureCompressionProgressTracker.estimateWorkUnits(
                256, 256, 1, Format.BC7, NativeTextureCompressor.QUALITY_NORMAL);
        final long bc7High = TextureCompressionProgressTracker.estimateWorkUnits(
                256, 256, 1, Format.BC7, NativeTextureCompressor.QUALITY_HIGH);
        final long bc7FullMip = TextureCompressionProgressTracker.estimateWorkUnits(
                256, 256, SsobcContainer.fullChainLevels(256, 256), Format.BC7, NativeTextureCompressor.QUALITY_NORMAL);

        assertTrue(bc1Fast < bc3Normal);
        assertTrue(bc3Normal < bc7Normal);
        assertTrue(bc7Normal < bc7High);
        assertTrue(bc7FullMip > bc7Normal);
    }

    @Test
    void suppressesBriefSingleTaskFlashAndShowsWhenDelayOrCountThresholdReached() {
        final TextureCompressionProgressTracker tracker = new TextureCompressionProgressTracker();
        final long t0 = 1_000_000_000L;

        tracker.onTaskSubmitted(100L, t0);
        assertFalse(tracker.snapshot(t0 + 50_000_000L).visible(), "极短单任务不应立刻闪烁显示");
        tracker.onTaskFinished(100L, 40_000_000L, true, t0 + 60_000_000L);
        assertFalse(tracker.snapshot(t0 + 70_000_000L).visible(), "未显示即完成的短任务不应滞留");

        final long t1 = t0 + 1_000_000_000L;
        tracker.onTaskSubmitted(500L, t1);
        final ProgressSnapshot afterDelay = tracker.snapshot(
                t1 + TextureCompressionProgressTracker.SHOW_DELAY_NANOS + 10_000_000L);
        assertTrue(afterDelay.visible(), "超过防瞬闪延迟后应开始显示");
        assertEquals(0L, afterDelay.completedTasks());
        assertEquals(1L, afterDelay.totalTasks());
        assertEquals(-1L, afterDelay.estimatedRemainingMillis());
    }

    @Test
    void tracksWeightedProgressEtaCountdownAndFadeOutLifecycle() {
        final TextureCompressionProgressTracker tracker = new TextureCompressionProgressTracker();
        tracker.setWorkerThreadCount(4);
        final long t0 = 5_000_000_000L;

        for (int i = 0; i < 4; i++) {
            tracker.onTaskSubmitted(1_000L, t0);
        }
        final ProgressSnapshot immediate = tracker.snapshot(t0);
        assertTrue(immediate.visible(), "达到任务数门限后应立即触发显示");
        assertEquals(0.0f, immediate.progress(), 0.001f);

        // 经过 1 秒完成一半工作量（2000 / 4000），预计剩余约 1 秒。
        tracker.onTaskFinished(1_000L, 800_000_000L, true, t0 + 500_000_000L);
        tracker.onTaskFinished(1_000L, 800_000_000L, true, t0 + 1_000_000_000L);

        final ProgressSnapshot mid = tracker.snapshot(t0 + 1_000_000_000L);
        assertTrue(mid.visible());
        assertFalse(mid.completed());
        assertEquals(0.5f, mid.progress(), 0.01f);
        assertEquals(2L, mid.completedTasks());
        assertEquals(4L, mid.totalTasks());
        assertTrue(mid.estimatedRemainingMillis() >= 500L && mid.estimatedRemainingMillis() <= 3_000L,
                "ETA 应落在合理区间内，实际: " + mid.estimatedRemainingMillis());

        // 挂钟推进 400ms 时，倒计时应递减。
        final ProgressSnapshot later = tracker.snapshot(t0 + 1_400_000_000L);
        assertTrue(later.estimatedRemainingMillis() <= mid.estimatedRemainingMillis());

        // 再完成 1 个任务后仍剩 1 个，进度不超过 0.99。
        tracker.onTaskFinished(1_000L, 500_000_000L, true, t0 + 1_500_000_000L);
        assertEquals(0.75f, tracker.snapshot(t0 + 1_500_000_000L).progress(), 0.01f);

        // 全部完成后进入滞留与淡出阶段。
        final long doneAt = t0 + 2_000_000_000L;
        tracker.onTaskFinished(1_000L, 500_000_000L, false, doneAt);

        final ProgressSnapshot holding = tracker.snapshot(doneAt + 200_000_000L);
        assertTrue(holding.visible());
        assertTrue(holding.completed());
        assertEquals(1.0f, holding.progress(), 0.001f);
        assertEquals(1.0f, holding.alpha(), 0.01f);
        assertEquals(1L, holding.failedTasks());

        final ProgressSnapshot fading = tracker.snapshot(
                doneAt + TextureCompressionProgressTracker.COMPLETION_HOLD_NANOS
                        + TextureCompressionProgressTracker.FADE_OUT_NANOS / 2L);
        assertTrue(fading.visible());
        assertTrue(fading.alpha() > 0.1f && fading.alpha() < 0.9f);

        final ProgressSnapshot hidden = tracker.snapshot(
                doneAt + TextureCompressionProgressTracker.COMPLETION_HOLD_NANOS
                        + TextureCompressionProgressTracker.FADE_OUT_NANOS + 1_000_000L);
        assertFalse(hidden.visible());
    }

    @Test
    void mergesCloseSubmissionsAndStartsFreshBatchAfterMergeWindow() {
        final TextureCompressionProgressTracker tracker = new TextureCompressionProgressTracker();
        final long t0 = 10_000_000_000L;

        for (int i = 0; i < 4; i++) {
            tracker.onTaskSubmitted(100L, t0);
            tracker.onTaskFinished(100L, 10_000_000L, true, t0 + 50_000_000L);
        }

        // 合并窗口内追加较大工作量的新任务，延续原批次并按已有吞吐重新估算 ETA（不卡在 < 1秒）。
        tracker.onTaskSubmitted(20_000L, t0 + 100_000_000L);
        final ProgressSnapshot merged = tracker.snapshot(t0 + 100_000_000L);
        assertEquals(4L, merged.completedTasks());
        assertEquals(5L, merged.totalTasks());
        assertTrue(merged.estimatedRemainingMillis() >= 1_000L,
                "合并进大图任务后 ETA 应重新估算而非停在 < 1秒，实际: " + merged.estimatedRemainingMillis());
        tracker.onTaskFinished(20_000L, 10_000_000L, true, t0 + 120_000_000L);

        // 超过合并窗口后再投递，开启全新批次。
        final long nextBatchAt = t0 + 120_000_000L + TextureCompressionProgressTracker.BATCH_MERGE_WINDOW_NANOS + 50_000_000L;
        for (int i = 0; i < 4; i++) {
            tracker.onTaskSubmitted(100L, nextBatchAt);
        }
        final ProgressSnapshot fresh = tracker.snapshot(nextBatchAt);
        assertEquals(0L, fresh.completedTasks());
        assertEquals(4L, fresh.totalTasks());
    }

    @Test
    void droppingAllPendingTasksHidesProgressImmediately() {
        final TextureCompressionProgressTracker tracker = new TextureCompressionProgressTracker();
        final long t0 = 20_000_000_000L;

        for (int i = 0; i < 4; i++) {
            tracker.onTaskSubmitted(200L, t0);
        }
        assertTrue(tracker.snapshot(t0).visible());

        for (int i = 0; i < 4; i++) {
            tracker.onTaskDropped(200L, t0 + 10_000_000L);
        }
        assertFalse(tracker.snapshot(t0 + 20_000_000L).visible());
    }

    @Test
    void formatsRemainingDurationAndStatusText() {
        assertEquals("计算中...", TextureCompressionProgressTracker.formatRemainingTime(-1L));
        assertEquals("< 1秒", TextureCompressionProgressTracker.formatRemainingTime(400L));
        assertEquals("12秒", TextureCompressionProgressTracker.formatRemainingTime(12_200L));
        assertEquals("1分05秒", TextureCompressionProgressTracker.formatRemainingTime(65_000L));
        assertEquals("1小时02分", TextureCompressionProgressTracker.formatRemainingTime(3_720_000L));

        final ProgressSnapshot running = new ProgressSnapshot(
                true, 1.0f, 0.42f, 21L, 0L, 50L, 29L, 8_000L, false);
        assertEquals("BC纹理压缩 42% (21/50) · 预计剩余 8秒",
                TextureCompressionProgressTracker.formatStatusText(running));

        final ProgressSnapshot done = new ProgressSnapshot(
                true, 1.0f, 1.0f, 50L, 0L, 50L, 0L, 0L, true);
        assertEquals("BC纹理压缩完成 (50/50)",
                TextureCompressionProgressTracker.formatStatusText(done));
    }
}
