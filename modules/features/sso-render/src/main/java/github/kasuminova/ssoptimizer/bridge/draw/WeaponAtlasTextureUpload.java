package github.kasuminova.ssoptimizer.bridge.draw;

import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.state.GlDispatch;
import github.kasuminova.ssoptimizer.bridge.state.RecordingContext;
import github.kasuminova.ssoptimizer.bridge.state.SimulatedGlState;
import github.kasuminova.ssoptimizer.bridge.state.TextureDeleteNotifier;
import github.kasuminova.ssoptimizer.bridge.batch.VertexBatchCommand;
import github.kasuminova.ssoptimizer.common.render.atlas.ShipWeaponAtlas;
import github.kasuminova.ssoptimizer.common.render.queue.DiscardableGlCommand;
import github.kasuminova.ssoptimizer.common.runtime.AtlasTextureCompressionService.CompressedMipLevel;
import github.kasuminova.ssoptimizer.common.runtime.AtlasTextureCompressionService.CompressedPageData;
import github.kasuminova.ssoptimizer.common.runtime.RenderThreadMode;
import org.apache.log4j.Logger;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.ARBBufferObject;
import org.lwjgl.opengl.ARBFramebufferObject;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.EXTFramebufferObject;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

public final class WeaponAtlasTextureUpload {
    private static final Logger LOGGER = Logger.getLogger(WeaponAtlasTextureUpload.class);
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

    public int uploadCompressed(int size, CompressedPageData compressed) {
        int texture = execute(() -> uploadCompressedPage(size, compressed));
        if (separated) {
            SimulatedGlState state = BridgeSupport.simulatedState();
            state.onDirectTextureUploaded(texture, compressed.glInternalFormat(), size, size);
        }
        return texture;
    }

    /**
     * 在主循环安全点调用，将已存在的图集纹理原地替换为 BC7 压缩形态。
     * 渲染线程分离模式下经 {@link GlDispatch#submit} 异步入队，不触发额外 {@code swapFrames}。
     */
    public void upgradeToCompressedInMainLoop(int textureId,
                                              int size,
                                              String pageLabel,
                                              CompressedPageData compressed) {
        upgradeToCompressedInMainLoop(textureId, size, pageLabel, compressed, null);
    }

    public void upgradeToCompressedInMainLoop(int textureId,
                                              int size,
                                              String pageLabel,
                                              CompressedPageData compressed,
                                              Runnable onComplete) {
        if (textureId <= 0 || compressed == null) {
            runQuietly(onComplete);
            return;
        }
        if (!separated) {
            try {
                upgradeCompressedPageInPlace(textureId, size, pageLabel, compressed);
            } finally {
                runQuietly(onComplete);
            }
            return;
        }
        boolean renderThread = BridgeSupport.queue().isRenderThread();
        RecordingContext context = BridgeSupport.recordingContext();
        if (renderThread || context.auxNative) {
            try {
                if (context.auxNative && !renderThread) {
                    BridgeSupport.callWithSharedContextLock(() -> {
                        upgradeCompressedPageInPlace(textureId, size, pageLabel, compressed);
                        return null;
                    });
                } else {
                    upgradeCompressedPageInPlace(textureId, size, pageLabel, compressed);
                }
            } finally {
                runQuietly(onComplete);
                context.stateDedup.invalidate();
                if (renderThread) {
                    VertexBatchCommand.onExternalGlStateChange();
                }
            }
            BridgeSupport.simulatedState().onDirectTextureUploaded(
                    textureId, compressed.glInternalFormat(), size, size);
            return;
        }

        GlDispatch.submit(new DiscardableGlCommand() {
            @Override
            public void execute() {
                try {
                    upgradeCompressedPageInPlace(textureId, size, pageLabel, compressed);
                } finally {
                    runQuietly(onComplete);
                    VertexBatchCommand.onExternalGlStateChange();
                }
            }

            @Override
            public void discard() {
                runQuietly(onComplete);
                LOGGER.debug("[SSOptimizer] 图集压缩升级命令在退出前被丢弃: textureId=" + textureId);
            }
        });
        BridgeSupport.simulatedState().onDirectTextureUploaded(
                textureId, compressed.glInternalFormat(), size, size);
    }

    private static void runQuietly(Runnable callback) {
        if (callback == null) {
            return;
        }
        try {
            callback.run();
        } catch (RuntimeException | Error failure) {
            LOGGER.warn("[SSOptimizer] 图集压缩升级完成回调执行失败", failure);
        }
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
                    ShipWeaponAtlas.clearPendingUpgrade(texture);
                    TextureDeleteNotifier.notifyBeforeDelete(texture);
                    GL11.glDeleteTextures(texture);
                    BridgeSupport.onExecutedDeleteTexture(texture);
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
        if (GlDispatch.isRenderThread()) {
            BridgeSupport.flareDevice().stateTracker().ensureLegacy();
        }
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
            BridgeSupport.onExecutedCreateTexture(GL11.GL_TEXTURE_2D, texture);
            return texture;
        } catch (RuntimeException | Error failure) {
            GL11.glDeleteTextures(texture);
            BridgeSupport.onExecutedDeleteTexture(texture);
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

    private static int uploadCompressedPage(int size, CompressedPageData compressed) {
        if (GlDispatch.isRenderThread()) {
            BridgeSupport.flareDevice().stateTracker().ensureLegacy();
        }
        int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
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
            uploadCompressedLevelsToBound(texture, size, compressed, caps);
            BridgeSupport.onExecutedCreateTexture(GL11.GL_TEXTURE_2D, texture);
            return texture;
        } catch (RuntimeException | Error failure) {
            GL11.glDeleteTextures(texture);
            BridgeSupport.onExecutedDeleteTexture(texture);
            throw failure;
        } finally {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
            if (unpackBuffer != 0) {
                bindUnpackBuffer(caps, unpackBuffer);
            }
        }
    }

    private static void upgradeCompressedPageInPlace(int textureId,
                                                     int size,
                                                     String pageLabel,
                                                     CompressedPageData compressed) {
        if (GlDispatch.isRenderThread()) {
            BridgeSupport.flareDevice().stateTracker().ensureLegacy();
        }
        if (!GL11.glIsTexture(textureId)) {
            LOGGER.debug("[SSOptimizer] 图集页纹理已失效，跳过原地 BC 升级: textureId=" + textureId);
            return;
        }
        int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        ContextCapabilities caps = GLContext.getCapabilities();
        int unpackBuffer = caps.OpenGL21 || caps.GL_ARB_pixel_buffer_object || caps.GL_EXT_pixel_buffer_object
                ? GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING) : 0;
        drainStaleGlErrors();
        try {
            if (unpackBuffer != 0) {
                bindUnpackBuffer(caps, 0);
            }
            uploadCompressedLevelsToBound(textureId, size, compressed, caps);
            LOGGER.info("[SSOptimizer] 图集页已原地升级为 BC7 压缩纹理: " + pageLabel
                    + " (textureId=" + textureId + ", " + size + "²)");
        } catch (WeaponAtlasUploadException failure) {
            LOGGER.warn("[SSOptimizer] 图集页原地升级为 BC 压缩纹理失败: " + pageLabel
                    + " (textureId=" + textureId + ")", failure);
        } finally {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
            if (unpackBuffer != 0) {
                bindUnpackBuffer(caps, unpackBuffer);
            }
        }
    }

    private static void uploadCompressedLevelsToBound(int textureId,
                                                      int size,
                                                      CompressedPageData compressed,
                                                      ContextCapabilities caps) {
        final List<CompressedMipLevel> levels = compressed.levels();
        if (levels.isEmpty()) {
            throw new WeaponAtlasUploadException("emptyCompressedLevels", size, GL11.GL_INVALID_VALUE);
        }
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);

        final byte[] raw = compressed.rawContainer();
        final int dataOffset = compressed.dataRegionOffset();
        final int dataLength = raw.length - dataOffset;
        final ByteBuffer blocks = BufferUtils.createByteBuffer(dataLength);
        blocks.put(raw, dataOffset, dataLength);
        blocks.flip();

        final int internalFormat = compressed.glInternalFormat();
        // 先验证 level 0 压缩上传成功，再改动纹理过滤与 mip 参数，避免 level 0 失败时污染原有未压缩纹理。
        final CompressedMipLevel baseLevel = levels.get(0);
        final ByteBuffer baseWindow = blocks.duplicate();
        final int baseRelativeOffset = baseLevel.dataOffset() - dataOffset;
        baseWindow.position(baseRelativeOffset);
        baseWindow.limit(baseRelativeOffset + baseLevel.dataLength());
        GL13.glCompressedTexImage2D(GL11.GL_TEXTURE_2D, 0, internalFormat,
                baseLevel.width(), baseLevel.height(), 0, baseWindow);
        final int baseError = GL11.glGetError();
        if (baseError != GL11.GL_NO_ERROR) {
            throw new WeaponAtlasUploadException("glCompressedTexImage2D(level=0)", size, baseError);
        }

        int maxUploadedLevel = 0;
        for (int level = 1; level < levels.size(); level++) {
            final CompressedMipLevel entry = levels.get(level);
            final ByteBuffer window = blocks.duplicate();
            final int relativeOffset = entry.dataOffset() - dataOffset;
            window.position(relativeOffset);
            window.limit(relativeOffset + entry.dataLength());
            GL13.glCompressedTexImage2D(GL11.GL_TEXTURE_2D, level, internalFormat,
                    entry.width(), entry.height(), 0, window);
            final int mipError = GL11.glGetError();
            if (mipError != GL11.GL_NO_ERROR) {
                applyCompressedTextureParameters(caps, maxUploadedLevel);
                throw new WeaponAtlasUploadException("glCompressedTexImage2D(level=" + level + ")", size, mipError);
            }
            maxUploadedLevel = level;
        }
        applyCompressedTextureParameters(caps, maxUploadedLevel);
    }

    private static void applyCompressedTextureParameters(ContextCapabilities caps, int maxUploadedLevel) {
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER,
                maxUploadedLevel > 0 ? GL11.GL_LINEAR_MIPMAP_LINEAR : GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        if (caps.OpenGL14) {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL14.GL_GENERATE_MIPMAP, GL11.GL_FALSE);
        }
        if (caps.OpenGL12) {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, maxUploadedLevel);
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
