package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.fleet.CampaignFleetView;
import com.fs.starfarer.campaign.fleet.ContrailEngineV2;
import com.fs.starfarer.campaign.fleet.FleetData;
import github.kasuminova.ssoptimizer.common.campaign.FleetMembershipVersionBridge;
import github.kasuminova.ssoptimizer.common.render.campaign.CampaignContrailFrame;
import github.kasuminova.ssoptimizer.common.render.campaign.FleetViewContrailStateBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = CampaignFleetView.class, priority = 900)
public abstract class CampaignFleetViewMixin implements FleetViewContrailStateBridge {

    @Shadow(remap = false)
    private CampaignFleet fleet;

    @Unique
    private transient CampaignContrailFrame.@Nullable LodThrottleState ssoptimizer$contrailLodState;
    @Unique
    private transient CampaignContrailFrame.@Nullable LodThrottleState ssoptimizer$viewThrottleState;

    @Unique
    private transient int     ssoptimizer$lastViewMembershipVersion = Integer.MIN_VALUE;
    @Unique
    private transient boolean ssoptimizer$reenteringViewAdvance;
    @Unique
    private transient boolean ssoptimizer$inAdvanceContrailFrame;
    @Unique
    private transient boolean ssoptimizer$shouldEmitContrailsThisFrame;
    @Unique
    private transient boolean ssoptimizer$viewThrottledThisCall;
    @Unique
    private transient float   ssoptimizer$contrailViewMult          = 1.0f;

    @Inject(
            method = GameMixinSignatures.CampaignFleetView.ADVANCE,
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void ssoptimizer$prepareAdvanceFrameAndThrottleFarView(final float amount,
                                                                   final CallbackInfo ci) {
        if (this.ssoptimizer$reenteringViewAdvance) {
            return;
        }

        final CampaignFleet ownerFleet = this.fleet;
        final SectorAPI sector = Global.getSector();
        final ViewportAPI viewport = sector != null ? sector.getViewport() : null;
        final float viewMult = viewport != null ? viewport.getViewMult() : 1.0f;

        final boolean inCurrentLocation = ownerFleet != null && ownerFleet.isInCurrentLocation();
        final boolean nearViewport = inCurrentLocation
                && CampaignContrailFrame.isNearViewportForContrails(ownerFleet.getLocation(), viewport);
        // 视口外无需查询可见性：发射尾迹与视图节流均已在 !nearViewport 时得出确定结论。
        final boolean visibleToPlayer = nearViewport
                && ownerFleet.getVisibilityLevelToPlayerFleet() != SectorEntityToken.VisibilityLevel.NONE;

        float effectiveDt = amount;
        boolean throttledThisCall = false;

        final CampaignContrailFrame.LodThrottleState existingViewThrottle = this.ssoptimizer$viewThrottleState;
        if (ownerFleet == null || !inCurrentLocation || CampaignContrailFrame.FLEET_VIEW_FAR_ADVANCE_STRIDE <= 1) {
            if (existingViewThrottle != null && existingViewThrottle.hasPending()) {
                effectiveDt = existingViewThrottle.consume(amount);
            }
        } else {
            final FleetData fleetData = ownerFleet.getFleetData();
            final int membershipVersion = fleetData instanceof FleetMembershipVersionBridge versionBridge
                    ? versionBridge.ssoptimizer$getMembershipVersion()
                    : -1;
            final boolean versionChanged = membershipVersion < 0
                    || membershipVersion != this.ssoptimizer$lastViewMembershipVersion;
            this.ssoptimizer$lastViewMembershipVersion = membershipVersion;

            final boolean farOrHidden = (!nearViewport || !visibleToPlayer)
                    && !ownerFleet.isPlayerFleet()
                    && !versionChanged;
            if (farOrHidden) {
                if (amount > 0.0f) {
                    CampaignContrailFrame.LodThrottleState viewState = existingViewThrottle;
                    if (viewState == null) {
                        viewState = new CampaignContrailFrame.LodThrottleState();
                        this.ssoptimizer$viewThrottleState = viewState;
                    }
                    final float dueDt = viewState.accumulateAndPoll(
                            amount, CampaignContrailFrame.FLEET_VIEW_FAR_ADVANCE_STRIDE);
                    if (dueDt < 0.0f) {
                        ci.cancel();
                        return;
                    }
                    effectiveDt = dueDt;
                    throttledThisCall = true;
                }
            } else if (existingViewThrottle != null && existingViewThrottle.hasPending()) {
                effectiveDt = existingViewThrottle.consume(amount);
            }
        }

        ssoptimizer$reenterAdvance(effectiveDt, visibleToPlayer, viewMult, throttledThisCall);
        ci.cancel();
    }

    @Unique
    private void ssoptimizer$reenterAdvance(final float totalDt,
                                            final boolean visibleToPlayer,
                                            final float viewMult,
                                            final boolean throttledThisCall) {
        this.ssoptimizer$reenteringViewAdvance = true;
        this.ssoptimizer$inAdvanceContrailFrame = true;
        this.ssoptimizer$shouldEmitContrailsThisFrame = visibleToPlayer;
        this.ssoptimizer$contrailViewMult = viewMult;
        this.ssoptimizer$viewThrottledThisCall = throttledThisCall;
        try {
            ((CampaignFleetView) (Object) this).advance(totalDt);
        } finally {
            this.ssoptimizer$reenteringViewAdvance = false;
            this.ssoptimizer$inAdvanceContrailFrame = false;
            this.ssoptimizer$viewThrottledThisCall = false;
        }
    }

    @Redirect(
            method = "advance",
            at = @At(value = "INVOKE", target = GameMixinSignatures.CampaignFleetView.CONTRAIL_ADVANCE_TARGET),
            remap = false
    )
    private void ssoptimizer$advanceContrailsIfNeeded(final ContrailEngineV2 contrails,
                                                      final float amount) {
        final CampaignFleetView self = (CampaignFleetView) (Object) this;
        CampaignContrailFrame.LodThrottleState state = this.ssoptimizer$contrailLodState;
        if (state == null) {
            state = new CampaignContrailFrame.LodThrottleState();
            this.ssoptimizer$contrailLodState = state;
        }
        // 外层整视图已按 stride 节流累计 dt 时，此处直接推进尾迹避免二次叠加 stride。
        if (this.ssoptimizer$viewThrottledThisCall) {
            if (!CampaignContrailFrame.hasActiveContrails(contrails)) {
                state.reset();
                return;
            }
            contrails.advance(state.consume(amount));
            return;
        }
        final CampaignFleet ownerFleet = self.getFleet();
        final SectorAPI sector = Global.getSector();
        CampaignContrailFrame.advanceContrailsIfNeeded(
                contrails, amount,
                ownerFleet != null ? ownerFleet.getLocation() : null,
                sector != null ? sector.getViewport() : null,
                state);
    }

    @Redirect(
            method = "renderContrails",
            at = @At(value = "INVOKE", target = GameMixinSignatures.CampaignFleetView.CONTRAIL_RENDER_TARGET),
            remap = false
    )
    private void ssoptimizer$renderContrailsIfNeeded(final ContrailEngineV2 contrails,
                                                     final float alphaMult) {
        final CampaignFleetView self = (CampaignFleetView) (Object) this;
        final CampaignFleet ownerFleet = self.getFleet();
        final SectorAPI sector = Global.getSector();
        CampaignContrailFrame.renderContrailsIfNeeded(
                contrails, alphaMult,
                ownerFleet != null ? ownerFleet.getLocation() : null,
                sector != null ? sector.getViewport() : null);
    }

    @Override
    public boolean ssoptimizer$hasAdvanceContrailFrame() {
        return this.ssoptimizer$inAdvanceContrailFrame;
    }

    @Override
    public boolean ssoptimizer$shouldEmitContrailsThisFrame() {
        return this.ssoptimizer$shouldEmitContrailsThisFrame;
    }

    @Override
    public float ssoptimizer$getContrailViewMult() {
        return this.ssoptimizer$contrailViewMult;
    }

    @Override
    public void ssoptimizer$resetContrailLodState() {
        this.ssoptimizer$contrailLodState = null;
        this.ssoptimizer$viewThrottleState = null;
        this.ssoptimizer$lastViewMembershipVersion = Integer.MIN_VALUE;
        this.ssoptimizer$inAdvanceContrailFrame = false;
        this.ssoptimizer$viewThrottledThisCall = false;
    }

    @Inject(method = "readResolve()Ljava/lang/Object;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$resetReadResolvedLodState(final CallbackInfoReturnable<Object> cir) {
        ssoptimizer$resetContrailLodState();
    }

    @Inject(
            method = "clone()Lcom/fs/starfarer/campaign/fleet/CampaignFleetView;",
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$resetClonedLodState(final CallbackInfoReturnable<CampaignFleetView> cir) {
        final CampaignFleetView cloned = cir.getReturnValue();
        if (cloned != null && (Object) cloned != this && cloned instanceof FleetViewContrailStateBridge bridge) {
            bridge.ssoptimizer$resetContrailLodState();
        }
    }

}
