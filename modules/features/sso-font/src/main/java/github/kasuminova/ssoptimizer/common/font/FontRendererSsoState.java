package github.kasuminova.ssoptimizer.common.font;

import com.fs.graphics.font.BitmapFont;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.ssoptimizer.common.font.layout.CachedTextLayout;
import github.kasuminova.ssoptimizer.common.font.layout.GlyphProvider;
import org.apache.log4j.Logger;

import java.awt.Color;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

public final class FontRendererSsoState {

    private static final Logger        LOGGER           = Logger.getLogger(FontRendererSsoState.class);
    private static final AtomicBoolean NULL_FONT_LOGGED = new AtomicBoolean(false);

    public boolean floatingGlyphs;
    public float   initialSize;

    public AnimatedFontSize scaleHistory;
    public TtfGlyphProvider observedFont;

    public BitmapFont    boundFont;
    public GlyphProvider boundProvider;
    public boolean       boundFloating;
    public int           boundSourceRevision = -1;

    public CachedTextLayout cachedLayout;
    public GlyphProvider    layoutProvider;

    public long    layoutEpoch;
    public String  layoutText;
    public int     layoutFontSizeBits;
    public int     layoutFlags;
    public int     layoutShadowOffsetXBits;
    public int     layoutShadowOffsetYBits;
    public int     layoutShadowCopies;
    public int     layoutShadowScaleBits;
    public int     layoutShearBits;
    public boolean layoutComplex;
    public int     layoutTextColorRgb;
    public int     layoutTextAlphaBits;
    public int     layoutHighlightColorRgb;
    public int     layoutHighlightAlphaBits;
    public int     layoutSelectionStart;
    public int     layoutSelectionEnd;

    public int[]     layoutWordColorRgbs;
    public float[]   layoutColorAlphas;
    public boolean[] layoutCharSelectionFlags;
    public int[]     layoutCharWordIndexes;

    public boolean    metricsBaseValid;
    public BitmapFont metricsBaseFont;
    public int        metricsBaseRevision = -1;
    public String     metricsBaseText;
    public float      metricsBaseFontSize;
    public float      metricsBaseWidth;

    public boolean alphaValid;
    public int     alphaShadowCopies;
    public Color   alphaTextColor;
    public Color   alphaOutlineColor;
    public Color   alphaHighlightColor;

    public static void logNullFontOnce() {
        if (NULL_FONT_LOGGED.compareAndSet(false, true)) {
            LOGGER.warn("[SSOptimizer] trying to render non-null text with a null font (subsequent occurrences suppressed)");
        }
    }

    public GlyphProvider resolveProvider(final BitmapFont font, final float requestedFontSize) {
        final int sourceRev = FontGlyphSources.sourceRevision();
        final GlyphProvider base;
        if (this.boundProvider != null
                && this.boundFont == font
                && this.boundFloating == this.floatingGlyphs
                && this.boundSourceRevision == sourceRev
                && !GlDispatch.isRenderThread()) {
            base = this.boundProvider;
        } else {
            base = FontGlyphSources.resolve(font, this.floatingGlyphs);
            if (!GlDispatch.isRenderThread()) {
                this.boundFont = font;
                this.boundProvider = base;
                this.boundFloating = this.floatingGlyphs;
                this.boundSourceRevision = sourceRev;
            }
        }
        if (!this.floatingGlyphs && base instanceof TtfGlyphProvider ttf
                && GlDispatch.isMainRecordingThread() && isAnimated(ttf, requestedFontSize)) {
            return ttf.floatingTextGlyphs();
        }
        return base;
    }

    public boolean matchesCachedLayout(final GlyphProvider provider,
                                       final long epoch,
                                       final int fontSizeBits,
                                       final int flags,
                                       final int shadowOffXBits,
                                       final int shadowOffYBits,
                                       final int copies,
                                       final int shadowScaleBits,
                                       final int shearBits,
                                       final String renderText) {
        if (this.cachedLayout == null
                || this.layoutProvider != provider
                || this.layoutEpoch != epoch
                || this.layoutFontSizeBits != fontSizeBits
                || this.layoutFlags != flags
                || this.layoutShadowOffsetXBits != shadowOffXBits
                || this.layoutShadowOffsetYBits != shadowOffYBits
                || this.layoutShadowCopies != copies
                || this.layoutShadowScaleBits != shadowScaleBits
                || this.layoutShearBits != shearBits) {
            return false;
        }
        if (this.layoutText == renderText) {
            return true;
        }
        if (this.layoutText != null && this.layoutText.equals(renderText)) {
            this.layoutText = renderText;
            return true;
        }
        return false;
    }

    public boolean matchesComplexColoring(final int textRgb,
                                          final int textAlphaBits,
                                          final int highlightRgb,
                                          final int highlightAlphaBits,
                                          final int selectionStart,
                                          final int selectionEnd,
                                          final Color[] wordColors,
                                          final float[] colorAlphas,
                                          final boolean[] charSelectionFlags,
                                          final int[] charWordIndexes) {
        if (this.layoutTextColorRgb != textRgb
                || this.layoutTextAlphaBits != textAlphaBits
                || this.layoutHighlightColorRgb != highlightRgb
                || this.layoutHighlightAlphaBits != highlightAlphaBits
                || this.layoutSelectionStart != selectionStart
                || this.layoutSelectionEnd != selectionEnd) {
            return false;
        }
        final int[] cachedRgbs = this.layoutWordColorRgbs;
        if (wordColors == null) {
            if (cachedRgbs != null) {
                return false;
            }
        } else {
            if (cachedRgbs == null || cachedRgbs.length != wordColors.length) {
                return false;
            }
            for (int i = 0; i < wordColors.length; i++) {
                final Color c = wordColors[i];
                final int rgb = c != null ? c.getRGB() & 0xFFFFFF : 0;
                if (cachedRgbs[i] != rgb) {
                    return false;
                }
            }
        }
        final float[] cachedAlphas = this.layoutColorAlphas;
        if (colorAlphas == null) {
            if (cachedAlphas != null) {
                return false;
            }
        } else {
            if (cachedAlphas == null || cachedAlphas.length != colorAlphas.length) {
                return false;
            }
            for (int i = 0; i < colorAlphas.length; i++) {
                if (Float.floatToRawIntBits(cachedAlphas[i]) != Float.floatToRawIntBits(colorAlphas[i])) {
                    return false;
                }
            }
        }
        return Arrays.equals(this.layoutCharSelectionFlags, charSelectionFlags)
                && Arrays.equals(this.layoutCharWordIndexes, charWordIndexes);
    }

    public void clearCachedLayout() {
        this.cachedLayout = null;
        this.layoutWordColorRgbs = null;
        this.layoutColorAlphas = null;
        this.layoutCharSelectionFlags = null;
        this.layoutCharWordIndexes = null;
    }

    public static int[] extractWordColorRgbs(final Color[] wordColors) {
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

    private boolean isAnimated(final TtfGlyphProvider ttf, final float requestedFontSize) {
        if (ttf != this.observedFont) {
            this.observedFont = ttf;
            this.initialSize = requestedFontSize;
            this.scaleHistory = null;
            return false;
        }
        if (this.scaleHistory == null && this.initialSize == requestedFontSize) {
            return false;
        }
        final long now = System.nanoTime();
        final float inverse = 1f / ttf.nominalFontSize();
        if (this.scaleHistory == null) {
            this.scaleHistory = new AnimatedFontSize();
            this.scaleHistory.observe(this.initialSize * inverse, now);
        }
        return this.scaleHistory.observe(requestedFontSize * inverse, now);
    }

}
