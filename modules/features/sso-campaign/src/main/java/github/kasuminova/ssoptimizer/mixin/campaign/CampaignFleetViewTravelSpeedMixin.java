package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.fleet.CampaignFleetView;
import github.kasuminova.ssoptimizer.common.campaign.FleetViewTravelSpeedBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = GameMixinSignatures.CampaignFleetView.TARGET_CLASS, remap = false)
public abstract class CampaignFleetViewTravelSpeedMixin implements FleetViewTravelSpeedBridge {

    @Unique
    private transient boolean ssoptimizer$reenteringTravelSpeed;
    @Unique
    private transient boolean ssoptimizer$inAdvance;
    @Unique
    private transient boolean ssoptimizer$hasFrameTravelSpeed;
    @Unique
    private transient float   ssoptimizer$frameTravelSpeed;

    @Inject(
            method = GameMixinSignatures.CampaignFleetView.ADVANCE,
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void ssoptimizer$wrapAdvanceTravelSpeedScope(final float amount, final CallbackInfo ci) {
        if (this.ssoptimizer$reenteringTravelSpeed) {
            return;
        }
        this.ssoptimizer$reenteringTravelSpeed = true;
        this.ssoptimizer$inAdvance = true;
        this.ssoptimizer$hasFrameTravelSpeed = false;
        try {
            ((CampaignFleetView) (Object) this).advance(amount);
        } finally {
            this.ssoptimizer$reenteringTravelSpeed = false;
            this.ssoptimizer$inAdvance = false;
            this.ssoptimizer$hasFrameTravelSpeed = false;
        }
        ci.cancel();
    }

    @Override
    public float ssoptimizer$getFrameTravelSpeed(final CampaignFleet fleet) {
        if (!this.ssoptimizer$inAdvance) {
            return fleet.getTravelSpeed();
        }
        if (!this.ssoptimizer$hasFrameTravelSpeed) {
            this.ssoptimizer$frameTravelSpeed = fleet.getTravelSpeed();
            this.ssoptimizer$hasFrameTravelSpeed = true;
        }
        return this.ssoptimizer$frameTravelSpeed;
    }

}
