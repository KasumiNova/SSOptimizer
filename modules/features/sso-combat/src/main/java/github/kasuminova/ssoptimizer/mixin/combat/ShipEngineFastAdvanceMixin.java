package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.combat.entities.Engine;
import com.fs.starfarer.combat.entities.Engine.EngineState;
import com.fs.starfarer.combat.entities.ship.ComponentHealthTracker;
import com.fs.starfarer.combat.entities.ship.ShipEngineController;
import com.fs.starfarer.combat.entities.ship.ShipEngineController.EngineOwner;
import com.fs.starfarer.loading.specs.EngineSlot;
import github.kasuminova.ssoptimizer.common.combat.engine.ComponentHealthFastBridge;
import github.kasuminova.ssoptimizer.common.combat.engine.EngineFastBridge;
import github.kasuminova.ssoptimizer.common.combat.engine.ShipEngineFastBridge;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = GameClassNames.SHIP_ENGINE_DOTTED, remap = false)
public abstract class ShipEngineFastAdvanceMixin implements ShipEngineFastBridge {

    @Shadow
    private EngineSlot engineSlot;

    @Shadow
    private ComponentHealthTracker healthTracker;

    @Shadow
    private EngineOwner engineOwner;

    @Shadow
    private ShipEngineController controller;

    @Shadow
    private boolean engineActive;

    @Unique
    private transient Engine ssoptimizer$cachedEngineGlow;

    @Unique
    private transient EngineState ssoptimizer$cachedEngineState;

    @Unique
    private transient int ssoptimizer$cachedEngineStatesVersion = -1;

    @Unique
    private EngineState ssoptimizer$getCachedEngineState() {
        final Engine glow = this.controller.getEngineGlow();
        final EngineFastBridge bridge = (EngineFastBridge) (Object) glow;
        final int version = bridge.ssoptimizer$getEngineStatesVersion();
        if (this.ssoptimizer$cachedEngineGlow == glow
                && this.ssoptimizer$cachedEngineState != null
                && this.ssoptimizer$cachedEngineStatesVersion == version) {
            return this.ssoptimizer$cachedEngineState;
        }
        final EngineState state = bridge.ssoptimizer$getStateFast(this.engineSlot);
        this.ssoptimizer$cachedEngineGlow = glow;
        this.ssoptimizer$cachedEngineState = state;
        this.ssoptimizer$cachedEngineStatesVersion = bridge.ssoptimizer$getEngineStatesVersion();
        return state;
    }

    @Override
    public boolean ssoptimizer$isDisabledFast() {
        return ((ComponentHealthFastBridge) (Object) this.healthTracker).ssoptimizer$isDisabledFast();
    }

    @Override
    public boolean ssoptimizer$isMalfunctionedFast() {
        return this.healthTracker.isMalfunctioned();
    }

    @Override
    public boolean ssoptimizer$isPermanentlyDisabledFast() {
        return this.healthTracker.isPermanentlyDisabled();
    }

    @Inject(method = "advance(F)V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$fastAdvance(final float amount, final CallbackInfo ci) {
        final ComponentHealthFastBridge healthBridge = (ComponentHealthFastBridge) (Object) this.healthTracker;
        final ShipEngineController ctrl = this.controller;
        final boolean flamingOut = ctrl.isFlamingOut();
        if (!healthBridge.ssoptimizer$tryAdvancePristine(amount, flamingOut)) {
            this.healthTracker.advance(amount, !this.engineOwner.isHulk() && !flamingOut, flamingOut);
        }
        final boolean disabled = healthBridge.ssoptimizer$isDisabledFast();
        if (disabled) {
            if (this.engineActive) {
                this.engineActive = false;
                ctrl.getEngineGlow().emitHitParticles(this.engineSlot);
            }
        } else {
            if (!this.engineActive || this.ssoptimizer$getCachedEngineState().flameLevel == 0.0f) {
                this.engineActive = true;
                ctrl.getEngineGlow().resetGlow(this.engineSlot);
            }
        }
        ci.cancel();
    }

    @Inject(method = "isActive()Z", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$fastIsActive(final CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(this.ssoptimizer$getCachedEngineState().flameLevel > 0.0f);
    }
}
