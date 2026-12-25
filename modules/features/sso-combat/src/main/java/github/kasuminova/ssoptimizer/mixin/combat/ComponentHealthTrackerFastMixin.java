package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.combat.entities.ship.ComponentHealthTracker;
import com.fs.starfarer.util.IntervalTracker;
import github.kasuminova.ssoptimizer.common.combat.engine.ComponentHealthFastBridge;
import github.kasuminova.ssoptimizer.common.combat.engine.IntervalTrackerFastBridge;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = GameClassNames.COMPONENT_HEALTH_TRACKER_DOTTED, remap = false)
public abstract class ComponentHealthTrackerFastMixin implements ComponentHealthFastBridge {

    @Shadow
    private float maxHitpoints;

    @Shadow
    private float hitpoints;

    @Shadow
    private float repairRate;

    @Shadow
    private ComponentHealthTracker.ComponentStatus state;

    @Shadow
    private float timeSinceLastHit;

    @Shadow
    private IntervalTracker damageCheckInterval;

    @Shadow
    private boolean permanentlyDisabled;

    @Shadow
    protected boolean forceDisabled;

    @Override
    public boolean ssoptimizer$isDisabledFast() {
        return this.forceDisabled || this.state == ComponentHealthTracker.ComponentStatus.DISABLED;
    }

    @Override
    public boolean ssoptimizer$tryAdvancePristine(final float amount, final boolean forceDisable) {
        if (forceDisable) {
            return false;
        }
        if (this.permanentlyDisabled) {
            if (this.state != ComponentHealthTracker.ComponentStatus.DISABLED || this.hitpoints > 0.0f) {
                return false;
            }
            if (((IntervalTrackerFastBridge) (Object) this.damageCheckInterval).ssoptimizer$tryAdvanceWithinInterval(amount)) {
                this.timeSinceLastHit += amount;
                return true;
            }
            return false;
        }
        if (this.hitpoints < this.maxHitpoints || this.repairRate <= 0.0f || this.hitpoints <= 0.0f) {
            return false;
        }
        if (((IntervalTrackerFastBridge) (Object) this.damageCheckInterval).ssoptimizer$tryAdvanceWithinInterval(amount)) {
            this.timeSinceLastHit += amount;
            return true;
        }
        return false;
    }

    @Inject(method = "advance(FZZ)V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$fastAdvancePristine(
            final float amount, final boolean canRepair, final boolean forceDisable, final CallbackInfo ci) {
        if (this.ssoptimizer$tryAdvancePristine(amount, forceDisable)) {
            ci.cancel();
        }
    }
}
