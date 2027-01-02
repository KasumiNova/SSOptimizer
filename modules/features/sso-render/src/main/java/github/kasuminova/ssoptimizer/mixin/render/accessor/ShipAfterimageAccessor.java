package github.kasuminova.ssoptimizer.mixin.render.accessor;

import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.awt.Color;

@Mixin(targets = GameClassNames.SHIP_AFTERIMAGE_DOTTED, remap = false)
public interface ShipAfterimageAccessor {

    @Accessor("location")
    Vector2f ssoptimizer$getLocation();

    @Accessor("jitterAmount")
    float ssoptimizer$getJitterAmount();

    @Accessor("additiveBlend")
    boolean ssoptimizer$isAdditiveBlend();

    @Accessor("tintWithAverageColor")
    boolean ssoptimizer$isTintWithAverageColor();

    @Accessor("renderLayer")
    boolean ssoptimizer$isRenderLayer();

    @Accessor("color")
    Color ssoptimizer$getColor();

}
