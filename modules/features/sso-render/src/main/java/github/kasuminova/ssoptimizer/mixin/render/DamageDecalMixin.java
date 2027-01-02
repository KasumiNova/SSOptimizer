package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.Sprite;
import com.fs.starfarer.renderers.damage.DamageRegion;
import github.kasuminova.ssoptimizer.common.render.decal.DamageDecalState;
import github.kasuminova.ssoptimizer.common.render.decal.DamageRegionState;
import github.kasuminova.ssoptimizer.common.render.decal.DecalMath;
import github.kasuminova.ssoptimizer.common.render.decal.DecalMixinTargets;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

import java.awt.Color;

@Mixin(targets = DecalMixinTargets.DAMAGE_DECAL_DOTTED)
public abstract class DamageDecalMixin implements DamageDecalState {

    @Shadow(remap = false)
    private float inverseAlpha;

    @Shadow(remap = false)
    private float flashAmount;

    @Shadow(remap = false)
    private float fadeRate;

    @Shadow(remap = false)
    private Sprite baseSprite;

    @Shadow(remap = false)
    private Sprite glowSprite;

    @Shadow(remap = false)
    private float rotationAngle;

    @Shadow(remap = false)
    private float rotationSpeed;

    @Shadow(remap = false)
    private float sinRotation;

    @Shadow(remap = false)
    private float centerX;

    @Shadow(remap = false)
    private float centerY;

    @Shadow(remap = false)
    private DamageRegion damageRegion;

    @Shadow(remap = false)
    private boolean flashActive;

    @Shadow(remap = false)
    private float unusedAlpha;

    @Overwrite(remap = false)
    public void advance(final float dt, final float hpFraction, final Vector2f loc) {
        this.unusedAlpha = hpFraction;
        final float factor = hpFraction * this.inverseAlpha * DecalMath.INV_255;
        final DamageRegionState region = (DamageRegionState) this.damageRegion;
        float intensity = region.ssoptimizer$fastAdvance(dt, factor);
        if (intensity < 0.0f) {
            this.damageRegion.advance(dt, factor);
            intensity = this.damageRegion.getIntensity();
        }
        if (!this.flashActive && this.flashAmount > 0.0f) {
            final float next = this.flashAmount - dt * DecalMath.BRIGHTNESS_DECAY_PER_SEC * this.fadeRate;
            this.flashAmount = next > 0.0f ? next : 0.0f;
        }
        if (this.flashAmount > 0.0f || intensity > 0.0f) {
            final float nextAngle = DecalMath.wrapTwoPi(
                    this.rotationAngle + dt * (2.0f - hpFraction) / this.rotationSpeed);
            this.rotationAngle = nextAngle;
            this.sinRotation = DecalMath.fastSin(nextAngle);
        }
        this.flashActive = false;
    }

    @Overwrite(remap = false)
    public void render(final float alphaMult) {
        final float flicker = 0.9f + 0.1f * this.sinRotation;
        if (flicker < 0.0f) {
            return;
        }
        this.baseSprite.setAlphaMult(this.inverseAlpha * DecalMath.INV_255 * alphaMult);
        this.baseSprite.renderAtCenter(this.centerX, this.centerY);

        final float intensity = this.damageRegion.getIntensity();
        final int glowLevel = DecalMath.glowLevel((this.flashAmount + intensity) * flicker * alphaMult);
        if (glowLevel > 0) {
            this.glowSprite.setColor(DecalMath.glowColor(glowLevel));
            this.glowSprite.renderAtCenter(this.centerX, this.centerY);
            if (intensity > 0.0f) {
                this.glowSprite.renderAtCenter(this.centerX, this.centerY);
            }
        }
    }

    @Overwrite(remap = false)
    private Color makeGlowColor(final float value) {
        return DecalMath.glowColor(value);
    }

    @Override
    public Sprite ssoptimizer$getBaseSprite() {
        return this.baseSprite;
    }

    @Override
    public Sprite ssoptimizer$getGlowSprite() {
        return this.glowSprite;
    }

    @Override
    public float ssoptimizer$getInverseAlpha() {
        return this.inverseAlpha;
    }

    @Override
    public int ssoptimizer$computeGlowLevel(final float alphaMult) {
        final float flicker = 0.9f + 0.1f * this.sinRotation;
        if (flicker < 0.0f) {
            return 0;
        }
        return DecalMath.glowLevel((this.flashAmount + this.damageRegion.getIntensity()) * flicker * alphaMult);
    }

}
