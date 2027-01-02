package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.combat.ai.AI;
import com.fs.starfarer.combat.entities.Ship;
import github.kasuminova.ssoptimizer.common.combat.CombatNaNGuard;
import github.kasuminova.ssoptimizer.common.combat.ai.ShipAiWrapperOwnerAccess;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = GameClassNames.BASE_ENTITY_DOTTED, remap = false)
public abstract class BaseEntityNaNGuardMixin {

    @Inject(method = "setHitpoints", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$nanHitpointsGuard(final float value, final CallbackInfo ci) {
        if (CombatNaNGuard.shouldRejectHitpoints(value, this)) {
            ci.cancel();
        }
    }

    @Inject(method = "setFacing(F)V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$nanFacingGuard(final float value, final CallbackInfo ci) {
        if (CombatNaNGuard.shouldRejectFacing(value, this)) {
            ci.cancel();
        }
    }

    @Inject(method = "setAngularVelocity(F)V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$nanAngularVelocityGuard(final float value, final CallbackInfo ci) {
        if (CombatNaNGuard.shouldRejectAngularVelocity(value, this)) {
            ci.cancel();
        }
    }

    @Inject(method = "setAI(Lcom/fs/starfarer/combat/ai/AI;)V", at = @At("HEAD"))
    private void ssoptimizer$bindShipAiWrapperOwner(final AI ai, final CallbackInfo ci) {
        if ((Object) this instanceof Ship ship && ai instanceof ShipAiWrapperOwnerAccess wrapper) {
            wrapper.ssoptimizer$setOwnerShip(ship);
        }
    }

}
