package github.kasuminova.ssoptimizer.mixin.font;

import com.fs.graphics.TextureObject;
import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapGlyph;
import com.fs.graphics.font.FontPage;
import github.kasuminova.ssoptimizer.common.font.BitmapFontSourceState;
import github.kasuminova.ssoptimizer.common.font.CachedBitmapFontSource;
import github.kasuminova.ssoptimizer.common.font.FontGlyphSources;
import github.kasuminova.ssoptimizer.common.font.NativeFontRasterizer;
import github.kasuminova.ssoptimizer.common.font.OriginalGameFontOverrides;
import github.kasuminova.ssoptimizer.common.font.layout.GlyphProvider;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.IOException;
import java.util.Arrays;

@Mixin(value = BitmapFont.class, remap = false)
public abstract class BitmapFontSourceCacheMixin implements CachedBitmapFontSource {

    @Shadow(remap = false)
    private @Nullable FontPage @Nullable [] pages;

    @Shadow(remap = false)
    private @Nullable BitmapGlyph[] glyphs;

    @Shadow(remap = false)
    private @Nullable String fontFile;

    @Shadow(remap = false)
    private @Nullable TextureObject texture;

    @Shadow(remap = false)
    public abstract @Nullable String getFontPath();

    @Shadow(remap = false)
    public abstract int getScaleWidth();

    @Shadow(remap = false)
    public abstract int getScaleHeight();

    @Shadow(remap = false)
    public abstract void loadFontTexture(String dirPath) throws IOException;

    @Unique
    private volatile @Nullable BitmapFontSourceState ssoptimizer$sourceState;

    @Unique
    private BitmapFontSourceState ssoptimizer$sourceState() {
        BitmapFontSourceState state = this.ssoptimizer$sourceState;
        if (state == null) {
            synchronized (this) {
                state = this.ssoptimizer$sourceState;
                if (state == null) {
                    state = new BitmapFontSourceState();
                    this.ssoptimizer$sourceState = state;
                }
            }
        }
        return state;
    }

    @Override
    public @Nullable GlyphProvider ssoptimizer$cachedGlyphProvider() {
        final BitmapFontSourceState state = this.ssoptimizer$sourceState;
        return state != null ? state.cachedGlyphProvider : null;
    }

    @Override
    public int ssoptimizer$cachedSourceRevision() {
        final BitmapFontSourceState state = this.ssoptimizer$sourceState;
        return state != null ? state.cachedSourceRevision : -1;
    }

    @Override
    public void ssoptimizer$cacheGlyphProvider(final GlyphProvider provider, final int revision) {
        final BitmapFontSourceState state = ssoptimizer$sourceState();
        state.cachedGlyphProvider = provider;
        state.cachedSourceRevision = revision;
    }

    /**
     * @author SSOptimizer
     * @reason 将线性 id+100 扩容与手写循环拷贝替换为倍增扩容和 Arrays.copyOf
     */
    @Overwrite(remap = false)
    public void addGlyph(final BitmapGlyph glyph) {
        final float scaleWidth = (float) getScaleWidth();
        final float scaleHeight = (float) getScaleHeight();
        glyph.setTexX((float) glyph.getX() / scaleWidth);
        glyph.setTexY((float) glyph.getYFlipped() / scaleHeight);
        glyph.setTexWidth((float) glyph.getWidth() / scaleWidth);
        glyph.setTexHeight((float) glyph.getHeight() / scaleHeight);

        final int glyphId = glyph.getGlyphId();
        if (glyphId >= this.glyphs.length) {
            final int doubled = this.glyphs.length >= 128 ? this.glyphs.length << 1 : 256;
            final int newLength = Math.max(glyphId + 1, Math.max(doubled, 256));
            this.glyphs = Arrays.copyOf(this.glyphs, newLength);
        }
        this.glyphs[glyphId] = glyph;
    }

    @Inject(method = "loadFontTexture(Ljava/lang/String;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$deferOverriddenFontTexture(final @Nullable String dirPath, final CallbackInfo ci) {
        final BitmapFontSourceState existing = this.ssoptimizer$sourceState;
        if ((existing != null && existing.materializingDeferredTexture) || ssoptimizer$activeOverrideSpec() == null) {
            return;
        }
        final @Nullable FontPage[] currentPages = this.pages;
        if (currentPages == null || currentPages.length == 0) {
            return;
        }
        final FontPage firstPage = currentPages[0];
        if (firstPage == null) {
            return;
        }
        final String pageFile = firstPage.getFileName();
        if (pageFile == null || pageFile.isBlank()) {
            return;
        }
        this.fontFile = "Font_" + dirPath + "/" + pageFile;
        this.texture = null;
        ssoptimizer$sourceState().deferredDirPath = dirPath;
        ci.cancel();
    }

    @Inject(method = "getTexture()Lcom/fs/graphics/TextureObject;", at = @At("HEAD"), remap = false)
    private void ssoptimizer$ensureDeferredFontTextureOnGetTexture(final CallbackInfoReturnable<TextureObject> cir) {
        ssoptimizer$ensureDeferredFontTexture();
    }

    @Inject(method = "getFontFile()Ljava/lang/String;", at = @At("HEAD"), remap = false)
    private void ssoptimizer$ensureDeferredFontTextureOnGetFontFile(final CallbackInfoReturnable<String> cir) {
        ssoptimizer$ensureDeferredFontTexture();
    }

    @Unique
    private void ssoptimizer$ensureDeferredFontTexture() {
        final BitmapFontSourceState state = this.ssoptimizer$sourceState;
        if (state != null && state.deferredDirPath != null && this.texture == null) {
            ssoptimizer$materializeDeferredTexture(state);
        }
    }

    @Unique
    private synchronized void ssoptimizer$materializeDeferredTexture(final BitmapFontSourceState state) {
        final String dirPath = state.deferredDirPath;
        if (dirPath == null || this.texture != null) {
            return;
        }
        state.materializingDeferredTexture = true;
        try {
            loadFontTexture(dirPath);
            state.deferredDirPath = null;
        } catch (final IOException e) {
            BitmapFontSourceState.logDeferredTextureLoadFailure(this.fontFile, e);
        } finally {
            state.materializingDeferredTexture = false;
        }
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
    private OriginalGameFontOverrides.@Nullable FontOverrideSpec ssoptimizer$activeOverrideSpec() {
        if (!OriginalGameFontOverrides.isEnabled() || !NativeFontRasterizer.isAvailable()) {
            return null;
        }
        final BitmapFontSourceState state = ssoptimizer$sourceState();
        if (!state.overrideSpecResolved) {
            state.overrideSpec = OriginalGameFontOverrides.specForPath(getFontPath());
            state.overrideSpecResolved = true;
        }
        final OriginalGameFontOverrides.FontOverrideSpec spec = state.overrideSpec;
        if (spec == null || FontGlyphSources.isTtfFallbackPath(spec.normalizedOriginalFontPath())) {
            return null;
        }
        return spec;
    }

}
