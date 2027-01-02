package github.kasuminova.ssoptimizer.mixin.render.accessor;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.awt.Color;

@Mixin(targets = "com.fs.graphics.Sprite")
public interface SpriteUvAccessor {

    @Accessor(value = "texX", remap = false)
    float ssoptimizer$getTexX();

    @Accessor(value = "texY", remap = false)
    float ssoptimizer$getTexY();

    @Accessor(value = "texWidth", remap = false)
    float ssoptimizer$getTexWidth();

    @Accessor(value = "texHeight", remap = false)
    float ssoptimizer$getTexHeight();

    @Accessor(value = "width", remap = false)
    float ssoptimizer$getWidth();

    @Accessor(value = "height", remap = false)
    float ssoptimizer$getHeight();

    @Accessor(value = "centerX", remap = false)
    float ssoptimizer$getCenterX();

    @Accessor(value = "centerY", remap = false)
    float ssoptimizer$getCenterY();

    @Accessor(value = "offsetX", remap = false)
    int ssoptimizer$getOffsetX();

    @Accessor(value = "offsetY", remap = false)
    int ssoptimizer$getOffsetY();

    @Accessor(value = "angle", remap = false)
    float ssoptimizer$getAngle();

    @Accessor(value = "color", remap = false)
    Color ssoptimizer$getColor();

    @Accessor(value = "alphaMult", remap = false)
    float ssoptimizer$getAlphaMult();

    @Accessor(value = "blendSrc", remap = false)
    int ssoptimizer$getBlendSrc();

    @Accessor(value = "blendDest", remap = false)
    int ssoptimizer$getBlendDest();

    @Accessor(value = "texClamp", remap = false)
    boolean ssoptimizer$isTexClamp();

}
