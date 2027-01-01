package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapFontRenderer;
import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.ui.LabelImpl;
import com.fs.starfarer.ui.ShowableComponent;
import com.fs.starfarer.ui.UIComponentBase;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.render.ui.UiScissorClip;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(value = LabelImpl.class, remap = false)
public abstract class LabelImplClipMixin implements UiScissorClip.LabelClipInfo {
    @Shadow
    private BitmapFontRenderer fontRenderer;
    @Shadow
    private Alignment alignment;
    @Shadow
    private boolean tooltipVisible;
    @Shadow
    private ShowableComponent tooltipComponent;
    @Shadow
    private float bgExtraLeft;
    @Shadow
    private float bgExtraRight;
    @Shadow
    private float popOffsetX;
    @Shadow
    private float popOffsetY;

    @Unique
    private boolean ssoptimizer$textBoundsValid;
    @Unique
    private String ssoptimizer$cachedRenderText;
    @Unique
    private BitmapFont ssoptimizer$cachedFont;
    @Unique
    private int ssoptimizer$cachedFontSizeBits;
    @Unique
    private SsoConfigData ssoptimizer$cachedConfig;
    @Unique
    private float ssoptimizer$cachedTextWidth;
    @Unique
    private float ssoptimizer$cachedTextHeight;

    @Override
    public boolean ssoptimizer$hasActiveTooltip() {
        if (tooltipVisible) {
            return true;
        }
        return tooltipComponent instanceof UIComponentBase base
                && base.getFader().getBrightness() > 0.0f;
    }

    @Override
    public boolean ssoptimizer$resolveTextSize(final float[] outSize2) {
        final BitmapFontRenderer renderer = this.fontRenderer;
        if (renderer == null) {
            return false;
        }
        final String renderText = renderer.getRenderText();
        if (renderText == null || renderText.isEmpty()) {
            outSize2[0] = 0.0f;
            outSize2[1] = 0.0f;
            return true;
        }
        final BitmapFont font = renderer.getFont();
        if (font == null) {
            return false;
        }
        final int fontSizeBits = Float.floatToRawIntBits(renderer.getFontSize());
        final SsoConfigData config = SsoConfig.current();
        if (!this.ssoptimizer$textBoundsValid
                || this.ssoptimizer$cachedFont != font
                || this.ssoptimizer$cachedFontSizeBits != fontSizeBits
                || this.ssoptimizer$cachedConfig != config
                || !renderText.equals(this.ssoptimizer$cachedRenderText)) {
            this.ssoptimizer$cachedTextWidth = Math.max(0.0f, renderer.getTextWidth(renderText));
            this.ssoptimizer$cachedTextHeight = Math.max(0.0f, renderer.getTextHeight(renderText));
            this.ssoptimizer$cachedRenderText = renderText;
            this.ssoptimizer$cachedFont = font;
            this.ssoptimizer$cachedFontSizeBits = fontSizeBits;
            this.ssoptimizer$cachedConfig = config;
            this.ssoptimizer$textBoundsValid = true;
        }
        outSize2[0] = this.ssoptimizer$cachedTextWidth;
        outSize2[1] = this.ssoptimizer$cachedTextHeight;
        return true;
    }

    @Override
    public Alignment ssoptimizer$alignment() {
        return alignment;
    }

    @Override
    public float ssoptimizer$bgExtraLeft() {
        return bgExtraLeft;
    }

    @Override
    public float ssoptimizer$bgExtraRight() {
        return bgExtraRight;
    }

    @Override
    public float ssoptimizer$popOffsetX() {
        return popOffsetX;
    }

    @Override
    public float ssoptimizer$popOffsetY() {
        return popOffsetY;
    }
}
