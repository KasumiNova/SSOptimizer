package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.campaign.fleet.CampaignFleetView;
import com.fs.starfarer.campaign.fleet.ContrailEngineV2;
import github.kasuminova.ssoptimizer.common.render.campaign.CampaignContrailFrame;
import github.kasuminova.ssoptimizer.common.render.campaign.FleetViewContrailStateBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(CampaignFleetView.class)
public abstract class CampaignFleetViewMixin implements FleetViewContrailStateBridge {
    @Unique
    private transient CampaignContrailFrame.LodThrottleState ssoptimizer$contrailLodState;

    @Redirect(
            method = "advance",
            at = @At(value = "INVOKE", target = GameMixinSignatures.CampaignFleetView.CONTRAIL_ADVANCE_TARGET),
            remap = false)
    private void ssoptimizer$advanceContrailsIfNeeded(final ContrailEngineV2 contrails,
                                                      final float amount) {
        final CampaignFleetView self = (CampaignFleetView) (Object) this;
        CampaignContrailFrame.LodThrottleState state = this.ssoptimizer$contrailLodState;
        if (state == null) {
            state = new CampaignContrailFrame.LodThrottleState();
            this.ssoptimizer$contrailLodState = state;
        }
        CampaignContrailFrame.advanceContrailsIfNeeded(
                contrails, amount,
                self.getFleet().getLocation(),
                Global.getSector() != null ? Global.getSector().getViewport() : null,
                state);
    }

    @Redirect(
            method = "renderContrails",
            at = @At(value = "INVOKE", target = GameMixinSignatures.CampaignFleetView.CONTRAIL_RENDER_TARGET),
            remap = false)
    private void ssoptimizer$renderContrailsIfNeeded(final ContrailEngineV2 contrails,
                                                     final float alphaMult) {
        final CampaignFleetView self = (CampaignFleetView) (Object) this;
        CampaignContrailFrame.renderContrailsIfNeeded(
                contrails, alphaMult,
                self.getFleet().getLocation(),
                Global.getSector().getViewport());
    }

    @Override
    public void ssoptimizer$resetContrailLodState() {
        this.ssoptimizer$contrailLodState = null;
    }

    @Inject(method = "clone()Lcom/fs/starfarer/campaign/fleet/CampaignFleetView;",
            at = @At("RETURN"), remap = false)
    private void ssoptimizer$resetClonedLodState(final CallbackInfoReturnable<CampaignFleetView> cir) {
        final CampaignFleetView cloned = cir.getReturnValue();
        if (cloned != null && (Object) cloned != this && cloned instanceof FleetViewContrailStateBridge bridge) {
            bridge.ssoptimizer$resetContrailLodState();
        }
    }
}