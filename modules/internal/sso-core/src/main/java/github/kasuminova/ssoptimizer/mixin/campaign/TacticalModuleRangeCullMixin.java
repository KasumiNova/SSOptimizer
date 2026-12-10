package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.settings.StarfarerSettings;
import github.kasuminova.ssoptimizer.common.campaign.TacticalRangeCull;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(targets = GameMixinSignatures.TacticalModule.TARGET_CLASS, remap = false)
public abstract class TacticalModuleRangeCullMixin {
    @Shadow
    private CampaignFleet fleet;

    @Redirect(
            method = GameMixinSignatures.TacticalModule.ADVANCE,
            at = @At(value = "INVOKE",
                    target = GameMixinSignatures.TacticalModule.FLEET_GET_FLEET_POINTS_TARGET,
                    ordinal = 0),
            remap = false)
    private int ssoptimizer$cullOutOfSensorRangeBeforeFleetPoints(final CampaignFleet other) {
        if (other.hasSensorProfile()
                && (StarfarerSettings.isCampaignSensorsOn() || !this.fleet.isPlayerFleet())) {
            final LocationAPI selfLoc = this.fleet.getContainingLocation();
            final LocationAPI otherLoc = other.getContainingLocation();
            if (otherLoc != selfLoc) {
                return 0;
            }
            final Vector2f selfPos = this.fleet.getLocation();
            final Vector2f otherPos = other.getLocation();
            if (TacticalRangeCull.isOutOfMaxSensorRange(
                    selfPos.x, selfPos.y, this.fleet.getRadius(),
                    otherPos.x, otherPos.y, other.getRadius(),
                    StarfarerSettings.getSensorRangeMaxForLocation(otherLoc),
                    other.getExtendedDetectedAtRange())) {
                return 0;
            }
        }
        return other.getFleetPoints();
    }
}
