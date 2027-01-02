package github.kasuminova.ssoptimizer.common.font;

import github.kasuminova.ssoptimizer.common.font.layout.GlyphProvider;

public interface CachedBitmapFontSource {

    GlyphProvider ssoptimizer$cachedGlyphProvider();

    int ssoptimizer$cachedSourceRevision();

    void ssoptimizer$cacheGlyphProvider(GlyphProvider provider, int revision);

}
