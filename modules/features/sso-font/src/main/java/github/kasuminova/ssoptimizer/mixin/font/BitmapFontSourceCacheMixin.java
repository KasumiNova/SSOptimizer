package github.kasuminova.ssoptimizer.mixin.font;

import com.fs.graphics.font.BitmapFont;
import github.kasuminova.ssoptimizer.common.font.CachedBitmapFontSource;
import github.kasuminova.ssoptimizer.common.font.FontGlyphSources;
import github.kasuminova.ssoptimizer.common.font.NativeFontRasterizer;
import github.kasuminova.ssoptimizer.common.font.OriginalGameFontOverrides;
import github.kasuminova.ssoptimizer.common.font.layout.GlyphProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = BitmapFont.class, remap = false)
public abstract class BitmapFontSourceCacheMixin implements CachedBitmapFontSource {
    @Shadow(remap = false)
    public abstract String getFontPath();

    @Unique
    private GlyphProvider ssoptimizer$cachedGlyphProvider;

    @Unique
    private volatile int ssoptimizer$cachedSourceRevision = -1;

    @Unique
    private volatile OriginalGameFontOverrides.FontOverrideSpec ssoptimizer$overrideSpec;

    @Unique
    private volatile boolean ssoptimizer$overrideSpecResolved;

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

    @Inject(method = "getNominalFontSize()I", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$canonicalNominalFontSize(final CallbackInfoReturnable<Integer> cir) {
        final OriginalGameFontOverrides.FontOverrideSpec spec = ssoptimizer$activeOverrideSpec();
        if (spec != null) {
            cir.setReturnValue(spec.nominalFontSize());
        }
    }

    @Inject(method = "getLineHeight()I", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$canonicalLineHeight(final CallbackInfoReturnable<Integer> cir) {
        final OriginalGameFontOverrides.FontOverrideSpec spec = ssoptimizer$activeOverrideSpec();
        if (spec != null) {
            cir.setReturnValue(spec.lineHeight());
        }
    }

    @Inject(method = "getBase()I", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$canonicalBase(final CallbackInfoReturnable<Integer> cir) {
        final OriginalGameFontOverrides.FontOverrideSpec spec = ssoptimizer$activeOverrideSpec();
        if (spec != null) {
            cir.setReturnValue(spec.base());
        }
    }

    @Unique
    private OriginalGameFontOverrides.FontOverrideSpec ssoptimizer$activeOverrideSpec() {
        if (!OriginalGameFontOverrides.isEnabled() || !NativeFontRasterizer.isAvailable()) {
            return null;
        }
        if (!ssoptimizer$overrideSpecResolved) {
            ssoptimizer$overrideSpec = OriginalGameFontOverrides.specForPath(getFontPath());
            ssoptimizer$overrideSpecResolved = true;
        }
        final OriginalGameFontOverrides.FontOverrideSpec spec = ssoptimizer$overrideSpec;
        if (spec == null || FontGlyphSources.isTtfFallbackPath(spec.normalizedOriginalFontPath())) {
            return null;
        }
        return spec;
    }
}
