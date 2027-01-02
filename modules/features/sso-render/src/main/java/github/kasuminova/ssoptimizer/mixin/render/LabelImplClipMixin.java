package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapFontRenderer;
import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.ui.LabelImpl;
import com.fs.starfarer.ui.ShowableComponent;
import com.fs.starfarer.ui.UIComponentBase;
import github.kasuminova.ssoptimizer.common.render.ui.LabelClipState;
import github.kasuminova.ssoptimizer.common.render.ui.UiScissorClip;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(value = LabelImpl.class, remap = false)
public abstract class LabelImplClipMixin implements UiScissorClip.LabelClipInfo {

    @Shadow
    private BitmapFontRenderer  fontRenderer;
    @Shadow
    private @Nullable Alignment alignment;

    @Shadow
    private boolean           tooltipVisible;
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
    private transient @Nullable LabelClipState ssoptimizer$clipState;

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
        LabelClipState state = this.ssoptimizer$clipState;
        if (state == null) {
            state = new LabelClipState();
            this.ssoptimizer$clipState = state;
        }
        state.resolveTextSize(renderer, renderText, font, outSize2);
        return true;
    }

    @Override
    public @Nullable Alignment ssoptimizer$alignment() {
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
