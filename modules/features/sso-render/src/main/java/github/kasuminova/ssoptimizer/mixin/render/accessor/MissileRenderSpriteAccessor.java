package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.graphics.Sprite;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = GameClassNames.MISSILE_RENDER_SPRITE_DOTTED, remap = false)
public interface MissileRenderSpriteAccessor {

    @Accessor("sprite")
    Sprite ssoptimizer$getSprite();

    @Accessor("brightness")
    float ssoptimizer$getBrightness();

    @Accessor("brightness")
    void ssoptimizer$setBrightness(float value);

}
