package github.kasuminova.ssoptimizer.bridge.draw;

import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.state.GlDispatch;
import github.kasuminova.ssoptimizer.bridge.state.RecordingContext;
import github.kasuminova.ssoptimizer.bridge.state.SimulatedGlState;
import github.kasuminova.ssoptimizer.bridge.batch.VertexBatchCommand;
import github.kasuminova.ssoptimizer.common.render.queue.DiscardableGlCommand;
import github.kasuminova.ssoptimizer.common.runtime.RenderThreadMode;
import org.lwjgl.opengl.ARBBufferObject;
import org.lwjgl.opengl.ARBFramebufferObject;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.EXTFramebufferObject;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;

import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

public final class WeaponAtlasTextureUpload {
    private static final int MAX_STALE_ERROR_DRAIN = 16;

    public static final class WeaponAtlasUploadException extends RuntimeException {
        private final int glError;

        public WeaponAtlasUploadException(final String stage, final int size, final int glError) {
            super("[SSOptimizer] 图集纹理上传失败: stage=" + stage + ", size=" + size + "x" + size
                    + ", glError=0x" + Integer.toHexString(glError));
            this.glError = glError;
        }

        public int glError() {
            return glError;
        }
    }

    private final boolean separated = RenderThreadMode.isEnabled();

    public int upload(int size, ByteBuffer pixels) {
        int texture = execute(() -> uploadPage(size, pixels));
        if (separated) {
            SimulatedGlState state = BridgeSupport.simulatedState();
            state.onDirectTextureUploaded(texture, GL11.GL_RGBA, size, size);
        }
        return texture;
    }

    public void delete(int[] textureIds) {
        boolean hasAny = false;
        for (int texture : textureIds) {
            if (texture != 0) {
                hasAny = true;
                break;
            }
        }
        if (!hasAny) {
            return;
        }
        execute(() -> {
            for (int texture : textureIds) {
                if (texture != 0) {
                    GL11.glDeleteTextures(texture);
                }
            }
            return null;
        });
        if (separated) {
            SimulatedGlState state = BridgeSupport.simulatedState();
            for (int texture : textureIds) {
                if (texture != 0) {
                    state.onDeleteTexture(texture);
                }
            }
        }
    }

    private <T> T execute(Supplier<T> operation) {
        if (!separated) {
            return operation.get();
        }
        boolean renderThread = BridgeSupport.queue().isRenderThread();
        RecordingContext context = BridgeSupport.recordingContext();
        if (renderThread || context.auxNative) {
            try {
                if (context.auxNative && !renderThread) {
                    return BridgeSupport.callWithSharedContextLock(operation::get);
                }
                return operation.get();
            } finally {
                context.stateDedup.invalidate();
                if (renderThread) {
                    VertexBatchCommand.onExternalGlStateChange();
                }
            }
        }
        PageCommand<T> command = new PageCommand<>(() -> {
            try {
                return operation.get();
            } finally {
                VertexBatchCommand.onExternalGlStateChange();
            }
        });
        GlDispatch.submit(command);
        BridgeSupport.swapFrames();
        try {
            return command.result.join();
        } catch (CompletionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw (Error) failure.getCause();
        }
    }

    private static int uploadPage(int size, ByteBuffer pixels) {
        int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int previousAlignment = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
        int previousRowLength = GL11.glGetInteger(GL11.GL_UNPACK_ROW_LENGTH);
        int previousSkipRows = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_ROWS);
        int previousSkipPixels = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_PIXELS);
        ContextCapabilities caps = GLContext.getCapabilities();
        int unpackBuffer = caps.OpenGL21 || caps.GL_ARB_pixel_buffer_object || caps.GL_EXT_pixel_buffer_object
                ? GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING) : 0;
        drainStaleGlErrors();
        int texture = GL11.glGenTextures();
        if (texture == 0) {
            throw new WeaponAtlasUploadException("glGenTextures", size, GL11.glGetError());
        }
        try {
            if (unpackBuffer != 0) {
                bindUnpackBuffer(caps, 0);
            }
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            boolean useExplicitMipmap = caps.OpenGL30
                    || caps.GL_ARB_framebuffer_object
                    || caps.GL_EXT_framebuffer_object;
            if (!useExplicitMipmap) {
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL14.GL_GENERATE_MIPMAP, GL11.GL_TRUE);
            }
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA,
                    size, size, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            int uploadError = GL11.glGetError();
            if (uploadError != GL11.GL_NO_ERROR) {
                throw new WeaponAtlasUploadException("glTexImage2D", size, uploadError);
            }
            if (useExplicitMipmap) {
                generateMipmap(caps);
                int mipmapError = GL11.glGetError();
                if (mipmapError != GL11.GL_NO_ERROR) {
                    throw new WeaponAtlasUploadException("glGenerateMipmap", size, mipmapError);
                }
            }
            return texture;
        } catch (RuntimeException | Error failure) {
            GL11.glDeleteTextures(texture);
            throw failure;
        } finally {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, previousAlignment);
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, previousRowLength);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, previousSkipRows);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, previousSkipPixels);
            if (unpackBuffer != 0) {
                bindUnpackBuffer(caps, unpackBuffer);
            }
        }
    }

    private static void drainStaleGlErrors() {
        for (int i = 0; i < MAX_STALE_ERROR_DRAIN; i++) {
            if (GL11.glGetError() == GL11.GL_NO_ERROR) {
                return;
            }
        }
    }

    private static void generateMipmap(ContextCapabilities caps) {
        if (caps.OpenGL30) {
            GL30.glGenerateMipmap(GL11.GL_TEXTURE_2D);
        } else if (caps.GL_ARB_framebuffer_object) {
            ARBFramebufferObject.glGenerateMipmap(GL11.GL_TEXTURE_2D);
        } else {
            EXTFramebufferObject.glGenerateMipmapEXT(GL11.GL_TEXTURE_2D);
        }
    }

    private static void bindUnpackBuffer(ContextCapabilities caps, int buffer) {
        if (caps.OpenGL15) {
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, buffer);
        } else {
            ARBBufferObject.glBindBufferARB(GL21.GL_PIXEL_UNPACK_BUFFER, buffer);
        }
    }

    private record PageCommand<T>(Supplier<T> operation, CompletableFuture<T> result) implements DiscardableGlCommand {
        PageCommand(Supplier<T> operation) {
            this(operation, new CompletableFuture<>());
        }

        @Override
        public void execute() {
            try {
                result.complete(operation.get());
            } catch (WeaponAtlasUploadException failure) {
                // 上传失败交由调用线程清理已上传页并决定停用图集，不得中断渲染队列线程。
                result.completeExceptionally(failure);
            } catch (RuntimeException | Error failure) {
                result.completeExceptionally(failure);
                throw failure;
            }
        }

        @Override
        public void discard() {
            result.completeExceptionally(new IllegalStateException("[SSOptimizer] 图集纹理命令在执行前被丢弃"));
        }
    }
}
