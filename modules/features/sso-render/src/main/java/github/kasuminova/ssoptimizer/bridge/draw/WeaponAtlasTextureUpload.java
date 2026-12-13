package github.kasuminova.ssoptimizer.bridge.draw;

import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.state.GlDispatch;
import github.kasuminova.ssoptimizer.bridge.state.RecordingContext;
import github.kasuminova.ssoptimizer.bridge.state.SimulatedGlState;
import github.kasuminova.ssoptimizer.bridge.batch.VertexBatchCommand;
import github.kasuminova.ssoptimizer.common.render.queue.DiscardableGlCommand;
import github.kasuminova.ssoptimizer.common.runtime.RenderThreadMode;
import org.lwjgl.opengl.ARBBufferObject;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GLContext;

import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

public final class WeaponAtlasTextureUpload {
    private final boolean separated = RenderThreadMode.isEnabled();

    public int upload(int size, ByteBuffer pixels) {
        int texture = execute(() -> uploadPage(size, pixels));
        if (separated) {
            SimulatedGlState state = BridgeSupport.simulatedState();
            state.onBindTexture(GL11.GL_TEXTURE_2D, texture);
            state.onTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, size, size);
        }
        return texture;
    }

    public void delete(int[] textureIds) {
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
        int texture = GL11.glGenTextures();
        try {
            if (unpackBuffer != 0) {
                bindUnpackBuffer(caps, 0);
            }
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL14.GL_GENERATE_MIPMAP, GL11.GL_TRUE);
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA,
                    size, size, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
            return texture;
        } catch (RuntimeException | Error failure) {
            GL11.glDeleteTextures(texture);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, previousAlignment);
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, previousRowLength);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, previousSkipRows);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, previousSkipPixels);
            throw failure;
        } finally {
            if (unpackBuffer != 0) {
                bindUnpackBuffer(caps, unpackBuffer);
            }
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
