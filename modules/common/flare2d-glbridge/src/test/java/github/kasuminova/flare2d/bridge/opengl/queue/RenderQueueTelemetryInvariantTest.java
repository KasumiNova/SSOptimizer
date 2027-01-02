package github.kasuminova.flare2d.bridge.opengl.queue;

import github.kasuminova.flare2d.bridge.opengl.telemetry.FlareTelemetryContext;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 锁定渲染队列跨帧等待目标不变量与挂起续跑切片序号语义：
 * {@code flushFrameSegment()} 不得顶替上一受跟踪提交成为回压等待目标；
 * 续跑按 {@code sliceIndex} 递增且不提前重复结算终态。
 */
final class RenderQueueTelemetryInvariantTest {

    @Test
    void flushSegmentDoesNotOverrideTrackedBackpressureTargetAndContinuationIncrementsSlice(@TempDir final Path tempDir) throws Exception {
        final Path jfrFile = tempDir.resolve("queue-telemetry.jfr");
        final RenderQueueImpl queue = new RenderQueueImpl(new FramePool(4), new StallDetector(), RenderQueueImpl.GlErrorProbe.OFF, () -> 0);
        final CountDownLatch frame41Started = new CountDownLatch(1);
        final CountDownLatch releaseFrame41 = new CountDownLatch(1);
        final AtomicBoolean suspendedOnce = new AtomicBoolean(false);

        try (Recording rec = new Recording()) {
            rec.enable("flare2d.Submission").withoutStackTrace();
            rec.enable("flare2d.Replay").withThreshold(Duration.ZERO).withoutStackTrace();
            rec.enable("flare2d.Wait").withThreshold(Duration.ZERO).withoutStackTrace();
            rec.start();

            // 帧 41：受跟踪的帧尾提交（在渲染线程阻塞一小段时间以触发帧 42 回压等待，并模拟一次挂起续跑）。
            FlareTelemetryContext.setCurrentFrameId(41L);
            queue.submit(() -> {
                if (suspendedOnce.compareAndSet(false, true)) {
                    throw SuspendFrameException.INSTANCE;
                }
                frame41Started.countDown();
                try {
                    releaseFrame41.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            queue.swapFramesAndSync();

            assertTrue(frame41Started.await(2, TimeUnit.SECONDS), "帧 41 提交应进入渲染线程回放");

            // 帧 42：先分段提交，再帧尾提交并等待上一受跟踪提交（必须是帧 41 提交，不得被帧 42 分段顶替）。
            FlareTelemetryContext.setCurrentFrameId(42L);
            queue.submit(() -> {});
            queue.flushFrameSegment();

            final Thread releaser = new Thread(() -> {
                try {
                    Thread.sleep(15L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                releaseFrame41.countDown();
            });
            releaser.start();

            queue.submit(() -> {});
            queue.swapFramesAndSync();
            releaser.join(2000L);
            // 排空帧 42 提交，确保全部 Replay 事件写出。
            queue.waitUncounted(() -> {});
            FlareTelemetryContext.setCurrentFrameId(FlareTelemetryContext.MISSING_ID);

            rec.stop();
            rec.dump(jfrFile);
        } finally {
            FlareTelemetryContext.setCurrentFrameId(FlareTelemetryContext.MISSING_ID);
            queue.shutdown();
        }

        long frame41SubId = -1L;
        long frame42SegmentSubId = -1L;
        long frame42EndSubId = -1L;
        final List<RecordedEvent> backpressureWaits = new ArrayList<>();
        final List<RecordedEvent> frame41Replays = new ArrayList<>();

        try (RecordingFile rf = new RecordingFile(jfrFile)) {
            while (rf.hasMoreEvents()) {
                final RecordedEvent ev = rf.readEvent();
                final String name = ev.getEventType().getName();
                if ("flare2d.Submission".equals(name)) {
                    final long fid = ev.getLong("frameId");
                    final String kind = ev.getString("kind");
                    final boolean tracked = ev.getBoolean("tracked");
                    if (fid == 41L && tracked) {
                        frame41SubId = ev.getLong("submissionId");
                    } else if (fid == 42L && "SEGMENT".equals(kind)) {
                        assertFalse(tracked, "flushFrameSegment 提交必须为 tracked=false");
                        frame42SegmentSubId = ev.getLong("submissionId");
                    } else if (fid == 42L && "FRAME_END".equals(kind)) {
                        assertTrue(tracked);
                        frame42EndSubId = ev.getLong("submissionId");
                    }
                } else if ("flare2d.Wait".equals(name) && "BACKPRESSURE".equals(ev.getString("reason"))) {
                    backpressureWaits.add(ev);
                } else if ("flare2d.Replay".equals(name)) {
                    frame41Replays.add(ev);
                }
            }
        }

        assertTrue(frame41SubId > 0L);
        assertTrue(frame42SegmentSubId > frame41SubId);
        assertTrue(frame42EndSubId > frame42SegmentSubId);

        assertEquals(1, backpressureWaits.size(), "帧 42 应记录一次回压等待");
        final RecordedEvent wait = backpressureWaits.get(0);
        assertEquals(42L, wait.getLong("frameId"));
        assertEquals("SUBMISSION", wait.getString("targetKind"));
        assertEquals(frame41SubId, wait.getLong("targetId"), "回压目标必须是帧 41 的提交 ID，不能被帧 42 分段顶替");

        final long finalFrame41SubId = frame41SubId;
        final List<RecordedEvent> f41Slices = frame41Replays.stream()
                .filter(e -> e.getLong("submissionId") == finalFrame41SubId)
                .toList();
        assertEquals(2, f41Slices.size(), "挂起续跑应产生 sliceIndex=0(SUSPENDED) 与 sliceIndex=1(COMPLETED)");
        assertEquals(0, f41Slices.get(0).getInt("sliceIndex"));
        assertEquals("SUSPENDED", f41Slices.get(0).getString("outcome"));
        assertEquals(1, f41Slices.get(1).getInt("sliceIndex"));
        assertEquals("COMPLETED", f41Slices.get(1).getString("outcome"));
    }

}
