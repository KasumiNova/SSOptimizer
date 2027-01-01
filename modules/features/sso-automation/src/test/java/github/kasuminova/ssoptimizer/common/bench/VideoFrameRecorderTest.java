package github.kasuminova.ssoptimizer.common.bench;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VideoFrameRecorderTest {

    @Test
    void disabledByDefaultWhenPropertyUnset() {
        assertFalse(VideoFrameRecorder.isEnabled(), "默认未配置视频路径时必须保持关闭零开销");
    }

    @Test
    void framePacingSchedulesSteadyIntervalsAndClampsLargeLag() {
        final long interval = 33_333_333L;
        assertTrue(VideoFrameRecorder.shouldCapture(1000L, 0L));
        final long next1 = VideoFrameRecorder.computeNextCaptureNs(1000L, 0L, interval);
        assertEquals(1000L + interval, next1);
        assertFalse(VideoFrameRecorder.shouldCapture(next1 - 1L, next1));
        assertTrue(VideoFrameRecorder.shouldCapture(next1 + 5_000_000L, next1));
        // 小抖动保持稳定步进，大卡顿（>2 帧）重新对齐避免突发连抓。
        assertEquals(next1 + interval, VideoFrameRecorder.computeNextCaptureNs(next1 + 5_000_000L, next1, interval));
        final long afterLag = next1 + interval * 5L;
        assertEquals(afterLag + interval, VideoFrameRecorder.computeNextCaptureNs(afterLag, next1, interval));
    }

    @Test
    void ffmpegCommandUsesRawRgbaVflipEvenScaleYuv420pFaststart() {
        final List<String> cmd = VideoFrameRecorder.buildFfmpegCommand(
                "ffmpeg-7.1.exe", 1280, 720, 30, "veryfast", 20, Path.of("out/check.mp4"));
        assertEquals("ffmpeg-7.1.exe", cmd.get(0));
        assertTrue(cmd.contains("rawvideo"));
        assertTrue(cmd.contains("rgba"));
        assertTrue(cmd.contains("1280x720"));
        assertTrue(cmd.contains("vflip,scale=trunc(iw/2)*2:trunc(ih/2)*2"));
        assertTrue(cmd.contains("libx264"));
        assertTrue(cmd.contains("yuv420p"));
        assertTrue(cmd.contains("+faststart"));
    }

    @Test
    void asyncFramePipeFlushesAllQueuedFramesAndRecyclesBuffers() {
        final ByteArrayOutputStream sink = new ByteArrayOutputStream();
        final VideoFrameRecorder.AsyncFramePipe pipe =
                new VideoFrameRecorder.AsyncFramePipe(16, 3, sink, "Test-VideoPipe");
        final byte[] expected = new byte[16 * 10];
        for (int f = 0; f < 10; f++) {
            byte[] buf = null;
            final long deadline = System.nanoTime() + 2_000_000_000L;
            while (buf == null && System.nanoTime() < deadline) {
                buf = pipe.pollFreeBuffer();
                if (buf == null) {
                    Thread.yield();
                }
            }
            assertNotNull(buf, "复用缓冲池应在写线程消费后及时归还");
            for (int i = 0; i < 16; i++) {
                final byte val = (byte) (f * 16 + i);
                buf[i] = val;
                expected[f * 16 + i] = val;
            }
            assertTrue(pipe.enqueueFrame(buf));
        }
        pipe.closeAndJoin(5_000L);
        assertEquals(10L, pipe.capturedFrames());
        assertEquals(10L, pipe.writtenFrames());
        assertEquals(0L, pipe.droppedFrames());
        assertArrayEquals(expected, sink.toByteArray());
        assertFalse(pipe.enqueueFrame(new byte[16]), "关闭后不得再接收新帧");
    }
}
