package github.kasuminova.ssoptimizer.common.bench;

import org.apache.log4j.Logger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 视觉目检专用（方案 A）可选离线视频录制器：仅在显式配置 {@code -Dssoptimizer.bench.video.path} 时启用，
 * 默认关闭（{@link #isEnabled()} 为编译期常量 {@code false}，正常性能压测与游戏运行零开销）。
 * <p>
 * 启用后在渲染线程 {@code Display.update} 换帧前从 {@code GL_BACK} 抓取原始 RGBA 帧，
 * 经有界复用缓冲异步写入 FFmpeg 管道输出 H.264 MP4，支持 Windows 隐藏独立桌面零弹窗录制。
 */
public final class VideoFrameRecorder {
    private static final Logger LOGGER = Logger.getLogger(VideoFrameRecorder.class);

    public static final String VIDEO_PATH_PROPERTY   = "ssoptimizer.bench.video.path";
    public static final String VIDEO_FPS_PROPERTY    = "ssoptimizer.bench.video.fps";
    public static final String VIDEO_FFMPEG_PROPERTY = "ssoptimizer.bench.video.ffmpeg";
    public static final String VIDEO_CRF_PROPERTY    = "ssoptimizer.bench.video.crf";
    public static final String VIDEO_PRESET_PROPERTY = "ssoptimizer.bench.video.preset";

    private static final int BUFFER_POOL_SLOTS = 3;
    private static final long FINISH_TIMEOUT_MS = 20_000L;
    private static final byte[] POISON_FRAME = new byte[0];

    private static final String VIDEO_PATH_RAW = System.getProperty(VIDEO_PATH_PROPERTY, "").trim();
    private static final boolean ENABLED = !VIDEO_PATH_RAW.isEmpty();
    private static final int TARGET_FPS = clampInt(parseIntProperty(VIDEO_FPS_PROPERTY, 30), 1, 60);
    private static final int CRF = clampInt(parseIntProperty(VIDEO_CRF_PROPERTY, 20), 14, 32);
    private static final String PRESET = nonBlankOr(System.getProperty(VIDEO_PRESET_PROPERTY, "veryfast"), "veryfast");
    private static final String FFMPEG_BIN = nonBlankOr(System.getProperty(VIDEO_FFMPEG_PROPERTY, "ffmpeg"), "ffmpeg");
    private static final long FRAME_INTERVAL_NS = 1_000_000_000L / TARGET_FPS;

    private static final Object CAPTURE_LOCK = new Object();
    private static final AtomicBoolean SHUTDOWN_HOOK_REGISTERED = new AtomicBoolean(false);

    private static volatile boolean recordingActive;
    private static volatile boolean failed;
    private static Session activeSession;
    private static long nextFrameNs;

    private VideoFrameRecorder() {
    }

    public static boolean isEnabled() {
        return ENABLED;
    }

    public static void startRecording() {
        if (!ENABLED) {
            return;
        }
        registerShutdownHookOnce();
        synchronized (CAPTURE_LOCK) {
            failed = false;
            nextFrameNs = 0L;
            recordingActive = true;
        }
        LOGGER.info("[SSO-Video] recording armed: output=" + VIDEO_PATH_RAW
                + ", fps=" + TARGET_FPS + ", ffmpeg=" + FFMPEG_BIN);
    }

    /** 必须在持有 OpenGL 上下文的渲染线程（换帧前）调用。 */
    public static void onRenderThreadFrame() {
        if (!ENABLED || !recordingActive || failed) {
            return;
        }
        synchronized (CAPTURE_LOCK) {
            if (!recordingActive || failed) {
                return;
            }
            if (!FramebufferCapture.isDisplayCreated()) {
                return;
            }
            final int width = FramebufferCapture.displayWidth();
            final int height = FramebufferCapture.displayHeight();
            if (width <= 0 || height <= 0) {
                return;
            }
            final long nowNs = System.nanoTime();
            if (!shouldCapture(nowNs, nextFrameNs)) {
                return;
            }
            nextFrameNs = computeNextCaptureNs(nowNs, nextFrameNs, FRAME_INTERVAL_NS);

            if (activeSession == null) {
                try {
                    activeSession = Session.start(Path.of(VIDEO_PATH_RAW), FFMPEG_BIN, width, height, TARGET_FPS, PRESET, CRF);
                } catch (IOException | RuntimeException e) {
                    failed = true;
                    recordingActive = false;
                    LOGGER.error("[SSO-Video] failed to start FFmpeg encoder", e);
                    return;
                }
            }
            final Session session = activeSession;
            if (width != session.width || height != session.height) {
                return;
            }
            final byte[] buf = session.pipe.pollFreeBuffer();
            if (buf == null) {
                session.pipe.recordDropped();
                return;
            }
            try {
                FramebufferCapture.readBackBufferRawRgba(width, height, buf);
            } catch (IOException | RuntimeException e) {
                session.pipe.returnUnusedBuffer(buf);
                failed = true;
                recordingActive = false;
                LOGGER.error("[SSO-Video] GL_BACK readback failed, stopping video recording", e);
                return;
            }
            session.pipe.enqueueFrame(buf);
        }
    }

    public static void finishAndWait() {
        if (!ENABLED) {
            return;
        }
        final Session session;
        synchronized (CAPTURE_LOCK) {
            recordingActive = false;
            session = activeSession;
            activeSession = null;
        }
        if (session != null) {
            session.closeAndWait(FINISH_TIMEOUT_MS);
        }
    }

    static boolean shouldCapture(final long nowNs, final long scheduledNextNs) {
        return scheduledNextNs == 0L || nowNs >= scheduledNextNs;
    }

    static long computeNextCaptureNs(final long nowNs, final long scheduledNextNs, final long intervalNs) {
        if (scheduledNextNs == 0L || nowNs - scheduledNextNs > intervalNs * 2L) {
            return nowNs + intervalNs;
        }
        return scheduledNextNs + intervalNs;
    }

    static List<String> buildFfmpegCommand(final String ffmpegBin,
                                           final int width,
                                           final int height,
                                           final int fps,
                                           final String preset,
                                           final int crf,
                                           final Path outputPath) {
        final List<String> cmd = new ArrayList<>();
        cmd.add(ffmpegBin);
        cmd.add("-y");
        cmd.add("-loglevel");
        cmd.add("warning");
        cmd.add("-f");
        cmd.add("rawvideo");
        cmd.add("-pix_fmt");
        cmd.add("rgba");
        cmd.add("-s:v");
        cmd.add(width + "x" + height);
        cmd.add("-r");
        cmd.add(Integer.toString(fps));
        cmd.add("-i");
        cmd.add("pipe:0");
        cmd.add("-vf");
        cmd.add("vflip,scale=trunc(iw/2)*2:trunc(ih/2)*2");
        cmd.add("-c:v");
        cmd.add("libx264");
        cmd.add("-preset");
        cmd.add(preset);
        cmd.add("-crf");
        cmd.add(Integer.toString(crf));
        cmd.add("-pix_fmt");
        cmd.add("yuv420p");
        cmd.add("-movflags");
        cmd.add("+faststart");
        cmd.add(outputPath.toAbsolutePath().toString());
        return cmd;
    }

    private static void registerShutdownHookOnce() {
        if (SHUTDOWN_HOOK_REGISTERED.compareAndSet(false, true)) {
            Runtime.getRuntime().addShutdownHook(new Thread(VideoFrameRecorder::finishAndWait, "SSOptimizer-VideoShutdown"));
        }
    }

    private static int parseIntProperty(final String property, final int defaultValue) {
        final String raw = System.getProperty(property, "").trim();
        if (raw.isEmpty()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static int clampInt(final int v, final int min, final int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static String nonBlankOr(final String raw, final String fallback) {
        if (raw == null) {
            return fallback;
        }
        final String trimmed = raw.trim();
        return trimmed.isEmpty() ? fallback : trimmed;
    }

    /** 可独立于 OpenGL / FFmpeg 进行单测的有界异步帧写入管道。 */
    static final class AsyncFramePipe {
        private final int frameBytes;
        private final ArrayBlockingQueue<byte[]> freeBuffers;
        private final ArrayBlockingQueue<byte[]> pendingFrames;
        private final OutputStream sink;
        private final Thread writerThread;
        private volatile boolean closed;
        private volatile IOException writeFailure;
        private long capturedFrames;
        private long writtenFrames;
        private long droppedFrames;

        AsyncFramePipe(final int frameBytes, final int slots, final OutputStream sink, final String threadName) {
            this.frameBytes = frameBytes;
            this.freeBuffers = new ArrayBlockingQueue<>(slots);
            this.pendingFrames = new ArrayBlockingQueue<>(slots + 1);
            this.sink = sink;
            for (int i = 0; i < slots; i++) {
                this.freeBuffers.add(new byte[frameBytes]);
            }
            this.writerThread = new Thread(this::drainLoop, threadName);
            this.writerThread.setDaemon(true);
            this.writerThread.start();
        }

        byte[] pollFreeBuffer() {
            if (closed || writeFailure != null) {
                return null;
            }
            return freeBuffers.poll();
        }

        void returnUnusedBuffer(final byte[] buf) {
            if (buf != null) {
                freeBuffers.offer(buf);
            }
        }

        void recordDropped() {
            droppedFrames++;
        }

        boolean enqueueFrame(final byte[] buf) {
            if (closed || writeFailure != null) {
                freeBuffers.offer(buf);
                droppedFrames++;
                return false;
            }
            if (pendingFrames.offer(buf)) {
                capturedFrames++;
                return true;
            }
            freeBuffers.offer(buf);
            droppedFrames++;
            return false;
        }

        void closeAndJoin(final long timeoutMs) {
            closed = true;
            if (writerThread.isAlive()) {
                if (!pendingFrames.offer(POISON_FRAME)) {
                    pendingFrames.clear();
                    pendingFrames.offer(POISON_FRAME);
                }
                try {
                    writerThread.join(timeoutMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            try {
                sink.close();
            } catch (IOException ignored) {
                // 管道已由写线程或对端关闭
            }
        }

        long capturedFrames() {
            return capturedFrames;
        }

        long writtenFrames() {
            return writtenFrames;
        }

        long droppedFrames() {
            return droppedFrames;
        }

        IOException writeFailure() {
            return writeFailure;
        }

        private void drainLoop() {
            try {
                while (true) {
                    final byte[] frame = pendingFrames.take();
                    if (frame == POISON_FRAME) {
                        break;
                    }
                    sink.write(frame, 0, frameBytes);
                    writtenFrames++;
                    freeBuffers.offer(frame);
                }
                sink.flush();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException e) {
                writeFailure = e;
            } finally {
                try {
                    sink.close();
                } catch (IOException ignored) {
                    // 忽略关闭异常
                }
            }
        }
    }

    private static final class Session {
        private final Path outputPath;
        private final int width;
        private final int height;
        private final Process process;
        private final AsyncFramePipe pipe;
        private final Thread stderrThread;
        private final Deque<String> stderrTail = new ArrayDeque<>(24);

        private Session(final Path outputPath,
                        final int width,
                        final int height,
                        final Process process,
                        final AsyncFramePipe pipe) {
            this.outputPath = outputPath;
            this.width = width;
            this.height = height;
            this.process = process;
            this.pipe = pipe;
            this.stderrThread = new Thread(() -> drainStderr(process.getErrorStream()), "SSOptimizer-VideoStderr");
            this.stderrThread.setDaemon(true);
            this.stderrThread.start();
        }

        static Session start(final Path outputPath,
                             final String ffmpegBin,
                             final int width,
                             final int height,
                             final int fps,
                             final String preset,
                             final int crf) throws IOException {
            final Path parent = outputPath.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            final int frameBytes = Math.multiplyExact(Math.multiplyExact(width, height), 4);
            final List<String> cmd = buildFfmpegCommand(ffmpegBin, width, height, fps, preset, crf, outputPath);
            final ProcessBuilder pb = new ProcessBuilder(cmd);
            final Process proc = pb.start();
            final AsyncFramePipe pipe = new AsyncFramePipe(frameBytes, BUFFER_POOL_SLOTS, proc.getOutputStream(), "SSOptimizer-VideoEncoder");
            LOGGER.info("[SSO-Video] FFmpeg started: " + width + "x" + height + "@" + fps + "fps -> " + outputPath.toAbsolutePath());
            return new Session(outputPath, width, height, proc, pipe);
        }

        private void drainStderr(final InputStream err) {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(err, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    synchronized (stderrTail) {
                        if (stderrTail.size() >= 20) {
                            stderrTail.removeFirst();
                        }
                        stderrTail.addLast(line);
                    }
                }
            } catch (IOException ignored) {
                // 进程退出关闭流
            }
        }

        void closeAndWait(final long timeoutMs) {
            pipe.closeAndJoin(timeoutMs / 2L);
            int exitCode = -1;
            boolean exited = false;
            try {
                exited = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
                if (exited) {
                    exitCode = process.exitValue();
                } else {
                    process.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            }
            try {
                stderrThread.join(1_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            final String tail;
            synchronized (stderrTail) {
                tail = String.join(" | ", stderrTail);
            }
            if (exited && exitCode == 0 && pipe.writeFailure() == null) {
                LOGGER.info("[SSO-Video] recorded cleanly: path=" + outputPath.toAbsolutePath()
                        + " captured=" + pipe.capturedFrames()
                        + " written=" + pipe.writtenFrames()
                        + " dropped=" + pipe.droppedFrames());
            } else {
                LOGGER.warn("[SSO-Video] finished with issue: exited=" + exited + " exitCode=" + exitCode
                        + " written=" + pipe.writtenFrames() + " dropped=" + pipe.droppedFrames()
                        + (pipe.writeFailure() != null ? " writeErr=" + pipe.writeFailure() : "")
                        + (tail.isEmpty() ? "" : " stderr=" + tail));
            }
        }
    }
}
