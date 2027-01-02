package ssoptimizer.standalone.host;

import com.cleanroommc.lwjgly.spi.WindowBridge;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLVideo;

import java.util.concurrent.atomic.AtomicBoolean;

final class SdlSharedContext implements WindowBridge.SharedContext {

    private static final Logger LOG = LogManager.getLogger(SdlSharedContext.class);

    private final long hiddenWindow;
    private final long glContext;

    private final AtomicBoolean closed = new AtomicBoolean();

    private volatile @Nullable GLCapabilities capabilities;

    SdlSharedContext(long hiddenWindow, long glContext) {
        this.hiddenWindow = hiddenWindow;
        this.glContext = glContext;
    }

    @Override
    public boolean isCurrent() {
        return !closed.get() && SDLVideo.SDL_GL_GetCurrentContext() == glContext;
    }

    @Override
    public void makeCurrent() {
        if (closed.get()) {
            throw new IllegalStateException("SDL shared OpenGL context is already closed");
        }
        if (!SDLVideo.SDL_GL_MakeCurrent(hiddenWindow, glContext)) {
            String error = SDLError.SDL_GetError();
            LOG.error("切换至 SDL 共享 OpenGL 上下文失败: {}", error);
            throw new IllegalStateException("SDL_GL_MakeCurrent failed for shared context: " + error);
        }
        GLCapabilities cached = capabilities;
        if (cached == null) {
            cached = GL.createCapabilities();
            capabilities = cached;
        } else {
            GL.setCapabilities(cached);
        }
    }

    @Override
    public void release() {
        if (!closed.get() && SDLVideo.SDL_GL_GetCurrentContext() == glContext) {
            if (!SDLVideo.SDL_GL_MakeCurrent(hiddenWindow, 0L)) {
                LOG.warn("释放 SDL 共享 OpenGL 上下文失败: {}", SDLError.SDL_GetError());
            }
        }
        GL.setCapabilities(null);
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (SDLVideo.SDL_GL_GetCurrentContext() == glContext) {
            if (!SDLVideo.SDL_GL_MakeCurrent(hiddenWindow, 0L)) {
                LOG.warn("关闭前释放 SDL 共享 OpenGL 上下文失败: {}", SDLError.SDL_GetError());
            }
            GL.setCapabilities(null);
        }
        if (!SDLVideo.SDL_GL_DestroyContext(glContext)) {
            LOG.warn("销毁 SDL 共享 OpenGL 上下文失败: {}", SDLError.SDL_GetError());
        }
        SDLVideo.SDL_DestroyWindow(hiddenWindow);
    }

}
