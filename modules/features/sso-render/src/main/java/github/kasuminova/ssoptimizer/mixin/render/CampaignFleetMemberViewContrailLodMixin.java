package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.util.RenderStateUtils;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.fleet.CampaignFleetMemberView;
import com.fs.starfarer.campaign.fleet.CampaignFleetView;
import com.fs.starfarer.campaign.fleet.CampaignShipEngineGlow;
import com.fs.starfarer.campaign.fleet.ContrailEngineV2;
import com.fs.starfarer.campaign.fleet.FleetData;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.campaign.fleet.SmoothFacingModule;
import com.fs.starfarer.campaign.fleet.SmoothMovementModule;
import com.fs.starfarer.combat.entities.ContrailEngine;
import com.fs.starfarer.loading.specs.EngineSlot;
import com.fs.starfarer.prototype.Utils;
import com.fs.starfarer.util.ColorShifter;
import com.fs.starfarer.util.ValueShifter;
import github.kasuminova.ssoptimizer.common.campaign.FleetViewTravelSpeedBridge;
import github.kasuminova.ssoptimizer.common.render.campaign.CampaignContrailFrame;
import github.kasuminova.ssoptimizer.common.render.campaign.CampaignContrailPointCap;
import github.kasuminova.ssoptimizer.common.render.campaign.ContrailEngineDirectBridge;
import github.kasuminova.ssoptimizer.common.render.campaign.FleetMemberContrailLodState;
import github.kasuminova.ssoptimizer.common.render.campaign.FleetViewContrailStateBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import github.kasuminova.ssoptimizer.mixin.render.accessor.EngineGlowSlotAccessor;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.awt.Color;
import java.util.List;

@Mixin(CampaignFleetMemberView.class)
public abstract class CampaignFleetMemberViewContrailLodMixin {

    @Unique
    private static final float BASE_MIN_SEG_LENGTH     = 5.0F;
    @Unique
    private static final float MAX_SEG_LENGTH          = 50.0F;
    @Unique
    private static final float WIDTH_MULTIPLIER        = 7.5F;
    @Unique
    private static final float NON_FIGHTER_WIDTH_SCALE = 3.0F;
    @Unique
    private static final float MIN_EMIT_VELOCITY_SQ    = 15.0F * 15.0F;

    @Shadow(remap = false)
    private CampaignFleet fleet;
    @Shadow(remap = false)
    private FleetMember   member;

    @Shadow(remap = false)
    private SmoothMovementModule   movementModule;
    @Shadow(remap = false)
    private CampaignShipEngineGlow engineGlow;
    @Shadow(remap = false)
    private SmoothFacingModule     facingModule;

    @Shadow(remap = false)
    private ColorShifter contrailColor;
    @Shadow(remap = false)
    private ValueShifter contrailWidthMult;
    @Shadow(remap = false)
    private ValueShifter contrailDurMult;
    @Shadow(remap = false)
    private ColorShifter windEffectColor;
    @Shadow(remap = false)
    private ValueShifter windEffectDirX;
    @Shadow(remap = false)
    private ValueShifter windEffectDirY;

    @Unique
    private transient @Nullable FleetMemberContrailLodState ssoptimizer$contrailLodState;

    @Redirect(
            method = GameMixinSignatures.CampaignFleetMemberView.ADVANCE,
            at = @At(
                    value = "INVOKE",
                    target = GameMixinSignatures.CampaignFleetMemberView.IS_JITTERING_TARGET
            ),
            remap = false
    )
    private boolean ssoptimizer$emitContrailsFast(final CampaignFleetMemberView self,
                                                  final float amount,
                                                  final CampaignFleetView view) {
        if (self.isJittering() || this.member.isFighterWing()) {
            return true;
        }

        final float viewMult;
        if (view instanceof FleetViewContrailStateBridge stateBridge
                && stateBridge.ssoptimizer$hasAdvanceContrailFrame()) {
            if (!stateBridge.ssoptimizer$shouldEmitContrailsThisFrame()) {
                return true;
            }
            viewMult = stateBridge.ssoptimizer$getContrailViewMult();
        } else {
            final FleetData memberFleetData = this.member.getFleetData();
            final CampaignFleet ownerFleet = memberFleetData != null ? memberFleetData.getFleet() : null;
            final SectorAPI sector = Global.getSector();
            final ViewportAPI viewport = sector != null ? sector.getViewport() : null;
            if (ownerFleet != null) {
                if (!ownerFleet.isInCurrentLocation()
                        || !CampaignContrailFrame.isNearViewportForContrails(ownerFleet.getLocation(), viewport)
                        || ownerFleet.getVisibilityLevelToPlayerFleet() == SectorEntityToken.VisibilityLevel.NONE) {
                    return true;
                }
            }
            viewMult = viewport != null ? viewport.getViewMult() : 1.0F;
        }

        final List<CampaignShipEngineGlow.SlotData> clusters = this.engineGlow.getClusters();
        final int clusterCount = clusters.size();
        if (clusterCount == 0) {
            return true;
        }

        FleetMemberContrailLodState state = this.ssoptimizer$contrailLodState;
        if (state == null) {
            state = new FleetMemberContrailLodState();
            this.ssoptimizer$contrailLodState = state;
        }
        final String memberId = this.member.getId();
        final String[] keys = state.ensureContrailKeys(memberId, clusterCount);
        final ContrailEngineV2 contrailEngine = view.getContrails();
        final ContrailEngineDirectBridge directBridge = contrailEngine instanceof ContrailEngineDirectBridge b
                ? b
                : null;
        final ContrailEngineV2.@Nullable Contrail[] handles = state.ensureHandleCache(
                contrailEngine, directBridge, clusterCount);

        final float baseDuration = ssoptimizer$hullSizeBaseDuration(this.member.getHullSpec().getHullSize());
        final Color baseColor = this.contrailColor.getCurr();
        final int baseColorRgb = baseColor.getRGB();
        final float widthMult = this.contrailWidthMult.getCurr();
        final int widthMultBits = Float.floatToRawIntBits(widthMult);
        final float durMult = this.contrailDurMult.getCurr();
        final int durMultBits = Float.floatToRawIntBits(durMult);
        final float effectiveMinSeg = CampaignContrailFrame.effectiveMinSegLength(BASE_MIN_SEG_LENGTH, viewMult);
        final int effectiveMinSegBits = Float.floatToRawIntBits(effectiveMinSeg);
        final float effectiveMinSegSq = effectiveMinSeg * effectiveMinSeg;
        final float duration = baseDuration * durMult;

        final CampaignFleet viewFleet = view.getFleet();
        final Vector2f fleetLoc = viewFleet.getLocation();
        final Vector2f shipOffset = this.movementModule.getLocation();
        final float baseX = fleetLoc.x + shipOffset.x;
        final float baseY = fleetLoc.y + shipOffset.y;

        final boolean hasWind = this.windEffectColor.isShifted();
        final float windX = hasWind ? this.windEffectDirX.getCurr() * 10.0F : 0.0F;
        final float windY = hasWind ? this.windEffectDirY.getCurr() * 10.0F : 0.0F;

        boolean emitScalarsReady = false;
        float facing = 0.0F;
        float facingCos = 0.0F;
        float facingSin = 0.0F;
        float velScale = 0.0F;
        float brightness = 0.0F;

        for (int i = 0; i < clusterCount; i++) {
            final EngineGlowSlotAccessor slot = (EngineGlowSlotAccessor) (Object) clusters.get(i);
            final String key = keys[i];
            ContrailEngineV2.Contrail handle = handles[i];
            if (handle == null || handle.remove || directBridge == null) {
                handle = contrailEngine.getContrails().get(key);
                if (handle == null) {
                    final Color scaledColor = RenderStateUtils.scaleAlpha(baseColor, slot.ssoptimizer$getWeight());
                    final float width = slot.ssoptimizer$getWidth() * NON_FIGHTER_WIDTH_SCALE * widthMult;
                    if (directBridge != null) {
                        handle = directBridge.ssoptimizer$initContrailDirect(
                                key, scaledColor, width, duration,
                                effectiveMinSeg, MAX_SEG_LENGTH, WIDTH_MULTIPLIER,
                                ContrailEngine.ContrailWidthMode.WIDEN, EngineSlot.BlendMode.GLOW, true);
                    } else {
                        contrailEngine.initContrail(
                                key, scaledColor, width, duration,
                                effectiveMinSeg, MAX_SEG_LENGTH, WIDTH_MULTIPLIER,
                                ContrailEngine.ContrailWidthMode.WIDEN, EngineSlot.BlendMode.GLOW, true);
                        handle = contrailEngine.getContrails().get(key);
                    }
                    handles[i] = handle;
                    state.cachedColorValid[i] = true;
                    state.cachedColorRgb[i] = baseColorRgb;
                    state.cachedWidthMultBits[i] = widthMultBits;
                    state.cachedDurMultBits[i] = durMultBits;
                    state.cachedMinSegBits[i] = effectiveMinSegBits;
                } else {
                    handles[i] = handle;
                    state.cachedColorValid[i] = false;
                    state.cachedMinSegBits[i] = effectiveMinSegBits ^ 1;
                }
            }

            if (handle == null) {
                continue;
            }

            final boolean colorChanged = !state.cachedColorValid[i]
                    || state.cachedColorRgb[i] != baseColorRgb
                    || handle.color == null;
            if (colorChanged
                    || state.cachedWidthMultBits[i] != widthMultBits
                    || state.cachedDurMultBits[i] != durMultBits
                    || state.cachedMinSegBits[i] != effectiveMinSegBits) {
                if (colorChanged) {
                    handle.color = RenderStateUtils.scaleAlpha(baseColor, slot.ssoptimizer$getWeight());
                    state.cachedColorRgb[i] = baseColorRgb;
                    state.cachedColorValid[i] = true;
                }
                handle.source = key;
                handle.blendMode = EngineSlot.BlendMode.GLOW;
                handle.width = slot.ssoptimizer$getWidth() * NON_FIGHTER_WIDTH_SCALE * widthMult;
                handle.duration = duration;
                handle.minSegLength = effectiveMinSeg;
                handle.maxSegLength = MAX_SEG_LENGTH;
                handle.widthMultiplier = WIDTH_MULTIPLIER;
                handle.mode = ContrailEngine.ContrailWidthMode.WIDEN;
                state.cachedWidthMultBits[i] = widthMultBits;
                state.cachedDurMultBits[i] = durMultBits;
                state.cachedMinSegBits[i] = effectiveMinSegBits;
            }

            if (CampaignContrailPointCap.isContrailPointCapReached(
                    handle, CampaignContrailPointCap.maxPoints())) {
                continue;
            }

            if (!emitScalarsReady) {
                facing = this.facingModule.getFacing();
                final float normFacingRad = Utils.normalizeAngle(facing) * Utils.degreesToRadians;
                facingCos = (float) Math.cos(normFacingRad);
                facingSin = (float) Math.sin(normFacingRad);
                final float travelSpeed = view instanceof FleetViewTravelSpeedBridge travelBridge
                        ? travelBridge.ssoptimizer$getFrameTravelSpeed(viewFleet)
                        : viewFleet.getTravelSpeed();
                velScale = travelSpeed * 0.25F;
                brightness = Math.max(0.0F, this.engineGlow.getAccelFader().getBrightness());
                if (this.fleet.getVelocity().lengthSquared() <= MIN_EMIT_VELOCITY_SQ) {
                    brightness = 0.0F;
                }
                emitScalarsReady = true;
            }

            final Vector2f slotOffset = slot.ssoptimizer$getOffset();
            final float emitX = baseX + slotOffset.x * facingCos - slotOffset.y * facingSin;
            final float emitY = baseY + slotOffset.x * facingSin + slotOffset.y * facingCos;

            final List<ContrailEngineV2.ContrailPoint> points = handle.points;
            if (!points.isEmpty()) {
                final ContrailEngineV2.ContrailPoint last = points.get(points.size() - 1);
                final float dx = emitX - last.point.x;
                final float dy = emitY - last.point.y;
                if (dx * dx + dy * dy < effectiveMinSegSq) {
                    continue;
                }
            }

            final float velAngleRad = (facing + slot.ssoptimizer$getAngle()) * Utils.degreesToRadians;
            float vx = (float) Math.cos(velAngleRad) * velScale;
            float vy = (float) Math.sin(velAngleRad) * velScale;
            if (hasWind) {
                vx += windX;
                vy += windY;
            }

            final Vector2f emitPoint = new Vector2f(emitX, emitY);
            final Vector2f emitVel = new Vector2f(vx, vy);
            if (directBridge != null) {
                directBridge.ssoptimizer$addPointDirect(handle, emitPoint, emitVel, brightness);
            } else {
                contrailEngine.addPoint(key, emitPoint, emitVel, brightness);
            }
        }

        // 返回 true 使原方法跳过旧版尾迹发射代码块。
        return true;
    }

    @Unique
    private static float ssoptimizer$hullSizeBaseDuration(final ShipAPI.@Nullable HullSize hullSize) {
        if (hullSize == null) {
            return 1.0F;
        }
        return switch (hullSize) {
            case FIGHTER -> 0.5F;
            case FRIGATE -> 0.75F;
            case DESTROYER -> 1.25F;
            case CRUISER -> 1.5F;
            case CAPITAL_SHIP -> 2.0F;
            default -> 1.0F;
        };
    }

    @Inject(method = "readResolve()Ljava/lang/Object;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$resetContrailHandleCache(final CallbackInfoReturnable<Object> cir) {
        this.ssoptimizer$contrailLodState = null;
    }

}
