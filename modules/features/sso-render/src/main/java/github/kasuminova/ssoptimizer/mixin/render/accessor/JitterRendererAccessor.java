package github.kasuminova.ssoptimizer.mixin.render.accessor;

import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = GameClassNames.JITTER_RENDERER_DOTTED)
public interface JitterRendererAccessor {

    @Accessor(value = "seed", remap = false)
    long ssoptimizer$getSeed();

    @Accessor(value = "circular", remap = false)
    boolean ssoptimizer$isCircular();

    @Accessor(value = "jitterDirection", remap = false)
    Vector2f ssoptimizer$getJitterDirection();

    @Accessor(value = "jitterLength", remap = false)
    float ssoptimizer$getJitterLength();

}
