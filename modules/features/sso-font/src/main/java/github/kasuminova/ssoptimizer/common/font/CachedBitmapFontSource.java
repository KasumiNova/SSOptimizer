package github.kasuminova.ssoptimizer.common.font;

import github.kasuminova.ssoptimizer.common.font.layout.GlyphProvider;
import org.jspecify.annotations.Nullable;

public interface CachedBitmapFontSource {

    @Nullable
    GlyphProvider ssoptimizer$cachedGlyphProvider();

    int ssoptimizer$cachedSourceRevision();

    void ssoptimizer$cacheGlyphProvider(GlyphProvider provider, int revision);

}
