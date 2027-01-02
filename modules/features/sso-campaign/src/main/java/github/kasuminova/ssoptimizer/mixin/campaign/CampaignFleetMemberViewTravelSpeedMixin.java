package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.fleet.CampaignFleetView;
import github.kasuminova.ssoptimizer.common.campaign.FleetViewTravelSpeedBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(targets = GameMixinSignatures.CampaignFleetMemberView.TARGET_CLASS, remap = false)
public abstract class CampaignFleetMemberViewTravelSpeedMixin {

    @Redirect(
            method = GameMixinSignatures.CampaignFleetMemberView.ADVANCE,
            at = @At(
                    value = "INVOKE",
                    target = GameMixinSignatures.CampaignFleetMemberView.FLEET_GET_TRAVEL_SPEED_TARGET
            ),
            remap = false
    )
    private float ssoptimizer$reuseFleetTravelSpeed(final CampaignFleet fleet,
                                                    final float amount,
                                                    final CampaignFleetView view) {
        if (view instanceof FleetViewTravelSpeedBridge bridge) {
            return bridge.ssoptimizer$getFrameTravelSpeed(fleet);
        }
        return fleet.getTravelSpeed();
    }

}
