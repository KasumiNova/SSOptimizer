package github.kasuminova.ssoptimizer.mixin.render;

import github.kasuminova.ssoptimizer.common.render.contrail.ContrailGroupBoundsBridge;
import github.kasuminova.ssoptimizer.common.render.contrail.ContrailSegmentStore;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.awt.Color;
import java.util.List;

@Mixin(targets = GameClassNames.CONTRAIL_GROUP_DOTTED)
public abstract class ContrailGroupMixin implements ContrailGroupBoundsBridge {

    @SuppressWarnings("rawtypes")
    @Shadow(remap = false)
    private List segments;

    @Unique
    private transient float ssoptimizer$minX;

    @Unique
    private transient float ssoptimizer$minY;

    @Unique
    private transient float ssoptimizer$maxX;

    @Unique
    private transient float ssoptimizer$maxY;

    @Unique
    private transient float ssoptimizer$maxHalfWidth;

    @Unique
    private transient boolean ssoptimizer$boundsValid;

    @Unique
    private transient Color ssoptimizer$cachedColor;

    @Unique
    private transient int ssoptimizer$cachedColorArgb;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void ssoptimizer$replaceLinkedListWithArrayStore(CallbackInfo ci) {
        this.segments = new ContrailSegmentStore();
        this.ssoptimizer$boundsValid = false;
    }

    @Override
    public boolean ssoptimizer$isBoundsValid() {
        return this.ssoptimizer$boundsValid;
    }

    @Override
    public float ssoptimizer$getBoundsMinX() {
        return this.ssoptimizer$minX;
    }

    @Override
    public float ssoptimizer$getBoundsMinY() {
        return this.ssoptimizer$minY;
    }

    @Override
    public float ssoptimizer$getBoundsMaxX() {
        return this.ssoptimizer$maxX;
    }

    @Override
    public float ssoptimizer$getBoundsMaxY() {
        return this.ssoptimizer$maxY;
    }

    @Override
    public float ssoptimizer$getBoundsMaxHalfWidth() {
        return this.ssoptimizer$maxHalfWidth;
    }

    @Override
    public void ssoptimizer$setBounds(float minX, float minY, float maxX, float maxY, float maxHalfWidth) {
        this.ssoptimizer$minX = minX;
        this.ssoptimizer$minY = minY;
        this.ssoptimizer$maxX = maxX;
        this.ssoptimizer$maxY = maxY;
        this.ssoptimizer$maxHalfWidth = maxHalfWidth;
        this.ssoptimizer$boundsValid = true;
    }

    @Override
    public void ssoptimizer$expandBounds(float x, float y, float halfWidth) {
        if (!this.ssoptimizer$boundsValid) {
            return;
        }
        if (!(x == x && y == y && halfWidth == halfWidth)) {
            this.ssoptimizer$boundsValid = false;
            return;
        }
        if (x < this.ssoptimizer$minX) {
            this.ssoptimizer$minX = x;
        } else if (x > this.ssoptimizer$maxX) {
            this.ssoptimizer$maxX = x;
        }
        if (y < this.ssoptimizer$minY) {
            this.ssoptimizer$minY = y;
        } else if (y > this.ssoptimizer$maxY) {
            this.ssoptimizer$maxY = y;
        }
        if (halfWidth > this.ssoptimizer$maxHalfWidth) {
            this.ssoptimizer$maxHalfWidth = halfWidth;
        }
    }

    @Override
    public void ssoptimizer$invalidateBounds() {
        this.ssoptimizer$boundsValid = false;
    }

    @Override
    public int ssoptimizer$packColorArgb(Color color) {
        if (color == this.ssoptimizer$cachedColor) {
            return this.ssoptimizer$cachedColorArgb;
        }
        int argb = (color.getAlpha() << 24) | (color.getRed() << 16) | (color.getGreen() << 8) | color.getBlue();
        this.ssoptimizer$cachedColor = color;
        this.ssoptimizer$cachedColorArgb = argb;
        return argb;
    }
}
