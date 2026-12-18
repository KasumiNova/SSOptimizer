package github.kasuminova.ssoptimizer.mixin.econ;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.campaign.BaseLocation;
import github.kasuminova.ssoptimizer.common.campaign.LocationEntityIdIndexBridge;
import github.kasuminova.ssoptimizer.common.campaign.econ.EconomyLocationBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = GameMixinSignatures.BaseCampaignEntity.TARGET_CLASS, remap = false)
public abstract class BaseCampaignEntityLocationDirtyMixin {
    @Shadow
    private BaseLocation containingLocation;
    @Shadow
    private MarketAPI market;

    @Inject(method = "setContainingLocation(Lcom/fs/starfarer/api/campaign/LocationAPI;)V",
            at = @At("HEAD"), remap = false)
    private void ssoptimizer$markEconomyLocationDirtyOnMove(final LocationAPI newLocation,
                                                            final CallbackInfo ci) {
        if (this.market == null || this.containingLocation == newLocation) {
            return;
        }
        final SectorAPI sector = Global.getSector();
        final EconomyAPI economy = sector != null ? sector.getEconomy() : null;
        if (economy instanceof EconomyLocationBridge bridge) {
            bridge.ssoptimizer$markLocationMapDirty();
        }
    }

    @Inject(method = "setId(Ljava/lang/String;)V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$invalidateLocationIdIndexOnRename(final String id, final CallbackInfo ci) {
        if (this.containingLocation instanceof LocationEntityIdIndexBridge bridge) {
            bridge.ssoptimizer$invalidateEntityIdIndex();
        }
    }
}
