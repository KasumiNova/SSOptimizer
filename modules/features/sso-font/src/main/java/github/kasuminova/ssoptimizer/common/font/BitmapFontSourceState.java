package github.kasuminova.ssoptimizer.common.font;

import github.kasuminova.ssoptimizer.common.font.layout.GlyphProvider;
import org.apache.log4j.Logger;

public final class BitmapFontSourceState {

    private static final Logger LOGGER = Logger.getLogger(BitmapFontSourceState.class);

    public GlyphProvider cachedGlyphProvider;
    public volatile int  cachedSourceRevision = -1;

    public volatile OriginalGameFontOverrides.FontOverrideSpec overrideSpec;

    public volatile boolean overrideSpecResolved;
    public volatile String  deferredDirPath;
    public boolean          materializingDeferredTexture;

    public static void logDeferredTextureLoadFailure(final String fontFile, final Throwable cause) {
        LOGGER.error("[SSOptimizer] 按需加载被 TTF 接管的原版字体纹理失败: " + fontFile, cause);
    }

}
