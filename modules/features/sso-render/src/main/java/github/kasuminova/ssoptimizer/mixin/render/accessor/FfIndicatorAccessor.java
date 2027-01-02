package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.graphics.util.Fader;
import com.fs.starfarer.renderers.FfIndicator;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.awt.Color;

@Mixin(targets = GameClassNames.FF_INDICATOR_DOTTED)
public interface FfIndicatorAccessor {

    @Accessor(value = "fader", remap = false)
    Fader ssoptimizer$getFader();

    @Accessor(value = "color", remap = false)
    Color ssoptimizer$getColor();

    @Accessor(value = "status", remap = false)
    FfIndicator.Status ssoptimizer$getStatus();

    @Accessor(value = "x", remap = false)
    float ssoptimizer$getX();

    @Accessor(value = "y", remap = false)
    float ssoptimizer$getY();

    @Accessor(value = "blendSrcFunc", remap = false)
    int ssoptimizer$getBlendSrcFunc();

    @Accessor(value = "blendDstFunc", remap = false)
    int ssoptimizer$getBlendDstFunc();

}
