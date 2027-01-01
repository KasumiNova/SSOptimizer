package github.kasuminova.ssoptimizer.mixin.font;

import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.util.GLListManager;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.ssoptimizer.common.font.AnimatedFontSize;
import github.kasuminova.ssoptimizer.common.font.FloatingTextFont;
import github.kasuminova.ssoptimizer.common.font.FontGlyphSources;
import github.kasuminova.ssoptimizer.common.font.TtfGlyphProvider;
import github.kasuminova.ssoptimizer.common.font.emit.TextStreamEmitter;
import github.kasuminova.ssoptimizer.common.font.layout.CachedTextLayout;
import github.kasuminova.ssoptimizer.common.font.layout.GlyphProvider;
import github.kasuminova.ssoptimizer.common.font.layout.OutlineGlyphProvider;
import github.kasuminova.ssoptimizer.common.font.layout.TextLayoutDiagnostics;
import github.kasuminova.ssoptimizer.common.font.layout.TextLayoutEngine;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.apache.log4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.awt.Color;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

@Mixin(targets = GameClassNames.BITMAP_FONT_RENDERER_DOTTED)
public abstract class BitmapFontRendererMixin implements FloatingTextFont {

    @Unique private boolean ssoptimizer$floatingGlyphs;
    @Unique private AnimatedFontSize ssoptimizer$scaleHistory;
    @Unique private TtfGlyphProvider ssoptimizer$observedFont;
    @Unique private float ssoptimizer$initialSize;

    @Unique private BitmapFont ssoptimizer$boundFont;
    @Unique private GlyphProvider ssoptimizer$boundProvider;
    @Unique private boolean ssoptimizer$boundFloating;
    @Unique private int ssoptimizer$boundSourceRevision = -1;

    @Unique private CachedTextLayout ssoptimizer$cachedLayout;
    @Unique private GlyphProvider ssoptimizer$layoutProvider;
    @Unique private long ssoptimizer$layoutEpoch;
    @Unique private String ssoptimizer$layoutText;
    @Unique private int ssoptimizer$layoutFontSizeBits;
    @Unique private int ssoptimizer$layoutFlags;
    @Unique private int ssoptimizer$layoutShadowOffsetXBits;
    @Unique private int ssoptimizer$layoutShadowOffsetYBits;
    @Unique private int ssoptimizer$layoutShadowCopies;
    @Unique private int ssoptimizer$layoutShadowScaleBits;
    @Unique private int ssoptimizer$layoutShearBits;
    @Unique private boolean ssoptimizer$layoutComplex;
    @Unique private int ssoptimizer$layoutTextColorRgb;
    @Unique private int ssoptimizer$layoutTextAlphaBits;
    @Unique private int ssoptimizer$layoutHighlightColorRgb;
    @Unique private int ssoptimizer$layoutHighlightAlphaBits;
    @Unique private int ssoptimizer$layoutSelectionStart;
    @Unique private int ssoptimizer$layoutSelectionEnd;
    @Unique private int[] ssoptimizer$layoutWordColorRgbs;
    @Unique private float[] ssoptimizer$layoutColorAlphas;
    @Unique private boolean[] ssoptimizer$layoutCharSelectionFlags;
    @Unique private int[] ssoptimizer$layoutCharWordIndexes;

    @Unique private boolean ssoptimizer$metricsBaseValid;
    @Unique private BitmapFont ssoptimizer$metricsBaseFont;
    @Unique private int ssoptimizer$metricsBaseRevision = -1;
    @Unique private String ssoptimizer$metricsBaseText;
    @Unique private float ssoptimizer$metricsBaseFontSize;
    @Unique private float ssoptimizer$metricsBaseWidth;

    @Unique private boolean ssoptimizer$alphaValid;
    @Unique private int ssoptimizer$alphaShadowCopies;
    @Unique private Color ssoptimizer$alphaTextColor;
    @Unique private Color ssoptimizer$alphaOutlineColor;
    @Unique private Color ssoptimizer$alphaHighlightColor;

    @Override
    public void ssoptimizer$useFloatingGlyphs() {
        ssoptimizer$floatingGlyphs = true;
    }

    private static final Logger SSOPTIMIZER$LOGGER = Logger.getLogger(BitmapFontRendererMixin.class);
    @Unique private static final AtomicBoolean SSOPTIMIZER$NULL_FONT_LOGGED = new AtomicBoolean(false);

    @Shadow(remap = false) private BitmapFont font;
    @Shadow(remap = false) private float requestedFontSize;
    @Shadow(remap = false) private String text;
    @Shadow(remap = false) private String renderText;
    @Shadow(remap = false) private float alpha;
    @Shadow(remap = false) private float textWidth;
    @Shadow(remap = false) private float textHeight;
    @Shadow(remap = false) private GLListManager.GLListToken displayListToken;
    @Shadow(remap = false) private float drawX;
    @Shadow(remap = false) private float drawY;
    @Shadow(remap = false) private Color textColor;
    @Shadow(remap = false) private Color outlineColor;
    @Shadow(remap = false) private Color highlightColor;
    @Shadow(remap = false) private boolean shadowEnabled;
    @Shadow(remap = false) private boolean borderEnabled;
    @Shadow(remap = false) private boolean underlineEnabled;
    @Shadow(remap = false) private boolean visible;
    @Shadow(remap = false) private float borderAlpha;
    @Shadow(remap = false) private float shadowAlpha;
    @Shadow(remap = false) private float textAlpha;
    @Shadow(remap = false) private float highlightAlpha;
    @Shadow(remap = false) private float[] colorAlphas;
    @Shadow(remap = false) private int blendSrcFactor;
    @Shadow(remap = false) private int blendDstFactor;
    @Shadow(remap = false) private int selectionStart;
    @Shadow(remap = false) private int selectionEnd;
    @Shadow(remap = false) private boolean[] charSelectionFlags;
    @Shadow(remap = false) private int[] charWordIndexes;
    @Shadow(remap = false) private Color[] wordColors;
    @Shadow(remap = false) private float shadowOffsetX;
    @Shadow(remap = false) private float shadowOffsetY;
    @Shadow(remap = false) private int shadowCopies;
    @Shadow(remap = false) private float shadowScale;
    @Shadow(remap = false) private FloatBuffer shearMatrix;
    @Shadow(remap = false) protected boolean isCompactFont;

    @Shadow(remap = false)
    protected abstract void updateCompactFontFlag();

    @Shadow(remap = false)
    public abstract float getTextWidth(String value);

    @Shadow(remap = false)
    public abstract float getTextHeight(String value);

    @Inject(method = "setFontSize(F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$fastSetFontSize(final float rawSize, final CallbackInfo ci) {
        final float size = Math.abs(rawSize);
        if (this.requestedFontSize == size) {
            ci.cancel();
            return;
        }
        if (this.displayListToken != null) {
            return;
        }
        ci.cancel();
        this.requestedFontSize = size;
        final String currentText = this.text == null ? "" : this.text;
        this.text = currentText;
        final boolean wasUnwrapped = currentText.equals(this.renderText);
        this.renderText = currentText;
        if (this.font == null) {
            this.textHeight = 100.0f;
            this.textWidth = 100.0f;
            this.ssoptimizer$metricsBaseValid = false;
            return;
        }
        if (currentText.isEmpty()) {
            final float scale = size / (float) this.font.getNominalFontSize();
            this.textHeight = (int) (scale * (float) this.font.getLineHeight());
            this.textWidth = 0.0f;
            this.ssoptimizer$metricsBaseValid = false;
            return;
        }
        if (currentText.indexOf('\n') < 0) {
            final float scale = size / (float) this.font.getNominalFontSize();
            this.textHeight = (int) (scale * (float) this.font.getLineHeight());
        } else {
            this.textHeight = getTextHeight(currentText);
        }
        final int sourceRev = FontGlyphSources.sourceRevision();
        if (wasUnwrapped
                && this.ssoptimizer$metricsBaseValid
                && this.ssoptimizer$metricsBaseFont == this.font
                && this.ssoptimizer$metricsBaseRevision == sourceRev
                && currentText.equals(this.ssoptimizer$metricsBaseText)
                && this.ssoptimizer$metricsBaseFontSize > 0.0f) {
            this.textWidth = this.ssoptimizer$metricsBaseWidth * (size / this.ssoptimizer$metricsBaseFontSize);
        } else {
            final float computedWidth = getTextWidth(currentText);
            this.textWidth = computedWidth;
            if (size > 0.0f) {
                this.ssoptimizer$metricsBaseValid = true;
                this.ssoptimizer$metricsBaseFont = this.font;
                this.ssoptimizer$metricsBaseRevision = sourceRev;
                this.ssoptimizer$metricsBaseText = currentText;
                this.ssoptimizer$metricsBaseFontSize = size;
                this.ssoptimizer$metricsBaseWidth = computedWidth;
            } else {
                this.ssoptimizer$metricsBaseValid = false;
            }
        }
    }

    @Inject(method = "setAlpha(FZ)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$skipUnchangedAlpha(final float nextAlpha, final boolean force, final CallbackInfo ci) {
        if (!force
                && this.ssoptimizer$alphaValid
                && this.wordColors == null
                && !Float.isNaN(nextAlpha)
                && Float.floatToRawIntBits(this.alpha) == Float.floatToRawIntBits(nextAlpha)
                && this.shadowCopies == this.ssoptimizer$alphaShadowCopies
                && this.textColor == this.ssoptimizer$alphaTextColor
                && this.outlineColor == this.ssoptimizer$alphaOutlineColor
                && this.highlightColor == this.ssoptimizer$alphaHighlightColor) {
            ci.cancel();
        }
    }

    @Inject(method = "setAlpha(FZ)V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$recordAlphaInputs(final float nextAlpha, final boolean force, final CallbackInfo ci) {
        if (this.wordColors == null) {
            this.ssoptimizer$alphaValid = true;
            this.ssoptimizer$alphaShadowCopies = this.shadowCopies;
            this.ssoptimizer$alphaTextColor = this.textColor;
            this.ssoptimizer$alphaOutlineColor = this.outlineColor;
            this.ssoptimizer$alphaHighlightColor = this.highlightColor;
        } else {
            this.ssoptimizer$alphaValid = false;
        }
    }

    @Inject(method = "render", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$renderWithLayoutEngine(final CallbackInfo ci) {
        if (renderText != null && font == null) {
            ci.cancel();
            if (SSOPTIMIZER$NULL_FONT_LOGGED.compareAndSet(false, true)) {
                SSOPTIMIZER$LOGGER.warn("[SSOptimizer] trying to render non-null text with a null font (subsequent occurrences suppressed)");
            }
            return;
        }
        if (font == null || renderText == null) {
            return;
        }
        final GlyphProvider provider = ssoptimizer$resolveProvider();
        ci.cancel();
        if (renderText.isEmpty()) {
            return;
        }

        final OutlineGlyphProvider outline = provider instanceof OutlineGlyphProvider candidate
                && candidate.synthesizesOutline()
                ? candidate : null;
        final float shear = shearMatrix != null ? shearMatrix.get(4) : 0f;
        final boolean simpleColoring = selectionStart < 0
                && selectionEnd < 0
                && charSelectionFlags == null
                && wordColors == null;

        final boolean compactFlag;
        if (outline == null) {
            updateCompactFontFlag();
            compactFlag = isCompactFont;
        } else {
            compactFlag = false;
        }
        final float scale = requestedFontSize / provider.nominalFontSize();
        final long epoch = provider.layoutEpoch(scale);
        final int fontSizeBits = Float.floatToRawIntBits(requestedFontSize);
        final int flags = (borderEnabled ? 1 : 0)
                | (shadowEnabled ? 2 : 0)
                | (underlineEnabled ? 4 : 0)
                | (visible ? 8 : 0)
                | (compactFlag ? 16 : 0);
        final int shadowOffXBits = Float.floatToRawIntBits(shadowOffsetX);
        final int shadowOffYBits = Float.floatToRawIntBits(shadowOffsetY);
        final int shadowScaleBits = Float.floatToRawIntBits(shadowScale);
        final int shearBits = Float.floatToRawIntBits(shear);
        final int textRgb = textColor.getRGB() & 0xFFFFFF;

        final CachedTextLayout layout;
        if (simpleColoring) {
            if (!ssoptimizer$layoutComplex
                    && ssoptimizer$matchesCachedLayout(provider, epoch, fontSizeBits, flags,
                    shadowOffXBits, shadowOffYBits, shadowCopies, shadowScaleBits, shearBits)) {
                layout = ssoptimizer$cachedLayout;
            } else {
                layout = TextLayoutEngine.layoutSimple(
                        renderText, requestedFontSize, borderEnabled, shadowEnabled,
                        shadowOffsetX, shadowOffsetY, shadowCopies, shadowScale,
                        compactFlag, shear, provider);
                if (layout.cacheable()) {
                    ssoptimizer$cachedLayout = layout;
                    ssoptimizer$layoutComplex = false;
                    ssoptimizer$layoutProvider = provider;
                    ssoptimizer$layoutEpoch = epoch;
                    ssoptimizer$layoutText = renderText;
                    ssoptimizer$layoutFontSizeBits = fontSizeBits;
                    ssoptimizer$layoutFlags = flags;
                    ssoptimizer$layoutShadowOffsetXBits = shadowOffXBits;
                    ssoptimizer$layoutShadowOffsetYBits = shadowOffYBits;
                    ssoptimizer$layoutShadowCopies = shadowCopies;
                    ssoptimizer$layoutShadowScaleBits = shadowScaleBits;
                    ssoptimizer$layoutShearBits = shearBits;
                    ssoptimizer$layoutWordColorRgbs = null;
                    ssoptimizer$layoutColorAlphas = null;
                    ssoptimizer$layoutCharSelectionFlags = null;
                    ssoptimizer$layoutCharWordIndexes = null;
                } else {
                    ssoptimizer$clearCachedLayout();
                }
            }
        } else {
            final int textAlphaBits = Float.floatToRawIntBits(textAlpha);
            final int highlightRgb = highlightColor.getRGB() & 0xFFFFFF;
            final int highlightAlphaBits = Float.floatToRawIntBits(highlightAlpha);
            if (ssoptimizer$layoutComplex
                    && ssoptimizer$matchesCachedLayout(provider, epoch, fontSizeBits, flags,
                            shadowOffXBits, shadowOffYBits, shadowCopies, shadowScaleBits, shearBits)
                    && ssoptimizer$matchesComplexColoring(textRgb, textAlphaBits, highlightRgb, highlightAlphaBits)) {
                layout = ssoptimizer$cachedLayout;
            } else {
                final int[] wordRgbs = ssoptimizer$extractWordColorRgbs();
                layout = TextLayoutEngine.layoutComplex(
                        renderText, requestedFontSize,
                        textRgb, textAlpha, highlightRgb, highlightAlpha,
                        wordRgbs, colorAlphas,
                        selectionStart, selectionEnd, charSelectionFlags, charWordIndexes,
                        underlineEnabled, shadowEnabled, borderEnabled,
                        shadowOffsetX, shadowOffsetY, shadowCopies, shadowScale,
                        compactFlag, shear, visible, provider);
                if (layout.cacheable()) {
                    ssoptimizer$cachedLayout = layout;
                    ssoptimizer$layoutComplex = true;
                    ssoptimizer$layoutProvider = provider;
                    ssoptimizer$layoutEpoch = epoch;
                    ssoptimizer$layoutText = renderText;
                    ssoptimizer$layoutFontSizeBits = fontSizeBits;
                    ssoptimizer$layoutFlags = flags;
                    ssoptimizer$layoutShadowOffsetXBits = shadowOffXBits;
                    ssoptimizer$layoutShadowOffsetYBits = shadowOffYBits;
                    ssoptimizer$layoutShadowCopies = shadowCopies;
                    ssoptimizer$layoutShadowScaleBits = shadowScaleBits;
                    ssoptimizer$layoutShearBits = shearBits;
                    ssoptimizer$layoutTextColorRgb = textRgb;
                    ssoptimizer$layoutTextAlphaBits = textAlphaBits;
                    ssoptimizer$layoutHighlightColorRgb = highlightRgb;
                    ssoptimizer$layoutHighlightAlphaBits = highlightAlphaBits;
                    ssoptimizer$layoutSelectionStart = selectionStart;
                    ssoptimizer$layoutSelectionEnd = selectionEnd;
                    ssoptimizer$layoutWordColorRgbs = wordRgbs;
                    ssoptimizer$layoutColorAlphas = colorAlphas != null ? colorAlphas.clone() : null;
                    ssoptimizer$layoutCharSelectionFlags = charSelectionFlags != null ? charSelectionFlags.clone() : null;
                    ssoptimizer$layoutCharWordIndexes = charWordIndexes != null ? charWordIndexes.clone() : null;
                } else {
                    ssoptimizer$clearCachedLayout();
                }
            }
        }

        final int outlineRgb = outlineColor.getRGB() & 0xFFFFFF;
        final int shadowColor = TextLayoutEngine.resolveShadowOrBorderColor(
                outline, borderEnabled, shadowEnabled, outlineRgb, borderAlpha, shadowAlpha, shadowCopies);
        final int strokeColor = TextLayoutEngine.resolveStrokeColor(
                outline, borderEnabled, outlineRgb, borderAlpha, shadowCopies);
        final int fillColor = TextLayoutEngine.resolveFillColor(outline, textRgb, textAlpha, shadowCopies);
        final float offsetX = layout.resolveOffsetX(drawX);
        final float offsetY = layout.resolveOffsetY(drawY);

        provider.flushPendingUploads();
        if (provider.usesAtlasTexture()) {
            TextStreamEmitter.emit(layout, offsetX, offsetY, shadowColor, strokeColor, fillColor,
                    blendSrcFactor, blendDstFactor);
        } else {
            TextStreamEmitter.emit(layout, offsetX, offsetY, shadowColor, strokeColor, fillColor,
                    font.getTexture(), blendSrcFactor, blendDstFactor);
        }

        if (TextLayoutDiagnostics.isEnabled()) {
            TextLayoutDiagnostics.recordV2Render(layout.passCount(), layout.quadCount(), requestedFontSize);
        }
    }

    @Unique
    private GlyphProvider ssoptimizer$resolveProvider() {
        final int sourceRev = FontGlyphSources.sourceRevision();
        GlyphProvider base;
        if (ssoptimizer$boundProvider != null
                && ssoptimizer$boundFont == font
                && ssoptimizer$boundFloating == ssoptimizer$floatingGlyphs
                && ssoptimizer$boundSourceRevision == sourceRev
                && !GlDispatch.isRenderThread()) {
            base = ssoptimizer$boundProvider;
        } else {
            base = FontGlyphSources.resolve(font, ssoptimizer$floatingGlyphs);
            if (!GlDispatch.isRenderThread()) {
                ssoptimizer$boundFont = font;
                ssoptimizer$boundProvider = base;
                ssoptimizer$boundFloating = ssoptimizer$floatingGlyphs;
                ssoptimizer$boundSourceRevision = sourceRev;
            }
        }
        if (!ssoptimizer$floatingGlyphs && base instanceof TtfGlyphProvider ttf
                && GlDispatch.isMainRecordingThread() && ssoptimizer$isAnimated(ttf)) {
            return ttf.floatingTextGlyphs();
        }
        return base;
    }

    @Unique
    private boolean ssoptimizer$matchesCachedLayout(final GlyphProvider provider,
                                                    final long epoch,
                                                    final int fontSizeBits,
                                                    final int flags,
                                                    final int shadowOffXBits,
                                                    final int shadowOffYBits,
                                                    final int copies,
                                                    final int shadowScaleBits,
                                                    final int shearBits) {
        if (ssoptimizer$cachedLayout == null
                || ssoptimizer$layoutProvider != provider
                || ssoptimizer$layoutEpoch != epoch
                || ssoptimizer$layoutFontSizeBits != fontSizeBits
                || ssoptimizer$layoutFlags != flags
                || ssoptimizer$layoutShadowOffsetXBits != shadowOffXBits
                || ssoptimizer$layoutShadowOffsetYBits != shadowOffYBits
                || ssoptimizer$layoutShadowCopies != copies
                || ssoptimizer$layoutShadowScaleBits != shadowScaleBits
                || ssoptimizer$layoutShearBits != shearBits) {
            return false;
        }
        if (ssoptimizer$layoutText == renderText) {
            return true;
        }
        if (ssoptimizer$layoutText != null && ssoptimizer$layoutText.equals(renderText)) {
            ssoptimizer$layoutText = renderText;
            return true;
        }
        return false;
    }

    @Unique
    private boolean ssoptimizer$isAnimated(final TtfGlyphProvider ttf) {
        if (ttf != ssoptimizer$observedFont) {
            ssoptimizer$observedFont = ttf;
            ssoptimizer$initialSize = requestedFontSize;
            ssoptimizer$scaleHistory = null;
            return false;
        }
        if (ssoptimizer$scaleHistory == null && ssoptimizer$initialSize == requestedFontSize) {
            return false;
        }
        final long now = System.nanoTime();
        final float inverse = 1f / ttf.nominalFontSize();
        if (ssoptimizer$scaleHistory == null) {
            ssoptimizer$scaleHistory = new AnimatedFontSize();
            ssoptimizer$scaleHistory.observe(ssoptimizer$initialSize * inverse, now);
        }
        return ssoptimizer$scaleHistory.observe(requestedFontSize * inverse, now);
    }

    @Unique
    private boolean ssoptimizer$matchesComplexColoring(final int textRgb,
                                                       final int textAlphaBits,
                                                       final int highlightRgb,
                                                       final int highlightAlphaBits) {
        if (ssoptimizer$layoutTextColorRgb != textRgb
                || ssoptimizer$layoutTextAlphaBits != textAlphaBits
                || ssoptimizer$layoutHighlightColorRgb != highlightRgb
                || ssoptimizer$layoutHighlightAlphaBits != highlightAlphaBits
                || ssoptimizer$layoutSelectionStart != selectionStart
                || ssoptimizer$layoutSelectionEnd != selectionEnd) {
            return false;
        }
        final Color[] colors = this.wordColors;
        final int[] cachedRgbs = this.ssoptimizer$layoutWordColorRgbs;
        if (colors == null) {
            if (cachedRgbs != null) {
                return false;
            }
        } else {
            if (cachedRgbs == null || cachedRgbs.length != colors.length) {
                return false;
            }
            for (int i = 0; i < colors.length; i++) {
                final Color c = colors[i];
                final int rgb = c != null ? c.getRGB() & 0xFFFFFF : 0;
                if (cachedRgbs[i] != rgb) {
                    return false;
                }
            }
        }
        final float[] alphas = this.colorAlphas;
        final float[] cachedAlphas = this.ssoptimizer$layoutColorAlphas;
        if (alphas == null) {
            if (cachedAlphas != null) {
                return false;
            }
        } else {
            if (cachedAlphas == null || cachedAlphas.length != alphas.length) {
                return false;
            }
            for (int i = 0; i < alphas.length; i++) {
                if (Float.floatToRawIntBits(cachedAlphas[i]) != Float.floatToRawIntBits(alphas[i])) {
                    return false;
                }
            }
        }
        return Arrays.equals(this.ssoptimizer$layoutCharSelectionFlags, this.charSelectionFlags)
                && Arrays.equals(this.ssoptimizer$layoutCharWordIndexes, this.charWordIndexes);
    }

    @Unique
    private void ssoptimizer$clearCachedLayout() {
        ssoptimizer$cachedLayout = null;
        ssoptimizer$layoutWordColorRgbs = null;
        ssoptimizer$layoutColorAlphas = null;
        ssoptimizer$layoutCharSelectionFlags = null;
        ssoptimizer$layoutCharWordIndexes = null;
    }

    @Unique
    private int[] ssoptimizer$extractWordColorRgbs() {
        if (wordColors == null) {
            return null;
        }
        final int[] rgbs = new int[wordColors.length];
        for (int i = 0; i < wordColors.length; i++) {
            final Color color = wordColors[i];
            rgbs[i] = color != null ? color.getRGB() & 0xFFFFFF : 0;
        }
        return rgbs;
    }
}
