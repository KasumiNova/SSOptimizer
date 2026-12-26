package github.kasuminova.ssoptimizer.common.save;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.bridge.opengl.mirror.Display;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.ssoptimizer.common.runtime.RenderThreadMode;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;

import java.util.Objects;

public final class SaveOverlayFrames {
    private static final Logger LOGGER = Logger.getLogger(SaveOverlayFrames.class);
    private static final boolean RENDER_THREAD_ENABLED = RenderThreadMode.isEnabled();
    private static final SaveOverlayFrames INSTANCE = new SaveOverlayFrames();

    private Object contextToken;
    private long capturedPresentation;
    private int framebuffer;
    private int renderbuffer;
    private int capturedWidth;
    private int capturedHeight;
    private int capturedSamples;
    private int capturedFormat;
    private boolean warnedUnsupported;
    private int failedWidth;
    private int failedHeight;

    private SaveOverlayFrames() {
    }

    public static SaveOverlayFrames getInstance() {
        return INSTANCE;
    }

    public boolean isProducer() {
        return RENDER_THREAD_ENABLED && BridgeSupport.installedQueue() != null && GlDispatch.isMainRecordingThread();
    }

    public void restoreBackground(final Object dialog) {
        if (isProducer()) {
            Objects.requireNonNull(dialog, "dialog");
            GlDispatch.submit(this::restoreOnRenderThread);
        }
    }

    private void restoreOnRenderThread() {
        final Object token = Display.isCreated() ? BridgeSupport.mainGlContextToken() : null;
        if (contextToken != token) {
            contextToken = token;
            capturedPresentation = 0;
            framebuffer = renderbuffer = 0;
            capturedWidth = capturedHeight = 0;
            failedWidth = failedHeight = 0;
            warnedUnsupported = false;
        }
        if (token == null) {
            return;
        }
        final var host = BridgeSupport.flareHost();
        host.stateTracker().ensureLegacy();
        final Display.SaveOverlayCapture capture = Display.markSaveOverlayFrame();
        if (capture.sequence() == 0L && capturedPresentation == 0L) {
            return;
        }

        final GlBackend backend = host.backend();
        final GlCapabilitiesProfile caps = host.capabilities();
        if (!caps.framebufferBlit()) {
            warnUnsupported();
            return;
        }

        final float scale = Display.getPixelScaleFactor();
        final int width = Math.round(Display.getWidth() * scale);
        final int height = Math.round(Display.getHeight() * scale);
        if (width <= 0 || height <= 0) {
            return;
        }

        final int readBinding = backend.getInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        final int drawBinding = backend.getInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        final boolean scissor = backend.isEnabled(GL11.GL_SCISSOR_TEST);
        final boolean srgb = caps.framebufferSrgb() && backend.isEnabled(GL30.GL_FRAMEBUFFER_SRGB);
        backend.bindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
        backend.bindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);
        final int readBuffer = backend.getInteger(GL11.GL_READ_BUFFER);
        final int drawBuffer = backend.getInteger(GL11.GL_DRAW_BUFFER);
        try {
            if (!backend.getBoolean(GL11.GL_DOUBLEBUFFER)) {
                warnUnsupported();
                return;
            }
            if (scissor) {
                backend.disable(GL11.GL_SCISSOR_TEST);
            }
            if (srgb) {
                backend.disable(GL30.GL_FRAMEBUFFER_SRGB);
            }
            final int samples = backend.getInteger(GL13.GL_SAMPLES);
            if (capture.sequence() != 0L && capture.sequence() != capturedPresentation) {
                final boolean readBack = capture.readFromBackBuffer() || isWaylandSession();
                final int format = defaultColorFormat(backend);
                if (!prepareFramebuffer(backend, width, height, samples, format)) {
                    return;
                }
                // Wayland EGL 不可读 GL_FRONT（会返回全黑）；无论存读档前是否已执行 doubleRender()，
                // 在 Wayland 上统一从 GL_BACK 捕获背景帧，防止跳过恢复后半透明进度框反复叠画成纯黑。
                backend.readBuffer(readBack ? GL11.GL_BACK : GL11.GL_FRONT);
                backend.bindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer);
                blit(backend, width, height, width, height);
                capturedPresentation = capture.sequence();
                if (readBack) {
                    return;
                }
            }
            if (capturedPresentation == 0L) {
                return;
            }
            if (capturedSamples > 0 && samples > 0 && capturedSamples != samples) {
                warnUnsupported();
                return;
            }

            backend.bindFramebuffer(GL30.GL_READ_FRAMEBUFFER, framebuffer);
            backend.bindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);
            backend.drawBuffer(GL11.GL_BACK);
            if (capturedSamples > 0 || samples > 0) {
                // 多重采样 blit 要求源与目标矩形同尺寸。
                final int copyWidth = Math.min(capturedWidth, width);
                final int copyHeight = Math.min(capturedHeight, height);
                blit(backend, copyWidth, copyHeight, copyWidth, copyHeight);
            } else {
                blit(backend, capturedWidth, capturedHeight, width, height);
            }
        } finally {
            backend.bindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
            backend.readBuffer(readBuffer);
            backend.bindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);
            backend.drawBuffer(drawBuffer);
            backend.bindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readBinding);
            backend.bindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawBinding);
            if (scissor) {
                backend.enable(GL11.GL_SCISSOR_TEST);
            }
            if (srgb) {
                backend.enable(GL30.GL_FRAMEBUFFER_SRGB);
            }
        }
    }

    private boolean prepareFramebuffer(final GlBackend backend, final int width, final int height,
                                       final int samples, final int format) {
        if (framebuffer != 0 && capturedWidth == width && capturedHeight == height
                && capturedSamples == samples && capturedFormat == format) {
            return true;
        }
        if (failedWidth == width && failedHeight == height) {
            return false;
        }

        final int maxSize = backend.getInteger(GL30.GL_MAX_RENDERBUFFER_SIZE);
        if (width > maxSize || height > maxSize) {
            recordAllocationFailure(width, height, "超过渲染缓冲尺寸上限 " + maxSize);
            return false;
        }

        final int previousRenderbuffer = backend.getInteger(GL30.GL_RENDERBUFFER_BINDING);
        if (framebuffer == 0) {
            framebuffer = backend.createFramebuffer();
            renderbuffer = backend.createRenderbuffer();
        }
        capturedPresentation = 0;
        capturedWidth = capturedHeight = 0;
        try {
            backend.bindRenderbuffer(GL30.GL_RENDERBUFFER, renderbuffer);
            backend.renderbufferStorageMultisample(GL30.GL_RENDERBUFFER, samples, format, width, height);
            if (backend.getRenderbufferParameteri(GL30.GL_RENDERBUFFER, GL30.GL_RENDERBUFFER_WIDTH) != width
                    || backend.getRenderbufferParameteri(GL30.GL_RENDERBUFFER, GL30.GL_RENDERBUFFER_HEIGHT) != height
                    || backend.getRenderbufferParameteri(GL30.GL_RENDERBUFFER, GL30.GL_RENDERBUFFER_SAMPLES) != samples) {
                recordAllocationFailure(width, height, "渲染缓冲尺寸或采样数与窗口不匹配");
                return false;
            }
            backend.bindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer);
            backend.framebufferRenderbuffer(GL30.GL_DRAW_FRAMEBUFFER,
                    GL30.GL_COLOR_ATTACHMENT0, GL30.GL_RENDERBUFFER, renderbuffer);
            final int status = backend.checkFramebufferStatus(GL30.GL_DRAW_FRAMEBUFFER);
            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                recordAllocationFailure(width, height, "帧缓冲状态 0x" + Integer.toHexString(status));
                return false;
            }
            capturedWidth = width;
            capturedHeight = height;
            capturedSamples = samples;
            capturedFormat = format;
            failedWidth = failedHeight = 0;
            return true;
        } finally {
            backend.bindRenderbuffer(GL30.GL_RENDERBUFFER, previousRenderbuffer);
        }
    }

    private void warnUnsupported() {
        if (!warnedUnsupported) {
            LOGGER.warn("[SSOptimizer] 存档遮罩要求支持帧缓冲 blit 的双缓冲窗口");
            warnedUnsupported = true;
        }
    }

    private void recordAllocationFailure(final int width, final int height, final String reason) {
        failedWidth = width;
        failedHeight = height;
        LOGGER.warn("[SSOptimizer] 存档背景帧缓冲创建失败 (" + width + "x" + height + ")：" + reason);
    }

    private static boolean isWaylandSession() {
        final String driver = System.getenv("SDL_VIDEO_DRIVER");
        if (driver != null && !driver.isBlank()) {
            return "wayland".equalsIgnoreCase(driver.trim());
        }
        final String legacyDriver = System.getenv("SDL_VIDEODRIVER");
        if (legacyDriver != null && !legacyDriver.isBlank()) {
            return "wayland".equalsIgnoreCase(legacyDriver.trim());
        }
        final String waylandDisplay = System.getenv("WAYLAND_DISPLAY");
        return waylandDisplay != null && !waylandDisplay.isBlank();
    }

    private static int defaultColorFormat(final GlBackend backend) {
        return backend.getInteger(GL11.GL_ALPHA_BITS) == 0 ? GL11.GL_RGB8 : GL11.GL_RGBA8;
    }

    private static void blit(final GlBackend backend, final int srcWidth, final int srcHeight,
                             final int dstWidth, final int dstHeight) {
        backend.blitFramebuffer(0, 0, srcWidth, srcHeight, 0, 0, dstWidth, dstHeight,
                GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
    }
}
