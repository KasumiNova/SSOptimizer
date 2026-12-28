package github.kasuminova.ssomagiclib.mixin;

import com.fs.starfarer.api.Global;
import github.kasuminova.ssomagiclib.pipeline.TrailFrameData;
import github.kasuminova.ssomagiclib.pipeline.TrailPartAccess;
import github.kasuminova.ssomagiclib.pipeline.TrailPartMath;
import org.lwjgl.util.vector.Vector2f;
import org.magiclib.util.MagicTrailObject;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.awt.Color;
import java.util.concurrent.atomic.AtomicInteger;

@Mixin(value = MagicTrailObject.class, remap = false)
public abstract class MagicTrailObjectMixin implements TrailPartAccess {
    @Shadow protected float inDuration;
    @Shadow protected float mainDuration;
    @Shadow protected float outDuration;
    @Shadow protected float startSize;
    @Shadow protected float endSize;
    @Shadow protected float startAngleVelocity;
    @Shadow protected float endAngleVelocity;
    @Shadow protected float mainOpacity;
    @Shadow protected float startSpeed;
    @Shadow protected float endSpeed;
    @Shadow protected Color startColor;
    @Shadow protected Color endColor;
    @Shadow protected Vector2f offsetVelocity;
    @Shadow protected float sizePulseWidth;
    @Shadow protected float sizePulseCount;

    @Shadow public float textureLoopLength;
    @Shadow public Color currentColor;
    @Shadow public float currentSize;
    @Shadow public float spentLifetime;
    @Shadow public float currentAngularVelocity;
    @Shadow public float angle;
    @Shadow public float currentSpeed;
    @Shadow public Vector2f currentLocation;
    @Shadow public float currentOpacity;

    @Unique private static final int SSO_MAX_NEGATIVE_LIFETIME_WARNS = 8;
    @Unique private static final AtomicInteger SSO_NEGATIVE_LIFETIME_WARN_COUNT = new AtomicInteger();

    @Unique private Color ssoStartColorRef;
    @Unique private Color ssoEndColorRef;
    @Unique private int ssoStartRgb = 0xFFFFFF;
    @Unique private int ssoEndRgb = 0xFFFFFF;
    @Unique private int ssoCurrentRgb = 0xFFFFFF;
    @Unique private float ssoCachedAngle = Float.NaN;
    @Unique private float ssoCachedCos = 1.0f;
    @Unique private float ssoCachedSin = 0.0f;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void ssoInitCache(CallbackInfo ci) {
        ssoStartColorRef = startColor;
        ssoEndColorRef = endColor;
        ssoStartRgb = startColor != null ? (startColor.getRGB() & 0xFFFFFF) : 0xFFFFFF;
        ssoEndRgb = endColor != null ? (endColor.getRGB() & 0xFFFFFF) : 0xFFFFFF;
        ssoCurrentRgb = ssoStartRgb;
        ssoCachedAngle = Float.NaN;
    }

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void ssoOnTick(float amount, CallbackInfo ci) {
        ssoTick(amount);
        ci.cancel();
    }

    @Override
    public void ssoTick(float amount) {
        spentLifetime += amount;
        float totalLifetime = inDuration + mainDuration + outDuration;
        if (spentLifetime > totalLifetime) {
            spentLifetime = totalLifetime;
        }
        if (spentLifetime < 0.0f) {
            if (SSO_NEGATIVE_LIFETIME_WARN_COUNT.get() < SSO_MAX_NEGATIVE_LIFETIME_WARNS) {
                int count = SSO_NEGATIVE_LIFETIME_WARN_COUNT.incrementAndGet();
                if (count <= SSO_MAX_NEGATIVE_LIFETIME_WARNS) {
                    Global.getLogger(getClass()).warn("Spent lifetime went below 0, setting to total lifetime\nspentLifetime = "
                            + spentLifetime + "\namount = " + amount + "\ntotalLifetime = " + totalLifetime);
                }
            }
            spentLifetime = totalLifetime;
            return;
        }
        float lifeRatio = spentLifetime / totalLifetime;
        float invRatio = 1.0f - lifeRatio;

        float pulse = TrailPartMath.sizePulseOffset(lifeRatio, sizePulseCount, sizePulseWidth);
        currentSize = startSize * invRatio + endSize * lifeRatio + pulse;
        currentSpeed = startSpeed * invRatio + endSpeed * lifeRatio;
        currentAngularVelocity = startAngleVelocity * invRatio + endAngleVelocity * lifeRatio;

        if (ssoStartColorRef != startColor) {
            ssoStartColorRef = startColor;
            ssoStartRgb = startColor != null ? (startColor.getRGB() & 0xFFFFFF) : 0xFFFFFF;
        }
        if (ssoEndColorRef != endColor) {
            ssoEndColorRef = endColor;
            ssoEndRgb = endColor != null ? (endColor.getRGB() & 0xFFFFFF) : 0xFFFFFF;
        }

        if (ssoStartRgb == ssoEndRgb) {
            ssoCurrentRgb = ssoStartRgb;
            if (startColor != null && currentColor != startColor) {
                currentColor = startColor;
            }
        } else {
            int nextRgb = TrailPartMath.interpolateRgb(ssoStartRgb, ssoEndRgb, lifeRatio);
            if (nextRgb != ssoCurrentRgb || currentColor == null) {
                ssoCurrentRgb = nextRgb;
                currentColor = TrailPartMath.cachedColor(nextRgb);
            }
        }

        currentOpacity = TrailPartMath.interpolateOpacity(
                spentLifetime, inDuration, mainDuration, outDuration, mainOpacity);

        angle += currentAngularVelocity * amount;
        double rad = angle * (Math.PI / 180.0);
        double cosD = Math.cos(rad);
        double sinD = Math.sin(rad);
        ssoCachedAngle = angle;
        ssoCachedCos = (float) cosD;
        ssoCachedSin = (float) sinD;

        Vector2f loc = currentLocation;
        Vector2f offVel = offsetVelocity;
        double offX = offVel != null ? offVel.x : 0.0;
        double offY = offVel != null ? offVel.y : 0.0;
        loc.x = (float) (loc.x + (cosD * currentSpeed + offX) * amount);
        loc.y = (float) (loc.y + (sinD * currentSpeed + offY) * amount);
    }

    @Override
    public void ssoAppendPart(TrailFrameData data, int outIndex) {
        if (ssoCachedAngle != angle) {
            double rad = angle * (Math.PI / 180.0);
            ssoCachedCos = (float) Math.cos(rad);
            ssoCachedSin = (float) Math.sin(rad);
            ssoCachedAngle = angle;
        }
        Color color = currentColor;
        int rgb = color != null ? (color.getRGB() & 0xFFFFFF) : ssoCurrentRgb;
        ssoCurrentRgb = rgb;

        Vector2f loc = currentLocation;
        data.setPart(
                outIndex,
                loc.x,
                loc.y,
                currentSize * 0.5f,
                ssoCachedCos,
                ssoCachedSin,
                rgb,
                currentOpacity,
                textureLoopLength);
    }
}
