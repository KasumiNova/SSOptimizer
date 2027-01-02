package github.kasuminova.ssoptimizer.common.font;

import github.kasuminova.ssoptimizer.common.font.layout.GlyphProvider;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

public final class BitmapFontSourceState {

    private static final Logger LOGGER = Logger.getLogger(BitmapFontSourceState.class);

    public @Nullable GlyphProvider cachedGlyphProvider;

    public volatile int cachedSourceRevision = -1;

    public volatile OriginalGameFontOverrides.@Nullable FontOverrideSpec overrideSpec;

    public volatile @Nullable String deferredDirPath;

    public volatile boolean overrideSpecResolved;
    public boolean          materializingDeferredTexture;

    public static void logDeferredTextureLoadFailure(final @Nullable String fontFile, final Throwable cause) {
        LOGGER.error("[SSOptimizer] 按需加载被 TTF 接管的原版字体纹理失败: " + fontFile, cause);
    }

}
