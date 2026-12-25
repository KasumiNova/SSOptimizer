package github.kasuminova.ssoptimizer.mixin.font;

import com.fs.graphics.font.BitmapFont;
import github.kasuminova.ssoptimizer.common.font.CachedBitmapFontSource;
import github.kasuminova.ssoptimizer.common.font.layout.GlyphProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(value = BitmapFont.class, remap = false)
public abstract class BitmapFontSourceCacheMixin implements CachedBitmapFontSource {
    @Unique
    private GlyphProvider ssoptimizer$cachedGlyphProvider;

    @Unique
    private volatile int ssoptimizer$cachedSourceRevision = -1;

    @Override
    public GlyphProvider ssoptimizer$cachedGlyphProvider() {
        return ssoptimizer$cachedGlyphProvider;
    }

    @Override
    public int ssoptimizer$cachedSourceRevision() {
        return ssoptimizer$cachedSourceRevision;
    }

    @Override
    public void ssoptimizer$cacheGlyphProvider(final GlyphProvider provider, final int revision) {
        ssoptimizer$cachedGlyphProvider = provider;
        ssoptimizer$cachedSourceRevision = revision;
    }
}
