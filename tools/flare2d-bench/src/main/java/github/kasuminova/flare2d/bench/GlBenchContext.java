package github.kasuminova.flare2d.bench;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferLease;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDLVideo;

import java.nio.ByteBuffer;

/**
 * 离线 OpenGL 基准上下文：使用 SDL3 创建兼容上下文与固定分辨率离屏 FBO 画布。
 */
public final class GlBenchContext implements AutoCloseable {

    private final int     width;
    private final int     height;
    private final boolean visible;
    private final boolean swapPerFrame;
    private final int     ringBufferMb;
    private final String  videoDriver;

    private final long windowHandle;
    private final long glContextHandle;

    private final GLCapabilities glCapabilities;

    private final int fboId;
    private final int colorTexId;
    private final int depthStencilRboId;

    private boolean closed;

    private GlBenchContext(final int width,
                           final int height,
                           final boolean visible,
                           final boolean swapPerFrame,
                           final int ringBufferMb,
                           final long windowHandle,
                           final long glContextHandle,
                           final GLCapabilities glCapabilities,
                           final int fboId,
                           final int colorTexId,
                           final int depthStencilRboId,
                           final String videoDriver) {
        this.width = width;
        this.height = height;
        this.visible = visible;
        this.swapPerFrame = swapPerFrame;
        this.ringBufferMb = ringBufferMb;
        this.windowHandle = windowHandle;
        this.glContextHandle = glContextHandle;
        this.glCapabilities = glCapabilities;
        this.fboId = fboId;
        this.colorTexId = colorTexId;
        this.depthStencilRboId = depthStencilRboId;
        this.videoDriver = videoDriver;
    }

    public static GlBenchContext create(final BenchConfig config) {
        if (!SDLInit.SDL_Init(SDLInit.SDL_INIT_VIDEO | SDLInit.SDL_INIT_EVENTS)) {
            throw new IllegalStateException("SDL_Init 失败: " + SDLError.SDL_GetError());
        }
        final String driver = SDLVideo.SDL_GetCurrentVideoDriver();

        SDLVideo.SDL_GL_ResetAttributes();
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_PROFILE_MASK, SDLVideo.SDL_GL_CONTEXT_PROFILE_COMPATIBILITY);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_DOUBLEBUFFER, 1);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_RED_SIZE, 8);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_GREEN_SIZE, 8);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_BLUE_SIZE, 8);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_ALPHA_SIZE, 8);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_DEPTH_SIZE, 24);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_STENCIL_SIZE, 8);

        long flags = SDLVideo.SDL_WINDOW_OPENGL;
        if (!config.visible()) {
            flags |= SDLVideo.SDL_WINDOW_HIDDEN;
        }
        final long win = SDLVideo.SDL_CreateWindow("Flare2D Offline Bench", config.width(), config.height(), flags);
        if (win == 0L) {
            final String err = SDLError.SDL_GetError();
            SDLInit.SDL_Quit();
            throw new IllegalStateException("SDL_CreateWindow 失败: " + err);
        }

        final long ctx = SDLVideo.SDL_GL_CreateContext(win);
        if (ctx == 0L) {
            final String err = SDLError.SDL_GetError();
            SDLVideo.SDL_DestroyWindow(win);
            SDLInit.SDL_Quit();
            throw new IllegalStateException("SDL_GL_CreateContext 失败: " + err);
        }

        if (!SDLVideo.SDL_GL_MakeCurrent(win, ctx)) {
            final String err = SDLError.SDL_GetError();
            SDLVideo.SDL_GL_DestroyContext(ctx);
            SDLVideo.SDL_DestroyWindow(win);
            SDLInit.SDL_Quit();
            throw new IllegalStateException("SDL_GL_MakeCurrent 失败: " + err);
        }
        SDLVideo.SDL_GL_SetSwapInterval(0);

        final GLCapabilities caps;
        final int[] fboResources;
        try {
            caps = GL.createCapabilities();
            fboResources = createOffscreenFbo(config.width(), config.height());
            setupOrtho2D(config.width(), config.height());
        } catch (RuntimeException | Error failure) {
            SDLVideo.SDL_GL_DestroyContext(ctx);
            SDLVideo.SDL_DestroyWindow(win);
            SDLInit.SDL_Quit();
            throw failure;
        }
        return new GlBenchContext(
                config.width(),
                config.height(),
                config.visible(),
                config.swapPerFrame(),
                config.ringBufferMb(),
                win,
                ctx,
                caps,
                fboResources[0],
                fboResources[1],
                fboResources[2],
                driver == null ? "unknown" : driver
        );
    }

    private static int[] createOffscreenFbo(final int width, final int height) {
        final int fbo = GL30.glGenFramebuffers();
        final int tex = GL11.glGenTextures();
        final int rbo = GL30.glGenRenderbuffers();

        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0L);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);

        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, rbo);
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL30.GL_DEPTH24_STENCIL8, width, height);
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, 0);

        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, tex, 0);
        GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_STENCIL_ATTACHMENT, GL30.GL_RENDERBUFFER, rbo);

        final int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
            GL30.glDeleteRenderbuffers(rbo);
            GL11.glDeleteTextures(tex);
            GL30.glDeleteFramebuffers(fbo);
            throw new IllegalStateException("离屏测试 FBO 不完整: status=0x" + Integer.toHexString(status));
        }
        return new int[] {fbo, tex, rbo};
    }

    public static void setupOrtho2D(final int width, final int height) {
        GL11.glViewport(0, 0, width, height);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glLoadIdentity();
        GL11.glOrtho(0.0, width, 0.0, height, -1.0, 1.0);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glLoadIdentity();
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glClearColor(0f, 0f, 0f, 1f);
    }

    public void bindCanvasAndClear() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId);
        setupOrtho2D(width, height);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
    }

    public void finishFrame() {
        if (visible) {
            SDLEvents.SDL_PumpEvents();
        }
        if (swapPerFrame || visible) {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fboId);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);
            GL30.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId);
            SDLVideo.SDL_GL_SwapWindow(windowHandle);
        }
    }

    public void drainGpu() {
        GL11.glFinish();
    }

    public int readRgbaPixel(final int x, final int y) {
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fboId);
        try (DirectBufferLease lease = DirectBufferPool.global().borrow(4)) {
            final ByteBuffer buf = lease.buffer();
            buf.clear();
            GL11.glReadPixels(x, y, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
            final int r = buf.get(0) & 0xFF;
            final int g = buf.get(1) & 0xFF;
            final int b = buf.get(2) & 0xFF;
            final int a = buf.get(3) & 0xFF;
            return (r << 24) | (g << 16) | (b << 8) | a;
        }
    }

    public FlareGlHost createHost(final boolean disablePersistent, final boolean legacyFallback) {
        final FlareGlHost host = ringBufferMb > 0
                ? FlareGlHost.create(GlBackend.lwjgl3(), Math.multiplyExact(ringBufferMb, 1024 * 1024), 4)
                : FlareGlHost.createLwjgl3();
        host.setPersistentBufferMappingDisabled(disablePersistent);
        host.setLegacyFallbackEnabled(legacyFallback);
        return host;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public GLCapabilities glCapabilities() {
        return glCapabilities;
    }

    public String videoDriver() {
        return videoDriver;
    }

    public String describeEnvironment(final GlCapabilitiesProfile profile) {
        return String.format(
                "OS=%s %s | Java=%s | SDL=%s | GL=%s | Vendor=%s | Renderer=%s | Canvas=%dx%d | BufferStorage=%s | MaxTexUnits=%d",
                System.getProperty("os.name"),
                System.getProperty("os.arch"),
                Runtime.version(),
                videoDriver,
                profile.version(),
                profile.vendor(),
                profile.renderer(),
                width,
                height,
                profile.bufferStorage(),
                profile.maxTextureImageUnits()
        );
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        GL30.glDeleteRenderbuffers(depthStencilRboId);
        GL11.glDeleteTextures(colorTexId);
        GL30.glDeleteFramebuffers(fboId);
        SDLVideo.SDL_GL_DestroyContext(glContextHandle);
        SDLVideo.SDL_DestroyWindow(windowHandle);
        SDLInit.SDL_Quit();
    }

}
