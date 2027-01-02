package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.graphics.Sprite;
import com.fs.starfarer.renderers.damage.EmpArcRenderer;
import com.fs.starfarer.renderers.damage.Flicker;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = GameClassNames.EMP_ARC_RENDERER_DOTTED)
public interface EmpArcRendererAccessor {

    @Accessor(value = "target", remap = false)
    EmpArcRenderer.EmpArcTarget ssoptimizer$getTarget();

    @Accessor(value = "baseSprite", remap = false)
    Sprite ssoptimizer$getBaseSprite();

    @Accessor(value = "arcSprite", remap = false)
    Sprite ssoptimizer$getArcSprite();

    @Accessor(value = "flicker", remap = false)
    Flicker ssoptimizer$getFlicker();

    @Accessor(value = "isLarge", remap = false)
    boolean ssoptimizer$isLarge();

}
