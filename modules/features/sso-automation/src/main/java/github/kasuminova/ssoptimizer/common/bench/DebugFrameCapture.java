package github.kasuminova.ssoptimizer.common.bench;

import github.kasuminova.ssoptimizer.util.buffer.DirectBufferLease;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import javax.imageio.ImageIO;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 必须在持有 GL 上下文的 Display.update 调用线程执行。
 */
public final class DebugFrameCapture {

    private static final Logger LOGGER = Logger.getLogger(DebugFrameCapture.class);

    private static final @Nullable String CAPTURE_DIR = System.getProperty("ssoptimizer.debug.framecapture.dir");

    private static final int CAPTURE_FRAME = Integer.getInteger("ssoptimizer.debug.framecapture.frame", 600);

    private static final Set<Integer> CAPTURE_FRAMES = parseCaptureFrames();

    private static int frameCounter;

    private DebugFrameCapture() {
    }

    private static Set<Integer> parseCaptureFrames() {
        String list = System.getProperty("ssoptimizer.debug.framecapture.frames");
        if (list == null || list.isBlank()) {
            return Collections.singleton(CAPTURE_FRAME);
        }
        Set<Integer> frames = new TreeSet<>();
        for (String token : list.split(",")) {
            frames.add(Integer.parseInt(token.trim()));
        }
        return frames;
    }

    public static void onDisplayUpdate() {
        if (VideoFrameRecorder.isEnabled()) {
            VideoFrameRecorder.onRenderThreadFrame();
        }
        final String captureDir = CAPTURE_DIR;
        if (captureDir == null) {
            return;
        }
        frameCounter++;
        if (!CAPTURE_FRAMES.contains(frameCounter)) {
            return;
        }
        try {
            // 先排空历史 GL 错误，避免污染本次抓帧诊断。
            Map<Integer, Integer> pendingErrors = drainGlErrors();

            final String viewport;
            final String scissor;
            final int fboBinding;
            final String proj;
            try (DirectBufferLease intLease = DirectBufferPool.global().borrow(16 * Integer.BYTES);
                 DirectBufferLease floatLease = DirectBufferPool.global().borrow(16 * Float.BYTES)) {
                IntBuffer ints = intLease.buffer().asIntBuffer();
                ints.limit(16);
                GL11.glGetInteger(GL11.GL_VIEWPORT, ints);
                viewport = ints.get(0) + "," + ints.get(1) + " " + ints.get(2) + "x" + ints.get(3);
                ints.clear().limit(16);
                GL11.glGetInteger(GL11.GL_SCISSOR_BOX, ints);
                scissor = GL11.glGetBoolean(GL11.GL_SCISSOR_TEST)
                        ? ints.get(0) + "," + ints.get(1) + " " + ints.get(2) + "x" + ints.get(3)
                        : "off";
                fboBinding = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING);
                FloatBuffer floats = floatLease.buffer().asFloatBuffer();
                floats.limit(16);
                GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, floats);
                proj = "p0=" + floats.get(0) + " p5=" + floats.get(5);
            }

            ImageIO.write(FramebufferCapture.capture(GL11.GL_FRONT), "png",
                    Paths.get(captureDir, "frame-" + frameCounter + "-front.png").toFile());
            ImageIO.write(FramebufferCapture.capture(GL11.GL_BACK), "png",
                    Paths.get(captureDir, "frame-" + frameCounter + "-back.png").toFile());

            Map<Integer, Integer> errors = drainGlErrors();
            LOGGER.info("[SSOptimizer] debug frame captured at frame " + frameCounter
                    + " (fboBinding=" + fboBinding
                    + " viewport=" + viewport + " scissor=" + scissor + " " + proj
                    + " display=" + Display.getWidth() + "x" + Display.getHeight()
                    + " active=" + Display.isActive()
                    + " pendingErr=" + formatErrors(pendingErrors)
                    + " captureErr=" + formatErrors(errors) + ")");
        } catch (Exception e) {
            LOGGER.warn("[SSOptimizer] debug frame capture failed at frame " + frameCounter, e);
        }
    }

    private static Map<Integer, Integer> drainGlErrors() {
        Map<Integer, Integer> counts = new LinkedHashMap<>();
        int err;
        int guard = 0;
        while ((err = GL11.glGetError()) != GL11.GL_NO_ERROR && guard++ < 64) {
            counts.merge(err, 1, Integer::sum);
        }
        return counts;
    }

    private static String formatErrors(final Map<Integer, Integer> errors) {
        if (errors.isEmpty()) {
            return "none";
        }
        StringBuilder sb = new StringBuilder();
        errors.forEach((code, count) -> sb.append("0x").append(Integer.toHexString(code)).append('x').append(count).append(' '));
        return sb.toString().trim();
    }

}
