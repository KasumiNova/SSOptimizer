package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.starfarer.renderers.damage.DamageRegion;
import github.kasuminova.ssoptimizer.common.render.decal.DamageRegionState;
import github.kasuminova.ssoptimizer.common.render.decal.DecalMath;
import github.kasuminova.ssoptimizer.common.render.decal.DecalMixinTargets;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = DecalMixinTargets.DAMAGE_REGION_DOTTED)
public abstract class DamageRegionMixin implements DamageRegionState {

    @Shadow(remap = false)
    private float intensity;

    @Shadow(remap = false)
    private float charge;

    @Shadow(remap = false)
    private boolean isFlashing;

    @Unique
    private int ssoptimizer$rngState;

    @Unique
    private float ssoptimizer$cooldown = -1.0f;

    @Unique
    private float ssoptimizer$lastThreshold;

    @Unique
    private float ssoptimizer$lastFactor = Float.NaN;

    @Overwrite(remap = false)
    public void advance(final float dt, final float factor) {
        if (dt <= 0.0f) {
            return;
        }
        if (DecalMath.canFastAdvanceDamageRegion(factor, this.ssoptimizer$lastFactor, this.ssoptimizer$cooldown, dt)) {
            this.ssoptimizer$cooldown -= dt;
            this.intensity = DecalMath.decayDamageRegionIntensity(this.intensity, dt);
            this.isFlashing = false;
            return;
        }
        final float threshold = DecalMath.damageRegionThreshold(factor);
        float remaining = this.ssoptimizer$cooldown;
        if (remaining < 0.0f) {
            int state = this.ssoptimizer$rngState;
            if (state == 0) {
                state = DecalMath.initialSeed(this);
            }
            state = DecalMath.xorshift32(state);
            this.ssoptimizer$rngState = state;
            remaining = DecalMath.sampleGeometricCooldown(state, threshold);
            this.ssoptimizer$lastThreshold = threshold;
            this.ssoptimizer$lastFactor = factor;
        } else if (this.ssoptimizer$lastThreshold > 0.0f) {
            if (Math.abs(threshold - this.ssoptimizer$lastThreshold) > 0.005f) {
                remaining *= threshold / this.ssoptimizer$lastThreshold;
                this.ssoptimizer$lastThreshold = threshold;
            }
            this.ssoptimizer$lastFactor = factor;
        }

        remaining -= dt;
        if (remaining <= 0.0f) {
            int state = DecalMath.xorshift32(this.ssoptimizer$rngState);
            final float uIntensity = DecalMath.unitFloat(state);
            state = DecalMath.xorshift32(state);
            this.ssoptimizer$rngState = state;

            float nextIntensity = this.intensity + 100.0f + 155.0f * uIntensity * (1.0f - factor);
            if (nextIntensity >= 255.0f) {
                nextIntensity = 255.0f;
            }
            this.intensity = nextIntensity;
            this.isFlashing = true;
            this.ssoptimizer$cooldown = DecalMath.sampleGeometricCooldown(state, threshold);
            return;
        }

        this.ssoptimizer$cooldown = remaining;
        this.intensity = DecalMath.decayDamageRegionIntensity(this.intensity, dt);
        this.isFlashing = false;
    }

    @Override
    public float ssoptimizer$fastAdvance(final float dt, final float factor) {
        if (!DecalMath.canFastAdvanceDamageRegion(
                factor, this.ssoptimizer$lastFactor, this.ssoptimizer$cooldown, dt)) {
            return -1.0f;
        }
        this.ssoptimizer$cooldown -= dt;
        final float next = DecalMath.decayDamageRegionIntensity(this.intensity, dt);
        this.intensity = next;
        this.isFlashing = false;
        return next > 0.0f ? next : 0.0f;
    }

    @Override
    public void ssoptimizer$fastForwardOffscreen(final float totalDt) {
        if (totalDt <= 0.0f) {
            return;
        }
        this.intensity = DecalMath.advanceOffscreenIntensity(this.intensity, totalDt);
        this.isFlashing = false;
        if (this.ssoptimizer$cooldown >= 0.0f) {
            final float next = this.ssoptimizer$cooldown - totalDt;
            this.ssoptimizer$cooldown = next > 0.0f ? next : -1.0f;
        }
    }

    @Override
    public void ssoptimizer$reseedForClone() {
        this.ssoptimizer$rngState = DecalMath.initialSeed(this);
        this.ssoptimizer$cooldown = -1.0f;
        this.ssoptimizer$lastThreshold = 0.0f;
        this.ssoptimizer$lastFactor = Float.NaN;
    }

    @Inject(
            method = "method_19543()Lcom/fs/starfarer/renderers/damage/DamageRegion;",
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$onCloned(final CallbackInfoReturnable<DamageRegion> cir) {
        final DamageRegion cloned = cir.getReturnValue();
        if (cloned != null) {
            ((DamageRegionState) cloned).ssoptimizer$reseedForClone();
        }
    }

}
