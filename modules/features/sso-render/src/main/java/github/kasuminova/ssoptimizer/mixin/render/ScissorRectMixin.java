package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.starfarer.util.ScissorStack;
import github.kasuminova.ssoptimizer.common.render.ui.UiScissorClip;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(value = ScissorStack.ScissorRect.class, remap = false)
public abstract class ScissorRectMixin implements UiScissorClip.UiClipBounds {

    @Unique
    private boolean ssoptimizer$hasUiBounds;
    @Unique
    private float   ssoptimizer$uiX;
    @Unique
    private float   ssoptimizer$uiY;
    @Unique
    private float   ssoptimizer$uiRight;
    @Unique
    private float   ssoptimizer$uiBottom;

    @Override
    public void ssoptimizer$setUiBounds(final float x, final float y, final float right, final float bottom) {
        this.ssoptimizer$uiX = x;
        this.ssoptimizer$uiY = y;
        this.ssoptimizer$uiRight = right;
        this.ssoptimizer$uiBottom = bottom;
        this.ssoptimizer$hasUiBounds = true;
    }

    @Override
    public boolean ssoptimizer$hasUiBounds() {
        return ssoptimizer$hasUiBounds;
    }

    @Override
    public float ssoptimizer$uiX() {
        return ssoptimizer$uiX;
    }

    @Override
    public float ssoptimizer$uiY() {
        return ssoptimizer$uiY;
    }

    @Override
    public float ssoptimizer$uiRight() {
        return ssoptimizer$uiRight;
    }

    @Override
    public float ssoptimizer$uiBottom() {
        return ssoptimizer$uiBottom;
    }

}
