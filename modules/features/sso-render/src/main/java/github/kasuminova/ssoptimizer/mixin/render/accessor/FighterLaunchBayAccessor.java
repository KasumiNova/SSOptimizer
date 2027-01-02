package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.loading.specs.WeaponSlot;
import com.fs.starfarer.renderers.fx.HitGlowEmitter;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = GameClassNames.FIGHTER_LAUNCH_BAY_DOTTED, remap = false)
public interface FighterLaunchBayAccessor {

    @Accessor("ship")
    Ship ssoptimizer$getShip();

    @Accessor("weaponSlot")
    WeaponSlot ssoptimizer$getWeaponSlot();

    @Accessor("isFakeSlot")
    boolean ssoptimizer$isFakeSlot();

    @Accessor("launchGlowEmitter")
    HitGlowEmitter ssoptimizer$getLaunchGlowEmitter();

    @Accessor("currLaunchPointIndex")
    int ssoptimizer$getCurrLaunchPointIndex();

}
