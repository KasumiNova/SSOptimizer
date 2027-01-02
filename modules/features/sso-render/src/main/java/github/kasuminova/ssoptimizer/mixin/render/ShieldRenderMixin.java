package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.TextureObject;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.ship.trackers.AimTracker;
import com.fs.starfarer.combat.entities.ship.trackers.ShieldWeaponTracker;
import com.fs.starfarer.combat.systems.OffsetPoint;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.ssoptimizer.common.render.entity.ModernRenderOutcome;
import github.kasuminova.ssoptimizer.common.render.entity.ModernSpriteGeometry;
import github.kasuminova.ssoptimizer.common.render.shield.ShieldModernState;
import github.kasuminova.ssoptimizer.common.render.shield.ShieldRenderHelper;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.awt.Color;

@Mixin(targets = GameClassNames.SHIELD_DOTTED)
public abstract class ShieldRenderMixin implements ShieldModernState {

    @Shadow(remap = false)
    private boolean skipRendering;

    @Shadow(remap = false)
    private float arc;

    @Shadow(remap = false)
    private float radius;

    @Shadow(remap = false)
    private int segmentCount;

    @Shadow(remap = false)
    private float[] segmentAlpha;

    @Shadow(remap = false)
    private float segmentAlphaMax;

    @Shadow(remap = false)
    private Color innerColor;

    @Shadow(remap = false)
    private Color ringColor;

    @Shadow(remap = false)
    private float ringAngle;

    @Shadow(remap = false)
    private float innerAngle;

    @Shadow(remap = false)
    private float textureScale;

    @Shadow(remap = false)
    private Fader effectFader;

    @Shadow(remap = false)
    private float effectStrength;

    @Shadow(remap = false)
    private float effectSizeMult;

    @Shadow(remap = false)
    private float effectRadiusMult;

    @Shadow(remap = false)
    private boolean renderAdditive;

    @Shadow(remap = false)
    private Ship ship;

    @Shadow(remap = false)
    private ShieldWeaponTracker chargeTracker;

    @Shadow(remap = false)
    private AimTracker aimTracker;

    @Shadow(remap = false)
    private OffsetPoint offsetPoint;

    @Shadow(remap = false)
    private TextureObject innerTexture;

    @Shadow(remap = false)
    private TextureObject bandTexture;

    @Unique
    private final ShieldRenderHelper.Params ssoptimizer$renderParams = new ShieldRenderHelper.Params();

    @Inject(method = "render(F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$renderModern(final float amount, final CallbackInfo ci) {
        if (this.skipRendering) {
            ci.cancel();
            return;
        }
        if (BridgeSupport.resolveRecordingBlendMode(true) == null) {
            return;
        }

        Vector2f offset = this.offsetPoint.computeLocation(this.ship);
        Vector2f shipLoc = this.ship.getLocation();

        ShieldRenderHelper.Params p = this.ssoptimizer$renderParams;
        p.amount = amount;
        p.arc = this.arc;
        p.radius = this.radius;
        p.segmentCount = this.segmentCount;
        p.segmentAlpha = this.segmentAlpha;
        p.segmentAlphaMax = this.segmentAlphaMax;
        p.innerColor = this.innerColor;
        p.ringColor = this.ringColor;
        p.ringAngle = this.ringAngle;
        p.innerAngle = this.innerAngle;
        p.textureScale = this.textureScale;
        p.renderAdditive = this.renderAdditive;
        p.shipFighter = this.ship.isFighter();
        p.shipFrigate = this.ship.isFrigate();
        p.offsetX = offset.x - shipLoc.x;
        p.offsetY = offset.y - shipLoc.y;
        p.facing = this.aimTracker.getFacing();
        p.chargeLevel = this.chargeTracker.getChargeLevel();
        p.chargeDamageMult = this.chargeTracker.getDamageMult();
        p.effectBrightness = this.effectFader != null ? this.effectFader.getBrightness() : 0.0F;
        p.effectStrength = this.effectStrength;
        p.effectSizeMult = this.effectSizeMult;
        p.effectRadiusMult = this.effectRadiusMult;
        p.innerTexture = this.innerTexture;
        p.bandTexture = this.bandTexture;

        ShieldRenderHelper.render(p);
        ci.cancel();
    }

    @Override
    public ModernRenderOutcome ssoptimizer$encodeWorldSpace(final float amount,
                                                            final float shipWorldX,
                                                            final float shipWorldY,
                                                            final @Nullable Color innerColorOverride,
                                                            final @Nullable Color ringColorOverride,
                                                            final boolean forceAdditive,
                                                            final long readyTexGen,
                                                            final CommandEncoder encoder) {
        if (this.skipRendering || amount <= 0.0F) {
            return ModernRenderOutcome.SKIPPED;
        }
        final float chargeLevel = this.chargeTracker.getChargeLevel();
        final float arcDeg = (this.arc + 10.0F) * chargeLevel;
        if (arcDeg <= 0.0F || this.segmentCount < 2 || this.segmentAlpha == null) {
            return ModernRenderOutcome.SKIPPED;
        }

        final Color resolvedInner = innerColorOverride != null ? innerColorOverride : this.innerColor;
        final Color resolvedRing = ringColorOverride != null ? ringColorOverride : this.ringColor;
        final int innerTexId = resolvedInner != null
                ? ModernSpriteGeometry.peekRawTextureId(this.innerTexture, readyTexGen)
                : 0;
        if (innerTexId < 0) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        final int bandTexId = resolvedRing != null
                ? ModernSpriteGeometry.peekRawTextureId(this.bandTexture, readyTexGen)
                : 0;
        if (bandTexId < 0) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }

        final Vector2f offset = this.offsetPoint.computeLocation(this.ship);
        final Vector2f shipLoc = this.ship.getLocation();

        // 在栈上分配局部参数，避免工作线程与主线程共享字段发生数据竞争。
        final ShieldRenderHelper.Params p = new ShieldRenderHelper.Params();
        p.amount = amount;
        p.arc = this.arc;
        p.radius = this.radius;
        p.segmentCount = this.segmentCount;
        p.segmentAlpha = this.segmentAlpha;
        p.segmentAlphaMax = this.segmentAlphaMax;
        p.innerColor = resolvedInner;
        p.ringColor = resolvedRing;
        p.ringAngle = this.ringAngle;
        p.innerAngle = this.innerAngle;
        p.textureScale = this.textureScale;
        p.renderAdditive = forceAdditive || this.renderAdditive;
        p.shipFighter = this.ship.isFighter();
        p.shipFrigate = this.ship.isFrigate();
        p.offsetX = shipWorldX + (offset.x - shipLoc.x);
        p.offsetY = shipWorldY + (offset.y - shipLoc.y);
        p.facing = this.aimTracker.getFacing();
        p.chargeLevel = chargeLevel;
        p.chargeDamageMult = this.chargeTracker.getDamageMult();
        p.effectBrightness = this.effectFader != null ? this.effectFader.getBrightness() : 0.0F;
        p.effectStrength = this.effectStrength;
        p.effectSizeMult = this.effectSizeMult;
        p.effectRadiusMult = this.effectRadiusMult;

        return ShieldRenderHelper.encodeInto(encoder, p, innerTexId, bandTexId)
                ? ModernRenderOutcome.ENCODED
                : ModernRenderOutcome.SKIPPED;
    }

}
