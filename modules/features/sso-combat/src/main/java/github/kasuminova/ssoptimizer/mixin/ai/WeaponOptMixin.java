package github.kasuminova.ssoptimizer.mixin.ai;

import github.kasuminova.ssoptimizer.common.combat.ai.AiPhaseCacheEpoch;
import github.kasuminova.ssoptimizer.common.combat.ai.AutofireBatchRunner;
import github.kasuminova.ssoptimizer.common.combat.ai.AutofireSlotHolder;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(
        targets = {
                "com.fs.starfarer.combat.entities.ship.BeamWeapon",
                "com.fs.starfarer.combat.entities.ship.MissileWeapon",
                "com.fs.starfarer.combat.entities.ship.PlasmaWeapon"
        }
)
public abstract class WeaponOptMixin implements AutofireSlotHolder {

    @Unique
    private volatile AutofireBatchRunner.@Nullable DecisionSlot ssoptimizer$autofireSlot;

    @Unique
    private float ssoptimizer$cachedRange;

    @Unique
    private volatile long ssoptimizer$cachedRangeEpoch;

    @Override
    public AutofireBatchRunner.@Nullable DecisionSlot ssoptimizer$getAutofireSlot() {
        return ssoptimizer$autofireSlot;
    }

    @Override
    public AutofireBatchRunner.DecisionSlot ssoptimizer$getOrCreateAutofireSlot() {
        AutofireBatchRunner.DecisionSlot slot = ssoptimizer$autofireSlot;
        if (slot == null) {
            slot = new AutofireBatchRunner.DecisionSlot();
            ssoptimizer$autofireSlot = slot;
        }
        return slot;
    }

    @Inject(method = "getRange()F", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$getCachedRange(final CallbackInfoReturnable<Float> cir) {
        final long epoch = AiPhaseCacheEpoch.currentEpochIfActive();
        if (epoch != 0L && this.ssoptimizer$cachedRangeEpoch == epoch) {
            cir.setReturnValue(this.ssoptimizer$cachedRange);
        }
    }

    @Inject(method = "getRange()F", at = @At("RETURN"), remap = false)
    private void ssoptimizer$storeCachedRange(final CallbackInfoReturnable<Float> cir) {
        final long epoch = AiPhaseCacheEpoch.currentEpochIfActive();
        if (epoch != 0L) {
            this.ssoptimizer$cachedRange = cir.getReturnValueF();
            this.ssoptimizer$cachedRangeEpoch = epoch;
        }
    }

}
