package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionSupport.Format;
import github.kasuminova.ssoptimizer.common.runtime.AtlasTextureCompressionService;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * {@link AtlasTextureCompressionService} 的默认实现。
 * 图集包含大量高对比度小型武器与舰船贴图，因此仅在 GPU 支持 BC7 时启用压缩，避免降级到 BC3 产生明显块噪点。
 */
public final class AtlasTextureCompressionServiceImpl implements AtlasTextureCompressionService {
    private static final AtlasTextureCompressionServiceImpl INSTANCE = new AtlasTextureCompressionServiceImpl();

    private AtlasTextureCompressionServiceImpl() {
    }

    public static AtlasTextureCompressionService shared() {
        return INSTANCE;
    }

    @Override
    public boolean isAtlasCompressionEnabled() {
        return TextureCompressionSupport.isEnabled()
                && TextureCompressionSupport.preferredFormat() == Format.BC7;
    }

    @Override
    public CompressedPageData loadCachedPage(final String pageHash, final int pageSize) {
        if (!isAtlasCompressionEnabled() || pageHash == null || pageHash.isBlank() || pageSize <= 0) {
            return null;
        }
        final CompressedTextureCache.Key key = new CompressedTextureCache.Key(
                pageHash,
                pageSize,
                pageSize,
                true,
                Format.BC7,
                TextureCompressionScheduler.currentQuality()
        );
        final SsobcContainer container = CompressedTextureCache.load(key);
        return container == null ? null : toCompressedPageData(container);
    }

    @Override
    public void schedulePageCompression(final String pageLabel,
                                        final String pageHash,
                                        final int pageSize,
                                        final Supplier<ByteBuffer> pixelSupplier,
                                        final Consumer<CompressedPageData> onCompressed) {
        if (!isAtlasCompressionEnabled()
                || pageHash == null || pageHash.isBlank()
                || pageSize <= 0
                || pixelSupplier == null) {
            return;
        }
        TextureCompressionScheduler.submitAtlasPagePrepass(
                pageLabel,
                pageHash,
                pageSize,
                Format.BC7,
                TextureCompressionScheduler.currentQuality(),
                pixelSupplier,
                container -> {
                    if (onCompressed != null && container != null) {
                        onCompressed.accept(toCompressedPageData(container));
                    }
                }
        );
    }

    static CompressedPageData toCompressedPageData(final SsobcContainer container) {
        final List<SsobcContainer.Level> sourceLevels = container.levels();
        final List<CompressedMipLevel> levels = new ArrayList<>(sourceLevels.size());
        for (final SsobcContainer.Level level : sourceLevels) {
            levels.add(new CompressedMipLevel(
                    level.width(), level.height(), level.dataOffset(), level.dataLength()));
        }
        return new CompressedPageData(
                container.format().glInternalFormat(),
                container.width(),
                container.height(),
                container.raw(),
                container.dataRegionOffset(),
                List.copyOf(levels)
        );
    }
}
