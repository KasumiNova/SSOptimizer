package github.kasuminova.ssoptimizer.common.render.ui;

import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapFontRenderer;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import org.jspecify.annotations.Nullable;

public final class LabelClipState {

    private boolean textBoundsValid;
    private int     cachedFontSizeBits;
    private float   cachedTextWidth;
    private float   cachedTextHeight;

    private @Nullable String        cachedRenderText;
    private @Nullable BitmapFont    cachedFont;
    private @Nullable SsoConfigData cachedConfig;

    public void resolveTextSize(final BitmapFontRenderer renderer,
                                final String renderText,
                                final BitmapFont font,
                                final float[] outSize2) {
        final int fontSizeBits = Float.floatToRawIntBits(renderer.getFontSize());
        final SsoConfigData config = SsoConfig.current();
        if (!this.textBoundsValid
                || this.cachedFont != font
                || this.cachedFontSizeBits != fontSizeBits
                || this.cachedConfig != config
                || !renderText.equals(this.cachedRenderText)) {
            this.cachedTextWidth = Math.max(0.0f, renderer.getTextWidth(renderText));
            this.cachedTextHeight = Math.max(0.0f, renderer.getTextHeight(renderText));
            this.cachedRenderText = renderText;
            this.cachedFont = font;
            this.cachedFontSizeBits = fontSizeBits;
            this.cachedConfig = config;
            this.textBoundsValid = true;
        }
        outSize2[0] = this.cachedTextWidth;
        outSize2[1] = this.cachedTextHeight;
    }

}
