package github.kasuminova.ssoptimizer.mixin.core;

import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.util.math.FastMath;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

@Mixin(targets = GameClassNames.PROTOTYPE_UTILS_DOTTED)
public abstract class UtilsNormalizeAngleMixin {

    @Overwrite(remap = false)
    public static float normalizeAngle(final float angle) {
        return FastMath.normalizeAngle(angle);
    }

}
