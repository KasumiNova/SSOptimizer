package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.graphics.Sprite;
import com.fs.starfarer.renderers.damage.Flicker;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = GameClassNames.HIT_GLOW_EMITTER_DOTTED, remap = false)
public interface HitGlowEmitterAccessor {

    @Accessor("glowSprite")
    Sprite ssoptimizer$getGlowSprite();

    @Accessor("smallGlowSprite")
    Sprite ssoptimizer$getSmallGlowSprite();

    @Accessor("flicker")
    Flicker ssoptimizer$getFlicker();

}
