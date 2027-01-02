package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.graphics.Sprite;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.awt.Color;

@Mixin(targets = GameClassNames.SHINE_RENDERER_DOTTED)
public interface ShineRendererAccessor {

    @Accessor(value = "glowSprite", remap = false)
    Sprite ssoptimizer$getGlowSprite();

    @Accessor(value = "size", remap = false)
    float ssoptimizer$getSize();

    @Accessor(value = "coreSize", remap = false)
    float ssoptimizer$getCoreSize();

    @Accessor(value = "color", remap = false)
    Color ssoptimizer$getColor();

    @Accessor(value = "alphaMult", remap = false)
    float ssoptimizer$getAlphaMult();

}
