package github.kasuminova.ssoptimizer.mixin.econ;

import com.fs.starfarer.api.campaign.econ.MarketAPI;
import github.kasuminova.ssoptimizer.common.campaign.econ.MarketAdvanceThrottleBridge;
import github.kasuminova.ssoptimizer.common.campaign.econ.MarketAdvanceThrottleHelper;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(targets = GameMixinSignatures.BaseCampaignEntity.TARGET_CLASS, remap = false)
public abstract class BaseCampaignEntityPlanetMarketMixin {
    @Redirect(
            method = GameMixinSignatures.BaseCampaignEntity.ADVANCE,
            at = @At(value = "INVOKE", target = GameMixinSignatures.Economy.MARKET_ADVANCE_TARGET),
            remap = false)
    private void ssoptimizer$throttlePlanetConditionMarketAdvance(final MarketAPI market, final float amount) {
        if (market instanceof MarketAdvanceThrottleBridge bridge) {
            MarketAdvanceThrottleHelper.advanceThrottled(bridge, amount);
        } else {
            market.advance(amount);
        }
    }
}
