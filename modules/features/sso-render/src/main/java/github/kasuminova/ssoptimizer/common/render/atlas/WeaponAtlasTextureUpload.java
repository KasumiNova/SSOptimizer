package github.kasuminova.ssoptimizer.common.render.atlas;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.bridge.opengl.batch.VertexBatchCommand;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.flare2d.bridge.opengl.state.RecordingContext;
import github.kasuminova.flare2d.bridge.opengl.state.SimulatedGlState;
import github.kasuminova.flare2d.bridge.opengl.state.TextureDeleteNotifier;
import github.kasuminova.ssoptimizer.common.render.atlas.ShipWeaponAtlas;
import github.kasuminova.flare2d.bridge.opengl.queue.DiscardableGlCommand;
import github.kasuminova.ssoptimizer.common.runtime.AtlasTextureCompressionService.CompressedMipLevel;
import github.kasuminova.ssoptimizer.common.runtime.AtlasTextureCompressionService.CompressedPageData;
import github.kasuminova.ssoptimizer.common.runtime.RenderThreadMode;
import org.apache.log4j.Logger;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL21;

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
            final GlBackend backend = GlBackend.lwjgl3();
            for (int texture : textureIds) {
                if (texture != 0) {
                    ShipWeaponAtlas.clearPendingUpgrade(texture);
                    TextureDeleteNotifier.notifyBeforeDelete(texture);
                    backend.deleteTexture(texture);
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
            BridgeSupport.flareHost().stateTracker().ensureLegacy();
        }
        final GlBackend backend = GlBackend.lwjgl3();
        final GlCapabilitiesProfile caps = backend.probeCapabilities();
        int previousTexture = backend.getInteger(GL11.GL_TEXTURE_BINDING_2D);
        int previousAlignment = backend.getInteger(GL11.GL_UNPACK_ALIGNMENT);
        int previousRowLength = backend.getInteger(GL11.GL_UNPACK_ROW_LENGTH);
        int previousSkipRows = backend.getInteger(GL11.GL_UNPACK_SKIP_ROWS);
        int previousSkipPixels = backend.getInteger(GL11.GL_UNPACK_SKIP_PIXELS);
        int unpackBuffer = caps.pixelBufferObject()
                ? backend.getInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING) : 0;
        drainStaleGlErrors(backend);
        int texture = backend.createTexture();
        if (texture == 0) {
            throw new WeaponAtlasUploadException("glGenTextures", size, backend.getError());
        }
        try {
            if (unpackBuffer != 0) {
                backend.bindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            }
            backend.bindTexture2d(texture);
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR);
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            boolean useExplicitMipmap = caps.framebufferObject();
            if (!useExplicitMipmap) {
                backend.texParameteri(GL11.GL_TEXTURE_2D, GL14.GL_GENERATE_MIPMAP, GL11.GL_TRUE);
            }
            backend.pixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
            backend.pixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
            backend.pixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
            backend.pixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
            backend.texImage2d(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA,
                    size, size, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            int uploadError = backend.getError();
            if (uploadError != GL11.GL_NO_ERROR) {
                throw new WeaponAtlasUploadException("glTexImage2D", size, uploadError);
            }
            if (useExplicitMipmap) {
                backend.generateMipmap(GL11.GL_TEXTURE_2D);
                int mipmapError = backend.getError();
                if (mipmapError != GL11.GL_NO_ERROR) {
                    throw new WeaponAtlasUploadException("glGenerateMipmap", size, mipmapError);
                }
            }
            BridgeSupport.onExecutedCreateTexture(GL11.GL_TEXTURE_2D, texture);
            return texture;
        } catch (RuntimeException | Error failure) {
            backend.deleteTexture(texture);
            BridgeSupport.onExecutedDeleteTexture(texture);
            throw failure;
        } finally {
            backend.bindTexture2d(previousTexture);
            backend.pixelStorei(GL11.GL_UNPACK_ALIGNMENT, previousAlignment);
            backend.pixelStorei(GL11.GL_UNPACK_ROW_LENGTH, previousRowLength);
            backend.pixelStorei(GL11.GL_UNPACK_SKIP_ROWS, previousSkipRows);
            backend.pixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, previousSkipPixels);
            if (unpackBuffer != 0) {
                backend.bindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
            }
        }
    }

    private static int uploadCompressedPage(int size, CompressedPageData compressed) {
        if (GlDispatch.isRenderThread()) {
            BridgeSupport.flareHost().stateTracker().ensureLegacy();
        }
        final GlBackend backend = GlBackend.lwjgl3();
        final GlCapabilitiesProfile caps = backend.probeCapabilities();
        int previousTexture = backend.getInteger(GL11.GL_TEXTURE_BINDING_2D);
        int unpackBuffer = caps.pixelBufferObject()
                ? backend.getInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING) : 0;
        drainStaleGlErrors(backend);
        int texture = backend.createTexture();
        if (texture == 0) {
            throw new WeaponAtlasUploadException("glGenTextures", size, backend.getError());
        }
        try {
            if (unpackBuffer != 0) {
                backend.bindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            }
            uploadCompressedLevelsToBound(backend, texture, size, compressed, caps);
            BridgeSupport.onExecutedCreateTexture(GL11.GL_TEXTURE_2D, texture);
            return texture;
        } catch (RuntimeException | Error failure) {
            backend.deleteTexture(texture);
            BridgeSupport.onExecutedDeleteTexture(texture);
            throw failure;
        } finally {
            backend.bindTexture2d(previousTexture);
            if (unpackBuffer != 0) {
                backend.bindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
            }
        }
    }

    private static void upgradeCompressedPageInPlace(int textureId,
                                                     int size,
                                                     String pageLabel,
                                                     CompressedPageData compressed) {
        if (GlDispatch.isRenderThread()) {
            BridgeSupport.flareHost().stateTracker().ensureLegacy();
        }
        final GlBackend backend = GlBackend.lwjgl3();
        if (!backend.isTexture(textureId)) {
            LOGGER.debug("[SSOptimizer] 图集页纹理已失效，跳过原地 BC 升级: textureId=" + textureId);
            return;
        }
        final GlCapabilitiesProfile caps = backend.probeCapabilities();
        int previousTexture = backend.getInteger(GL11.GL_TEXTURE_BINDING_2D);
        int unpackBuffer = caps.pixelBufferObject()
                ? backend.getInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING) : 0;
        drainStaleGlErrors(backend);
        try {
            if (unpackBuffer != 0) {
                backend.bindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            }
            uploadCompressedLevelsToBound(backend, textureId, size, compressed, caps);
            LOGGER.info("[SSOptimizer] 图集页已原地升级为 BC7 压缩纹理: " + pageLabel
                    + " (textureId=" + textureId + ", " + size + "²)");
        } catch (WeaponAtlasUploadException failure) {
            LOGGER.warn("[SSOptimizer] 图集页原地升级为 BC 压缩纹理失败: " + pageLabel
                    + " (textureId=" + textureId + ")", failure);
        } finally {
            backend.bindTexture2d(previousTexture);
            if (unpackBuffer != 0) {
                backend.bindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
            }
        }
    }

    private static void uploadCompressedLevelsToBound(GlBackend backend,
                                                      int textureId,
                                                      int size,
                                                      CompressedPageData compressed,
                                                      GlCapabilitiesProfile caps) {
        final List<CompressedMipLevel> levels = compressed.levels();
        if (levels.isEmpty()) {
            throw new WeaponAtlasUploadException("emptyCompressedLevels", size, GL11.GL_INVALID_VALUE);
        }
        backend.bindTexture2d(textureId);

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
        backend.compressedTexImage2d(GL11.GL_TEXTURE_2D, 0, internalFormat,
                baseLevel.width(), baseLevel.height(), baseWindow);
        final int baseError = backend.getError();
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
            backend.compressedTexImage2d(GL11.GL_TEXTURE_2D, level, internalFormat,
                    entry.width(), entry.height(), window);
            final int mipError = backend.getError();
            if (mipError != GL11.GL_NO_ERROR) {
                applyCompressedTextureParameters(backend, caps, maxUploadedLevel);
                throw new WeaponAtlasUploadException("glCompressedTexImage2D(level=" + level + ")", size, mipError);
            }
            maxUploadedLevel = level;
        }
        applyCompressedTextureParameters(backend, caps, maxUploadedLevel);
    }

    private static void applyCompressedTextureParameters(GlBackend backend, GlCapabilitiesProfile caps,
                                                         int maxUploadedLevel) {
        backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER,
                maxUploadedLevel > 0 ? GL11.GL_LINEAR_MIPMAP_LINEAR : GL11.GL_LINEAR);
        backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        if (caps.gl14()) {
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL14.GL_GENERATE_MIPMAP, GL11.GL_FALSE);
        }
        if (caps.gl12()) {
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, maxUploadedLevel);
        }
    }

    private static void drainStaleGlErrors(GlBackend backend) {
        for (int i = 0; i < MAX_STALE_ERROR_DRAIN; i++) {
            if (backend.getError() == GL11.GL_NO_ERROR) {
                return;
            }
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
