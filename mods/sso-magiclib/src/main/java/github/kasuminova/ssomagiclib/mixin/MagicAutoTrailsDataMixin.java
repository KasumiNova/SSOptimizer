package github.kasuminova.ssomagiclib.mixin;

import com.fs.starfarer.api.combat.CombatEngineLayers;
import github.kasuminova.ssomagiclib.pipeline.TrailDataAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.awt.Color;

@Mixin(targets = "org.magiclib.plugins.MagicAutoTrails$trailData", remap = false)
public abstract class MagicAutoTrailsDataMixin implements TrailDataAccess {

    @Shadow
    private String  sprite;
    @Shadow
    private float   minLength;
    @Shadow
    private float   fadeIn;
    @Shadow
    private float   duration;
    @Shadow
    private float   fadeOut;
    @Shadow
    private float   sizeIn;
    @Shadow
    private float   sizeOut;
    @Shadow
    private Color   colorIn;
    @Shadow
    private Color   colorOut;
    @Shadow
    private float   opacity;
    @Shadow
    private int     blendOut;
    @Shadow
    private float   textLength;
    @Shadow
    private float   textScroll;
    @Shadow
    private float   textOffset;
    @Shadow
    private float   distance;
    @Shadow
    private float   drift;
    @Shadow
    private boolean fadeOnFadeOut;
    @Shadow
    private boolean angleAdjustment;
    @Shadow
    private float   dispersion;
    @Shadow
    private float   velocityIn;
    @Shadow
    private float   velocityOut;
    @Shadow
    private float   randomVelocity;
    @Shadow
    private float   angle;
    @Shadow
    private float   rotationIn;
    @Shadow
    private float   rotationOut;
    @Shadow
    private boolean randomRotation;
    @Shadow
    private float   frameOffsetMult;

    @Shadow
    private CombatEngineLayers layer;

    @Override
    public String ssoGetSprite() {
        return sprite;
    }

    @Override
    public float ssoGetMinLength() {
        return minLength;
    }

    @Override
    public float ssoGetFadeIn() {
        return fadeIn;
    }

    @Override
    public float ssoGetDuration() {
        return duration;
    }

    @Override
    public float ssoGetFadeOut() {
        return fadeOut;
    }

    @Override
    public float ssoGetSizeIn() {
        return sizeIn;
    }

    @Override
    public float ssoGetSizeOut() {
        return sizeOut;
    }

    @Override
    public Color ssoGetColorIn() {
        return colorIn;
    }

    @Override
    public Color ssoGetColorOut() {
        return colorOut;
    }

    @Override
    public float ssoGetOpacity() {
        return opacity;
    }

    @Override
    public int ssoGetBlendOut() {
        return blendOut;
    }

    @Override
    public float ssoGetTextLength() {
        return textLength;
    }

    @Override
    public float ssoGetTextScroll() {
        return textScroll;
    }

    @Override
    public float ssoGetTextOffset() {
        return textOffset;
    }

    @Override
    public float ssoGetDistance() {
        return distance;
    }

    @Override
    public float ssoGetDrift() {
        return drift;
    }

    @Override
    public boolean ssoIsFadeOnFadeOut() {
        return fadeOnFadeOut;
    }

    @Override
    public boolean ssoIsAngleAdjustment() {
        return angleAdjustment;
    }

    @Override
    public float ssoGetDispersion() {
        return dispersion;
    }

    @Override
    public float ssoGetVelocityIn() {
        return velocityIn;
    }

    @Override
    public float ssoGetVelocityOut() {
        return velocityOut;
    }

    @Override
    public float ssoGetRandomVelocity() {
        return randomVelocity;
    }

    @Override
    public float ssoGetAngle() {
        return angle;
    }

    @Override
    public float ssoGetRotationIn() {
        return rotationIn;
    }

    @Override
    public float ssoGetRotationOut() {
        return rotationOut;
    }

    @Override
    public boolean ssoIsRandomRotation() {
        return randomRotation;
    }

    @Override
    public CombatEngineLayers ssoGetLayer() {
        return layer;
    }

    @Override
    public float ssoGetFrameOffsetMult() {
        return frameOffsetMult;
    }

}
