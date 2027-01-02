package github.kasuminova.ssoptimizer.mixin.font;

import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.util.GLListManager;
import github.kasuminova.ssoptimizer.common.font.FloatingTextFont;
import github.kasuminova.ssoptimizer.common.font.FontGlyphSources;
import github.kasuminova.ssoptimizer.common.font.FontRendererSsoState;
import github.kasuminova.ssoptimizer.common.font.emit.TextStreamEmitter;
import github.kasuminova.ssoptimizer.common.font.layout.CachedTextLayout;
import github.kasuminova.ssoptimizer.common.font.layout.GlyphProvider;
import github.kasuminova.ssoptimizer.common.font.layout.OutlineGlyphProvider;
import github.kasuminova.ssoptimizer.common.font.layout.TextLayoutDiagnostics;
import github.kasuminova.ssoptimizer.common.font.layout.TextLayoutEngine;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.awt.Color;
import java.nio.FloatBuffer;

@Mixin(targets = GameClassNames.BITMAP_FONT_RENDERER_DOTTED)
public abstract class BitmapFontRendererMixin implements FloatingTextFont {

    @Unique
    private @Nullable FontRendererSsoState ssoptimizer$state;

    @Unique
    private FontRendererSsoState ssoptimizer$state() {
        FontRendererSsoState state = this.ssoptimizer$state;
        if (state == null) {
            state = new FontRendererSsoState();
            this.ssoptimizer$state = state;
        }
        return state;
    }

    @Override
    public void ssoptimizer$useFloatingGlyphs() {
        ssoptimizer$state().floatingGlyphs = true;
    }

    @Shadow(remap = false)
    private @Nullable BitmapFont font;

    @Shadow(remap = false)
    private float requestedFontSize;

    @Shadow(remap = false)
    private @Nullable String text;
    @Shadow(remap = false)
    private @Nullable String renderText;

    @Shadow(remap = false)
    private float alpha;
    @Shadow(remap = false)
    private float textWidth;
    @Shadow(remap = false)
    private float textHeight;

    @Shadow(remap = false)
    private GLListManager.@Nullable GLListToken displayListToken;

    @Shadow(remap = false)
    private float   drawX;
    @Shadow(remap = false)
    private float   drawY;
    @Shadow(remap = false)
    private Color   textColor;
    @Shadow(remap = false)
    private Color   outlineColor;
    @Shadow(remap = false)
    private Color   highlightColor;
    @Shadow(remap = false)
    private boolean shadowEnabled;
    @Shadow(remap = false)
    private boolean borderEnabled;
    @Shadow(remap = false)
    private boolean underlineEnabled;
    @Shadow(remap = false)
    private boolean visible;
    @Shadow(remap = false)
    private float   borderAlpha;
    @Shadow(remap = false)
    private float   shadowAlpha;
    @Shadow(remap = false)
    private float   textAlpha;
    @Shadow(remap = false)
    private float   highlightAlpha;

    @Shadow(remap = false)
    private float @Nullable [] colorAlphas;

    @Shadow(remap = false)
    private int blendSrcFactor;
    @Shadow(remap = false)
    private int blendDstFactor;
    @Shadow(remap = false)
    private int selectionStart;
    @Shadow(remap = false)
    private int selectionEnd;

    @Shadow(remap = false)
    private boolean @Nullable [] charSelectionFlags;
    @Shadow(remap = false)
    private int @Nullable []     charWordIndexes;

    @Shadow(remap = false)
    private @Nullable Color @Nullable [] wordColors;

    @Shadow(remap = false)
    private float shadowOffsetX;
    @Shadow(remap = false)
    private float shadowOffsetY;
    @Shadow(remap = false)
    private int   shadowCopies;
    @Shadow(remap = false)
    private float shadowScale;

    @Shadow(remap = false)
    private @Nullable FloatBuffer shearMatrix;

    @Shadow(remap = false)
    protected boolean isCompactFont;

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
        final FontRendererSsoState s = ssoptimizer$state();
        final BitmapFont currentFont = this.font;
        if (currentFont == null) {
            this.textHeight = 100.0f;
            this.textWidth = 100.0f;
            s.metricsBaseValid = false;
            return;
        }
        if (currentText.isEmpty()) {
            final float scale = size / (float) currentFont.getNominalFontSize();
            this.textHeight = (int) (scale * (float) currentFont.getLineHeight());
            this.textWidth = 0.0f;
            s.metricsBaseValid = false;
            return;
        }
        if (currentText.indexOf('\n') < 0) {
            final float scale = size / (float) currentFont.getNominalFontSize();
            this.textHeight = (int) (scale * (float) currentFont.getLineHeight());
        } else {
            this.textHeight = getTextHeight(currentText);
        }
        final int sourceRev = FontGlyphSources.sourceRevision();
        if (wasUnwrapped
                && s.metricsBaseValid
                && s.metricsBaseFont == currentFont
                && s.metricsBaseRevision == sourceRev
                && currentText.equals(s.metricsBaseText)
                && s.metricsBaseFontSize > 0.0f) {
            this.textWidth = s.metricsBaseWidth * (size / s.metricsBaseFontSize);
        } else {
            final float computedWidth = getTextWidth(currentText);
            this.textWidth = computedWidth;
            if (size > 0.0f) {
                s.metricsBaseValid = true;
                s.metricsBaseFont = currentFont;
                s.metricsBaseRevision = sourceRev;
                s.metricsBaseText = currentText;
                s.metricsBaseFontSize = size;
                s.metricsBaseWidth = computedWidth;
            } else {
                s.metricsBaseValid = false;
            }
        }
    }

    @Inject(method = "setAlpha(FZ)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$skipUnchangedAlpha(final float nextAlpha, final boolean force, final CallbackInfo ci) {
        final FontRendererSsoState s = this.ssoptimizer$state;
        if (s != null
                && !force
                && s.alphaValid
                && this.wordColors == null
                && !Float.isNaN(nextAlpha)
                && Float.floatToRawIntBits(this.alpha) == Float.floatToRawIntBits(nextAlpha)
                && this.shadowCopies == s.alphaShadowCopies
                && this.textColor == s.alphaTextColor
                && this.outlineColor == s.alphaOutlineColor
                && this.highlightColor == s.alphaHighlightColor) {
            ci.cancel();
        }
    }

    @Inject(method = "setAlpha(FZ)V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$recordAlphaInputs(final float nextAlpha, final boolean force, final CallbackInfo ci) {
        if (this.wordColors == null) {
            final FontRendererSsoState s = ssoptimizer$state();
            s.alphaValid = true;
            s.alphaShadowCopies = this.shadowCopies;
            s.alphaTextColor = this.textColor;
            s.alphaOutlineColor = this.outlineColor;
            s.alphaHighlightColor = this.highlightColor;
        } else {
            final FontRendererSsoState existing = this.ssoptimizer$state;
            if (existing != null) {
                existing.alphaValid = false;
            }
        }
    }

    @Inject(method = "render", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$renderWithLayoutEngine(final CallbackInfo ci) {
        final BitmapFont currentFont = this.font;
        final String currentRenderText = this.renderText;
        if (currentRenderText != null && currentFont == null) {
            ci.cancel();
            FontRendererSsoState.logNullFontOnce();
            return;
        }
        if (currentFont == null || currentRenderText == null) {
            return;
        }
        final FontRendererSsoState s = ssoptimizer$state();
        final GlyphProvider provider = s.resolveProvider(currentFont, requestedFontSize);
        ci.cancel();
        if (currentRenderText.isEmpty()) {
            return;
        }

        final OutlineGlyphProvider outline = provider instanceof OutlineGlyphProvider candidate
                && candidate.synthesizesOutline()
                        ? candidate
                        : null;
        final FloatBuffer currentShearMatrix = this.shearMatrix;
        final float shear = currentShearMatrix != null ? currentShearMatrix.get(4) : 0f;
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

        final CachedTextLayout cached = s.cachedLayout;
        final CachedTextLayout layout;
        if (simpleColoring) {
            if (cached != null
                    && !s.layoutComplex
                    && s.matchesCachedLayout(provider, epoch, fontSizeBits, flags,
                            shadowOffXBits, shadowOffYBits, shadowCopies, shadowScaleBits, shearBits, currentRenderText)) {
                layout = cached;
            } else {
                layout = TextLayoutEngine.layoutSimple(
                        currentRenderText, requestedFontSize, borderEnabled, shadowEnabled,
                        shadowOffsetX, shadowOffsetY, shadowCopies, shadowScale,
                        compactFlag, shear, provider);
                if (layout.cacheable()) {
                    s.cachedLayout = layout;
                    s.layoutComplex = false;
                    s.layoutProvider = provider;
                    s.layoutEpoch = epoch;
                    s.layoutText = currentRenderText;
                    s.layoutFontSizeBits = fontSizeBits;
                    s.layoutFlags = flags;
                    s.layoutShadowOffsetXBits = shadowOffXBits;
                    s.layoutShadowOffsetYBits = shadowOffYBits;
                    s.layoutShadowCopies = shadowCopies;
                    s.layoutShadowScaleBits = shadowScaleBits;
                    s.layoutShearBits = shearBits;
                    s.layoutWordColorRgbs = null;
                    s.layoutColorAlphas = null;
                    s.layoutCharSelectionFlags = null;
                    s.layoutCharWordIndexes = null;
                } else {
                    s.clearCachedLayout();
                }
            }
        } else {
            final int textAlphaBits = Float.floatToRawIntBits(textAlpha);
            final int highlightRgb = highlightColor.getRGB() & 0xFFFFFF;
            final int highlightAlphaBits = Float.floatToRawIntBits(highlightAlpha);
            final float[] currentColorAlphas = this.colorAlphas;
            final boolean[] currentCharSelectionFlags = this.charSelectionFlags;
            final int[] currentCharWordIndexes = this.charWordIndexes;
            if (cached != null
                    && s.layoutComplex
                    && s.matchesCachedLayout(provider, epoch, fontSizeBits, flags,
                            shadowOffXBits, shadowOffYBits, shadowCopies, shadowScaleBits, shearBits, currentRenderText)
                    && s.matchesComplexColoring(textRgb, textAlphaBits, highlightRgb, highlightAlphaBits,
                            selectionStart, selectionEnd, wordColors, currentColorAlphas, currentCharSelectionFlags, currentCharWordIndexes)) {
                layout = cached;
            } else {
                final int[] wordRgbs = FontRendererSsoState.extractWordColorRgbs(wordColors);
                layout = TextLayoutEngine.layoutComplex(
                        currentRenderText, requestedFontSize,
                        textRgb, textAlpha, highlightRgb, highlightAlpha,
                        wordRgbs, currentColorAlphas,
                        selectionStart, selectionEnd, currentCharSelectionFlags, currentCharWordIndexes,
                        underlineEnabled, shadowEnabled, borderEnabled,
                        shadowOffsetX, shadowOffsetY, shadowCopies, shadowScale,
                        compactFlag, shear, visible, provider);
                if (layout.cacheable()) {
                    s.cachedLayout = layout;
                    s.layoutComplex = true;
                    s.layoutProvider = provider;
                    s.layoutEpoch = epoch;
                    s.layoutText = currentRenderText;
                    s.layoutFontSizeBits = fontSizeBits;
                    s.layoutFlags = flags;
                    s.layoutShadowOffsetXBits = shadowOffXBits;
                    s.layoutShadowOffsetYBits = shadowOffYBits;
                    s.layoutShadowCopies = shadowCopies;
                    s.layoutShadowScaleBits = shadowScaleBits;
                    s.layoutShearBits = shearBits;
                    s.layoutTextColorRgb = textRgb;
                    s.layoutTextAlphaBits = textAlphaBits;
                    s.layoutHighlightColorRgb = highlightRgb;
                    s.layoutHighlightAlphaBits = highlightAlphaBits;
                    s.layoutSelectionStart = selectionStart;
                    s.layoutSelectionEnd = selectionEnd;
                    s.layoutWordColorRgbs = wordRgbs;
                    s.layoutColorAlphas = currentColorAlphas != null ? currentColorAlphas.clone() : null;
                    s.layoutCharSelectionFlags = currentCharSelectionFlags != null ? currentCharSelectionFlags.clone() : null;
                    s.layoutCharWordIndexes = currentCharWordIndexes != null ? currentCharWordIndexes.clone() : null;
                } else {
                    s.clearCachedLayout();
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
                    currentFont.getTexture(), blendSrcFactor, blendDstFactor);
        }

        if (TextLayoutDiagnostics.isEnabled()) {
            TextLayoutDiagnostics.recordV2Render(layout.passCount(), layout.quadCount(), requestedFontSize);
        }
    }

}
