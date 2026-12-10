package github.kasuminova.ssoptimizer.mixin.econ;

import com.fs.starfarer.campaign.econ.reach.ReachEconomy;
import github.kasuminova.ssoptimizer.common.campaign.econ.EconomyLocationBridge;
import github.kasuminova.ssoptimizer.common.campaign.econ.ReachEconomyLocationBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(targets = GameMixinSignatures.Economy.TARGET_CLASS, remap = false)
public abstract class EconomyLocationCacheMixin implements EconomyLocationBridge {
    @Shadow
    private ReachEconomy econ;

    @Redirect(
            method = GameMixinSignatures.Economy.ADVANCE,
            at = @At(value = "INVOKE",
                    target = GameMixinSignatures.Economy.SET_LOCATION_CACHE_NEEDS_UPDATE_TARGET),
            remap = false)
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
