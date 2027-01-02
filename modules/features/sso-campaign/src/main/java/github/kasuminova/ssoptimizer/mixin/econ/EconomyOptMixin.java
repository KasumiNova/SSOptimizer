package github.kasuminova.ssoptimizer.mixin.econ;

import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.campaign.econ.reach.ReachEconomy;
import github.kasuminova.ssoptimizer.common.campaign.econ.EconomyLocationBridge;
import github.kasuminova.ssoptimizer.common.campaign.econ.MarketAdvanceThrottleBridge;
import github.kasuminova.ssoptimizer.common.campaign.econ.MarketAdvanceThrottleHelper;
import github.kasuminova.ssoptimizer.common.campaign.econ.ReachEconomyLocationBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(targets = GameMixinSignatures.Economy.TARGET_CLASS, remap = false)
public abstract class EconomyOptMixin implements EconomyLocationBridge {

    @Shadow
    private @Nullable ReachEconomy econ;

    @Redirect(
            method = GameMixinSignatures.Economy.ADVANCE,
            at = @At(value = "INVOKE", target = GameMixinSignatures.Economy.MARKET_ADVANCE_TARGET),
            remap = false
    )
    private void ssoptimizer$advanceMarket(final MarketAPI market, final float amount) {
        // 产业和市场条件可修改全局航线与脚本列表，必须在战役线程按原顺序推进。
        if (market instanceof MarketAdvanceThrottleBridge bridge) {
            MarketAdvanceThrottleHelper.advanceThrottled(bridge, amount);
        } else {
            market.advance(amount);
        }
    }

    @Redirect(
            method = GameMixinSignatures.Economy.ADVANCE,
            at = @At(value = "INVOKE", target = GameMixinSignatures.Economy.SET_LOCATION_CACHE_NEEDS_UPDATE_TARGET),
            remap = false
    )
    private void ssoptimizer$checkDynamicLocationsInsteadOfForceDirty(final ReachEconomy target,
                                                                      final boolean needsUpdate) {
        if (needsUpdate && target instanceof ReachEconomyLocationBridge bridge) {
            bridge.ssoptimizer$markLocationDirtyIfDynamicMoved();
        } else {
            target.setLocationCacheNeedsUpdate(needsUpdate);
        }
    }

    @Override
    public void ssoptimizer$markLocationMapDirty() {
        if (this.econ instanceof ReachEconomyLocationBridge bridge) {
            bridge.ssoptimizer$markLocationDirty();
        } else if (this.econ != null) {
            this.econ.setLocationCacheNeedsUpdate(true);
        }
    }

}
