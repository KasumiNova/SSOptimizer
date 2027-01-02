package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.loading.specs.WeaponSlot;
import com.fs.starfarer.renderers.fx.HitGlowEmitter;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = GameClassNames.FIGHTER_BAY_DOTTED, remap = false)
public interface FighterBayAccessor {

    @Accessor("ship")
    Ship ssoptimizer$getShip();

    @Accessor("slot")
    WeaponSlot ssoptimizer$getSlot();

    @Accessor("hitGlowEmitter")
    HitGlowEmitter ssoptimizer$getHitGlowEmitter();

    @Accessor("launchPointIndex")
    int ssoptimizer$getLaunchPointIndex();

}
