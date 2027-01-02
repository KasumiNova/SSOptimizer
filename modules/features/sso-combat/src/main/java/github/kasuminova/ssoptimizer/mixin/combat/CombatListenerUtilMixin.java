package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.combat.listeners.WeaponBaseRangeModifier;
import com.fs.starfarer.api.combat.listeners.WeaponRangeModifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * 舰船未注册任何射程修正监听器时直接返回默认值，消除 {@code CombatListenerUtil} 每次调用分配的临时 {@code ArrayList}。
 */
@Mixin(targets = "com.fs.starfarer.api.combat.listeners.CombatListenerUtil", remap = false)
public abstract class CombatListenerUtilMixin {

    @Inject(method = "getWeaponRangePercentMod", at = @At("HEAD"), cancellable = true)
    private static void ssoptimizer$fastRangePercent(final ShipAPI ship,
                                                     final WeaponAPI weapon,
                                                     final CallbackInfoReturnable<Float> cir) {
        if (ssoptimizer$hasNoListeners(ship, WeaponRangeModifier.class)) {
            cir.setReturnValue(0.0f);
        }
    }

    @Inject(method = "getWeaponRangeMultMod", at = @At("HEAD"), cancellable = true)
    private static void ssoptimizer$fastRangeMult(final ShipAPI ship,
                                                  final WeaponAPI weapon,
                                                  final CallbackInfoReturnable<Float> cir) {
        if (ssoptimizer$hasNoListeners(ship, WeaponRangeModifier.class)) {
            cir.setReturnValue(1.0f);
        }
    }

    @Inject(method = "getWeaponRangeFlatMod", at = @At("HEAD"), cancellable = true)
    private static void ssoptimizer$fastRangeFlat(final ShipAPI ship,
                                                  final WeaponAPI weapon,
                                                  final CallbackInfoReturnable<Float> cir) {
        if (ssoptimizer$hasNoListeners(ship, WeaponRangeModifier.class)) {
            cir.setReturnValue(0.0f);
        }
    }

    @Inject(method = "getWeaponBaseRangePercentMod", at = @At("HEAD"), cancellable = true)
    private static void ssoptimizer$fastBaseRangePercent(final ShipAPI ship,
                                                         final WeaponAPI weapon,
                                                         final CallbackInfoReturnable<Float> cir) {
        if (ssoptimizer$hasNoListeners(ship, WeaponBaseRangeModifier.class)) {
            cir.setReturnValue(0.0f);
        }
    }

    @Inject(method = "getWeaponBaseRangeMultMod", at = @At("HEAD"), cancellable = true)
    private static void ssoptimizer$fastBaseRangeMult(final ShipAPI ship,
                                                      final WeaponAPI weapon,
                                                      final CallbackInfoReturnable<Float> cir) {
        if (ssoptimizer$hasNoListeners(ship, WeaponBaseRangeModifier.class)) {
            cir.setReturnValue(1.0f);
        }
    }

    @Inject(method = "getWeaponBaseRangeFlatMod", at = @At("HEAD"), cancellable = true)
    private static void ssoptimizer$fastBaseRangeFlat(final ShipAPI ship,
                                                      final WeaponAPI weapon,
                                                      final CallbackInfoReturnable<Float> cir) {
        if (ssoptimizer$hasNoListeners(ship, WeaponBaseRangeModifier.class)) {
            cir.setReturnValue(0.0f);
        }
    }

    private static boolean ssoptimizer$hasNoListeners(final ShipAPI ship, final Class<?> listenerClass) {
        if (ship == null || ship.getListenerManager() == null) {
            return true;
        }
        final List<?> listeners = ship.getListeners(listenerClass);
        return listeners == null || listeners.isEmpty();
    }

}
