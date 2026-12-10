package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.fleet.CampaignFleetMemberView;
import github.kasuminova.ssoptimizer.common.render.campaign.CampaignContrailFrame;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(CampaignFleetMemberView.class)
public abstract class CampaignFleetMemberViewContrailLodMixin {
    @Redirect(
            method = GameMixinSignatures.CampaignFleetMemberView.ADVANCE,
            at = @At(value = "INVOKE",
                    target = GameMixinSignatures.CampaignFleetMemberView.FLEET_IS_IN_CURRENT_LOCATION_TARGET),
            remap = false)
    private boolean ssoptimizer$cullOffscreenContrailEmission(final CampaignFleet fleet) {
        if (!fleet.isInCurrentLocation()) {
            return false;
        }
        final SectorAPI sector = Global.getSector();
        if (sector == null) {
            return true;
        }
        return CampaignContrailFrame.isNearViewportForContrails(fleet.getLocation(), sector.getViewport());
    }
}
