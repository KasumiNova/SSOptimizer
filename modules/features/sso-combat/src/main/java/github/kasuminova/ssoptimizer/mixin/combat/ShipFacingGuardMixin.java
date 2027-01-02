package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.combat.entities.BaseEntity;
import github.kasuminova.ssoptimizer.common.combat.CombatNaNGuard;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 原版 {@code Ship.setFacing} 对正角度用 {@code while} 减法循环、对负角度仅加一次 360，
 * 遇到无穷或超大角速度积分结果会直接死循环或将极大负数写入朝向字段。
 */
@Mixin(targets = GameClassNames.SHIP_DOTTED, remap = false)
public abstract class ShipFacingGuardMixin extends BaseEntity {

    @Inject(method = "setFacing(F)V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$guardAndNormalizeFacing(final float value, final CallbackInfo ci) {
        if (CombatNaNGuard.shouldRejectFacing(value, this)) {
            ci.cancel();
            return;
        }
        if (value < 0.0F || value >= 360.0F) {
            super.setFacing(CombatNaNGuard.normalizeFacing(value, this));
            ci.cancel();
        }
    }

}
