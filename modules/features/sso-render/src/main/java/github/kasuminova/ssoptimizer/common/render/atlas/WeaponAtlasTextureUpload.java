package github.kasuminova.ssoptimizer.common.render.atlas;

import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.bridge.opengl.queue.DiscardableGlCommand;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.flare2d.bridge.opengl.state.RecordingContext;
import github.kasuminova.flare2d.bridge.opengl.state.SimulatedGlState;
import github.kasuminova.flare2d.bridge.opengl.state.TextureDeleteNotifier;
import github.kasuminova.flare2d.texture.CompressedMipLevel;
import github.kasuminova.flare2d.texture.PixelFormat;
import github.kasuminova.flare2d.texture.Texture2DDescriptor;
import github.kasuminova.flare2d.texture.TextureFilter;
import github.kasuminova.flare2d.texture.TextureUploads.TextureUploadException;
import github.kasuminova.flare2d.texture.TextureWrap;
import github.kasuminova.ssoptimizer.common.runtime.AtlasTextureCompressionService;
import github.kasuminova.ssoptimizer.common.runtime.AtlasTextureCompressionService.CompressedPageData;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferLease;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

public final class WeaponAtlasTextureUpload {

    private static final Logger LOGGER = Logger.getLogger(WeaponAtlasTextureUpload.class);

    public static final class WeaponAtlasUploadException extends RuntimeException {

        private final int glError;

        public WeaponAtlasUploadException(final String stage, final int size, final int glError) {
            super("[SSOptimizer] 图集纹理上传失败: stage=" + stage + ", size=" + size + "x" + size
                    + ", glError=0x" + Integer.toHexString(glError));
            this.glError = glError;
        }

        public WeaponAtlasUploadException(final String stage, final int size, final int glError, final Throwable cause) {
            super("[SSOptimizer] 图集纹理上传失败: stage=" + stage + ", size=" + size + "x" + size
                    + ", glError=0x" + Integer.toHexString(glError), cause);
            this.glError = glError;
        }

        public int glError() {
            return glError;
        }

    }

    public int upload(final int size, final ByteBuffer pixels) {
        final int texture = execute(() -> uploadPage(size, pixels));
        BridgeSupport.simulatedState().onDirectTextureUploaded(
                texture, PixelFormat.RGBA8.glInternalFormat(), size, size);
        return texture;
    }

    public int uploadCompressed(final int size, final CompressedPageData compressed) {
        final int texture = execute(() -> uploadCompressedPage(size, compressed));
        BridgeSupport.simulatedState().onDirectTextureUploaded(
                texture, compressed.glInternalFormat(), size, size);
        return texture;
    }

    /**
     * 在主循环安全点调用，将已存在的图集纹理原地替换为 BC7 压缩形态。
     * 经 {@link GlDispatch#submit} 异步入队，不触发额外 {@code swapFrames}。
     */
    public void upgradeToCompressedInMainLoop(final int textureId,
                                              final int size,
                                              final String pageLabel,
                                              final @Nullable CompressedPageData compressed) {
        upgradeToCompressedInMainLoop(textureId, size, pageLabel, compressed, null);
    }

    public void upgradeToCompressedInMainLoop(final int textureId,
                                              final int size,
                                              final String pageLabel,
                                              final @Nullable CompressedPageData compressed,
                                              final @Nullable Runnable onComplete) {
        if (textureId <= 0 || compressed == null) {
            runQuietly(onComplete);
            return;
        }
        final boolean renderThread = BridgeSupport.queue().isRenderThread();
        final RecordingContext context = BridgeSupport.recordingContext();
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
                    GlDispatch.onExternalGlStateChange();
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
                    GlDispatch.onExternalGlStateChange();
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

    private static void runQuietly(final @Nullable Runnable callback) {
        if (callback == null) {
            return;
        }
        try {
            callback.run();
        } catch (RuntimeException | Error failure) {
            LOGGER.warn("[SSOptimizer] 图集压缩升级完成回调执行失败", failure);
        }
    }

    public void delete(final int[] textureIds) {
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
            final FlareDevice device = BridgeSupport.flareDevice();
            for (int texture : textureIds) {
                if (texture != 0) {
                    ShipWeaponAtlas.clearPendingUpgrade(texture);
                    TextureDeleteNotifier.notifyBeforeDelete(texture);
                    device.deleteTexture2D(texture);
                    BridgeSupport.onExecutedDeleteTexture(texture);
                }
            }
            return null;
        });
        final SimulatedGlState state = BridgeSupport.simulatedState();
        for (int texture : textureIds) {
            if (texture != 0) {
                state.onDeleteTexture(texture);
            }
        }
    }

    private <T extends @Nullable Object> T execute(final Supplier<T> operation) {
        final boolean renderThread = BridgeSupport.queue().isRenderThread();
        final RecordingContext context = BridgeSupport.recordingContext();
        if (renderThread || context.auxNative) {
            try {
                if (context.auxNative && !renderThread) {
                    return BridgeSupport.callWithSharedContextLock(operation::get);
                }
                return operation.get();
            } finally {
                context.stateDedup.invalidate();
                if (renderThread) {
                    GlDispatch.onExternalGlStateChange();
                }
            }
        }
        final PageCommand<T> command = new PageCommand<>(() -> {
            try {
                return operation.get();
            } finally {
                GlDispatch.onExternalGlStateChange();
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

    private static int uploadPage(final int size, final ByteBuffer pixels) {
        final Texture2DDescriptor desc = Texture2DDescriptor.builder("weapon-atlas-page")
                .size(size, size)
                .format(PixelFormat.RGBA8)
                .filter(TextureFilter.LINEAR_MIPMAP_LINEAR, TextureFilter.LINEAR)
                .wrap(TextureWrap.CLAMP_TO_EDGE, TextureWrap.CLAMP_TO_EDGE)
                .generateMipmap(true)
                .build();
        try {
            final int texture = BridgeSupport.flareDevice().uploadTexture2D(desc, pixels);
            BridgeSupport.onExecutedCreateTexture2d(texture);
            return texture;
        } catch (TextureUploadException failure) {
            throw new WeaponAtlasUploadException("uploadTexture2D", size, failure.glError(), failure);
        }
    }

    private static int uploadCompressedPage(final int size, final CompressedPageData compressed) {
        final int dataLength = compressed.rawContainer().length - compressed.dataRegionOffset();
        final Texture2DDescriptor desc = Texture2DDescriptor.builder("weapon-atlas-page-bc")
                .size(size, size)
                .format(PixelFormat.RGBA8)
                .filter(TextureFilter.LINEAR_MIPMAP_LINEAR, TextureFilter.LINEAR)
                .wrap(TextureWrap.CLAMP_TO_EDGE, TextureWrap.CLAMP_TO_EDGE)
                .generateMipmap(false)
                .build();
        try (DirectBufferLease lease = DirectBufferPool.global().borrow(dataLength)) {
            final List<CompressedMipLevel> mipLevels = toFlareMipLevels(size, compressed, lease.buffer());
            final int texture = BridgeSupport.flareDevice().uploadCompressedTexture2D(
                    desc, compressed.glInternalFormat(), mipLevels);
            BridgeSupport.onExecutedCreateTexture2d(texture);
            return texture;
        } catch (TextureUploadException failure) {
            throw new WeaponAtlasUploadException("uploadCompressedTexture2D", size, failure.glError(), failure);
        }
    }

    private static void upgradeCompressedPageInPlace(final int textureId,
                                                     final int size,
                                                     final String pageLabel,
                                                     final CompressedPageData compressed) {
        final int dataLength = compressed.rawContainer().length - compressed.dataRegionOffset();
        final int result;
        try (DirectBufferLease lease = DirectBufferPool.global().borrow(dataLength)) {
            final List<CompressedMipLevel> mipLevels = toFlareMipLevels(size, compressed, lease.buffer());
            result = BridgeSupport.flareDevice().replaceTexture2DCompressedInPlace(
                    textureId,
                    TextureFilter.LINEAR_MIPMAP_LINEAR,
                    TextureFilter.LINEAR,
                    TextureWrap.CLAMP_TO_EDGE,
                    TextureWrap.CLAMP_TO_EDGE,
                    compressed.glInternalFormat(),
                    mipLevels);
        } catch (WeaponAtlasUploadException failure) {
            LOGGER.warn("[SSOptimizer] 图集页原地升级为 BC 压缩纹理失败: " + pageLabel
                    + " (textureId=" + textureId + ")", failure);
            return;
        }
        if (result < 0) {
            LOGGER.debug("[SSOptimizer] 图集页纹理已失效，跳过原地 BC 升级: textureId=" + textureId);
            return;
        }
        if (result != 0) {
            LOGGER.warn("[SSOptimizer] 图集页原地升级为 BC 压缩纹理失败: " + pageLabel
                    + " (textureId=" + textureId + ", glError=0x" + Integer.toHexString(result) + ")");
            return;
        }
        LOGGER.info("[SSOptimizer] 图集页已原地升级为 BC7 压缩纹理: " + pageLabel
                + " (textureId=" + textureId + ", " + size + "²)");
    }

    private static List<CompressedMipLevel> toFlareMipLevels(final int size,
                                                             final CompressedPageData compressed,
                                                             final ByteBuffer blocks) {
        final List<AtlasTextureCompressionService.CompressedMipLevel> sourceLevels = compressed.levels();
        if (sourceLevels.isEmpty()) {
            throw new WeaponAtlasUploadException("emptyCompressedLevels", size, -1);
        }
        final byte[] raw = compressed.rawContainer();
        final int dataOffset = compressed.dataRegionOffset();
        final int dataLength = raw.length - dataOffset;
        blocks.clear();
        blocks.put(raw, dataOffset, dataLength);
        blocks.flip();

        final List<CompressedMipLevel> out = new ArrayList<>(sourceLevels.size());
        for (int i = 0; i < sourceLevels.size(); i++) {
            final AtlasTextureCompressionService.CompressedMipLevel entry = sourceLevels.get(i);
            final ByteBuffer window = blocks.duplicate();
            final int relativeOffset = entry.dataOffset() - dataOffset;
            window.position(relativeOffset);
            window.limit(relativeOffset + entry.dataLength());
            out.add(new CompressedMipLevel(entry.width(), entry.height(), window));
        }
        return out;
    }

    private record PageCommand<T extends @Nullable Object>(
            Supplier<T> operation,
            CompletableFuture<T> result
    ) implements DiscardableGlCommand {

        PageCommand(final Supplier<T> operation) {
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
