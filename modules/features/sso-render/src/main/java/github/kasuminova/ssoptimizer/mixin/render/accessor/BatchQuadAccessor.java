package github.kasuminova.ssoptimizer.mixin.render.accessor;

import github.kasuminova.ssoptimizer.common.render.decal.DecalMixinTargets;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.awt.Color;

@Mixin(targets = DecalMixinTargets.BATCH_QUAD_DOTTED)
public interface BatchQuadAccessor {

    @Accessor(value = "width", remap = false)
    float ssoptimizer$getWidth();

    @Accessor(value = "height", remap = false)
    float ssoptimizer$getHeight();

    @Accessor(value = "centerX", remap = false)
    float ssoptimizer$getCenterX();

    @Accessor(value = "centerY", remap = false)
    float ssoptimizer$getCenterY();

    @Accessor(value = "rotation", remap = false)
    float ssoptimizer$getRotation();

    @Accessor(value = "u", remap = false)
    float ssoptimizer$getU();

    @Accessor(value = "v", remap = false)
    float ssoptimizer$getV();

    @Accessor(value = "uWidth", remap = false)
    float ssoptimizer$getUWidth();

    @Accessor(value = "vHeight", remap = false)
    float ssoptimizer$getVHeight();

    @Accessor(value = "color", remap = false)
    Color ssoptimizer$getColor();

    @Accessor(value = "alpha", remap = false)
    float ssoptimizer$getAlpha();

}
