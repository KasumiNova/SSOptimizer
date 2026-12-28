package github.kasuminova.ssoptimizer.mixin.font;

import com.fs.graphics.TextureObject;
import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapGlyph;
import com.fs.graphics.font.FontPage;
import github.kasuminova.ssoptimizer.common.font.CachedBitmapFontSource;
import github.kasuminova.ssoptimizer.common.font.FontGlyphSources;
import github.kasuminova.ssoptimizer.common.font.NativeFontRasterizer;
import github.kasuminova.ssoptimizer.common.font.OriginalGameFontOverrides;
import github.kasuminova.ssoptimizer.common.font.layout.GlyphProvider;
import org.apache.log4j.Logger;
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
    @Unique
    private static final Logger SSOPTIMIZER$LOGGER = Logger.getLogger(BitmapFontSourceCacheMixin.class);

    @Shadow(remap = false)
    private FontPage[] pages;

    @Shadow(remap = false)
    private BitmapGlyph[] glyphs;

    @Shadow(remap = false)
    private String fontFile;

    @Shadow(remap = false)
    private TextureObject texture;

    @Shadow(remap = false)
    public abstract String getFontPath();

    @Shadow(remap = false)
    public abstract int getScaleWidth();

    @Shadow(remap = false)
    public abstract int getScaleHeight();

    @Shadow(remap = false)
    public abstract void loadFontTexture(String dirPath) throws IOException;

    @Unique
    private GlyphProvider ssoptimizer$cachedGlyphProvider;

    @Unique
    private volatile int ssoptimizer$cachedSourceRevision = -1;

    @Unique
    private volatile OriginalGameFontOverrides.FontOverrideSpec ssoptimizer$overrideSpec;

    @Unique
    private volatile boolean ssoptimizer$overrideSpecResolved;

    @Unique
    private volatile String ssoptimizer$deferredDirPath;

    @Unique
    private boolean ssoptimizer$materializingDeferredTexture;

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
    private void ssoptimizer$deferOverriddenFontTexture(final String dirPath, final CallbackInfo ci) {
        if (this.ssoptimizer$materializingDeferredTexture || ssoptimizer$activeOverrideSpec() == null) {
            return;
        }
        if (this.pages == null || this.pages.length == 0 || this.pages[0] == null) {
            return;
        }
        final String pageFile = this.pages[0].getFileName();
        if (pageFile == null || pageFile.isBlank()) {
            return;
        }
        this.fontFile = "Font_" + dirPath + "/" + pageFile;
        this.texture = null;
        this.ssoptimizer$deferredDirPath = dirPath;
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
        if (this.ssoptimizer$deferredDirPath != null && this.texture == null) {
            ssoptimizer$materializeDeferredTexture();
        }
    }

    @Unique
    private synchronized void ssoptimizer$materializeDeferredTexture() {
        final String dirPath = this.ssoptimizer$deferredDirPath;
        if (dirPath == null || this.texture != null) {
            return;
        }
        this.ssoptimizer$materializingDeferredTexture = true;
        try {
            loadFontTexture(dirPath);
            this.ssoptimizer$deferredDirPath = null;
        } catch (final IOException e) {
            SSOPTIMIZER$LOGGER.error("[SSOptimizer] 按需加载被 TTF 接管的原版字体纹理失败: " + this.fontFile, e);
        } finally {
            this.ssoptimizer$materializingDeferredTexture = false;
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
