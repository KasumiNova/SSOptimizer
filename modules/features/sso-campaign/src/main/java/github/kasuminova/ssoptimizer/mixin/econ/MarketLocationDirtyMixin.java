package github.kasuminova.ssoptimizer.mixin.econ;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import github.kasuminova.ssoptimizer.common.campaign.econ.EconomyLocationBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = GameMixinSignatures.Market.TARGET_CLASS, remap = false)
public abstract class MarketLocationDirtyMixin {
    @Inject(method = "setPrimaryEntity(Lcom/fs/starfarer/api/campaign/SectorEntityToken;)V",
            at = @At("RETURN"), remap = false)
    private void ssoptimizer$markEconomyLocationDirty(final SectorEntityToken entity, final CallbackInfo ci) {
        final SectorAPI sector = Global.getSector();
        final EconomyAPI economy = sector != null ? sector.getEconomy() : null;
        if (economy instanceof EconomyLocationBridge bridge) {
            bridge.ssoptimizer$markLocationMapDirty();
        }
    }
}
