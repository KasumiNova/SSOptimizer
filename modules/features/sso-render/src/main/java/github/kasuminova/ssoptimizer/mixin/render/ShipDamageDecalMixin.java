package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.SpriteBatch;
import com.fs.starfarer.renderers.damage.DamageRegion;
import com.fs.starfarer.renderers.damage.ShipDamageDecal;
import github.kasuminova.ssoptimizer.common.render.decal.DamageRegionState;
import github.kasuminova.ssoptimizer.common.render.decal.DecalMath;
import github.kasuminova.ssoptimizer.common.render.decal.DecalMixinTargets;
import github.kasuminova.ssoptimizer.common.render.decal.ShipDamageDecalState;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.awt.Color;

@Mixin(targets = DecalMixinTargets.SHIP_DAMAGE_DECAL_DOTTED)
public abstract class ShipDamageDecalMixin implements ShipDamageDecalState {

    @Shadow(remap = false)
    private float alpha;

    @Shadow(remap = false)
    private float brightness;

    @Shadow(remap = false)
    private float fadeRate;

    @Shadow(remap = false)
    private SpriteBatch.BatchQuad quad1;

    @Shadow(remap = false)
    private SpriteBatch.BatchQuad quad2;

    @Shadow(remap = false)
    private float flickerAngle;

    @Shadow(remap = false)
    private float flickerSpeed;

    @Shadow(remap = false)
    private float flickerValue;

    @Shadow(remap = false)
    private DamageRegion damageRegion;

    @Shadow(remap = false)
    private boolean justHit;

    @Unique
    private int ssoptimizer$lastGlowLevel = -1;

    @Overwrite(remap = false)
    public void advance(final float dt, final float hpFraction, final Vector2f loc) {
        ssoptimizer$advance(dt, hpFraction, false);
    }

    @Override
    public void ssoptimizer$advance(final float dt, final float hpFraction, final boolean isLiveFighter) {
        float regionIntensity = 0.0f;
        if (!isLiveFighter) {
            final float factor = hpFraction * this.alpha * DecalMath.INV_255;
            final DamageRegionState region = (DamageRegionState) this.damageRegion;
            regionIntensity = region.ssoptimizer$fastAdvance(dt, factor);
            if (regionIntensity < 0.0f) {
                this.damageRegion.advance(dt, factor);
                regionIntensity = this.damageRegion.getIntensity();
            }
        }
        if (!this.justHit && this.brightness > 0.0f) {
            final float next = this.brightness - dt * DecalMath.BRIGHTNESS_DECAY_PER_SEC * this.fadeRate;
            this.brightness = next > 0.0f ? next : 0.0f;
        }
        if (!isLiveFighter && (this.brightness > 0.0f || regionIntensity > 0.0f)) {
            final float nextAngle = DecalMath.wrapTwoPi(
                    this.flickerAngle + dt * (2.0f - hpFraction) / this.flickerSpeed);
            this.flickerAngle = nextAngle;
            this.flickerValue = DecalMath.fastSin(nextAngle);
        }
        this.justHit = false;
    }

    @Override
    public void ssoptimizer$catchUpOffscreen(final float totalDt, final float hpFraction,
                                             final boolean isLiveFighter) {
        if (totalDt <= 0.0f) {
            return;
        }
        this.justHit = false;
        this.brightness = DecalMath.advanceOffscreenBrightness(this.brightness, this.fadeRate, totalDt);
        if (!isLiveFighter) {
            ((DamageRegionState) this.damageRegion).ssoptimizer$fastForwardOffscreen(totalDt);
            if (this.brightness > 0.0f || this.damageRegion.getIntensity() > 0.0f) {
                final float nextAngle = DecalMath.wrapTwoPi(
                        this.flickerAngle + totalDt * (2.0f - hpFraction) / this.flickerSpeed);
                this.flickerAngle = nextAngle;
                this.flickerValue = DecalMath.fastSin(nextAngle);
            }
        }
    }

    @Override
    public float ssoptimizer$getAlpha() {
        return this.alpha;
    }

    @Override
    public float ssoptimizer$getFlickerValue() {
        return this.flickerValue;
    }

    @Override
    public int ssoptimizer$computeGlowLevel(final float alphaMult, final float flicker) {
        final float raw = (this.brightness + this.damageRegion.getIntensity()) * flicker * alphaMult;
        return DecalMath.glowLevel(raw);
    }

    @Override
    public void ssoptimizer$syncQuad2Glow(final int glowLevel) {
        if (this.ssoptimizer$lastGlowLevel != glowLevel) {
            this.ssoptimizer$lastGlowLevel = glowLevel;
            this.quad2.setColor(DecalMath.glowColor(glowLevel));
            this.quad2.setUvsDirty(true);
        }
    }

    @Overwrite(remap = false)
    public void render(final float alphaMult) {
        final float flicker = 0.9f + 0.1f * this.flickerValue;
        if (flicker < 0.0f) {
            return;
        }
        final float baseAlpha = this.alpha * DecalMath.INV_255 * alphaMult;
        if (this.quad1.getAlpha() != baseAlpha) {
            this.quad1.setAlpha(baseAlpha);
            this.quad1.setUvsDirty(true);
        }
        final int glowLevel = ssoptimizer$computeGlowLevel(alphaMult, flicker);
        ssoptimizer$syncQuad2Glow(glowLevel);
    }

    @Overwrite(remap = false)
    private Color computeColor(final float value) {
        return DecalMath.glowColor(value);
    }

    @Inject(
            method = "copyFrom(Lcom/fs/starfarer/renderers/damage/ShipDamageDecal;)V",
            at = @At("TAIL"),
            remap = false
    )
    private void ssoptimizer$afterCopyFrom(final ShipDamageDecal other, final CallbackInfo ci) {
        this.ssoptimizer$lastGlowLevel = -1;
    }

}
