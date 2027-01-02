package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.combat.entities.Ship;
import github.kasuminova.ssoptimizer.common.combat.CombatNaNGuard;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 原版 {@code WeaponFireControlHelper.computeIdealFiringAngle} 以 {@code ship.getFacing()} 为起点
 * 按步长 {@code 10.0F} 累加到 {@code facing + 360.0F}；当朝向为无穷或绝对值超过 {@code 2^28} 时会死循环。
 */
@Mixin(targets = GameClassNames.WEAPON_FIRE_CONTROL_HELPER_DOTTED, remap = false)
public abstract class WeaponFireControlFacingGuardMixin {

    @Shadow
    private Ship ship;

    @Inject(method = "computeIdealFiringAngle(FF)F", at = @At("HEAD"))
    private void ssoptimizer$sanitizeShipFacing(final float targetRadius, final float attackRange,
                                                final CallbackInfoReturnable<Float> cir) {
        if (ship != null) {
            CombatNaNGuard.sanitizeShipFacing(ship);
        }
    }

}
