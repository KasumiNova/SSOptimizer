package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.combat.ShipVariantAPI;
import github.kasuminova.ssoptimizer.common.campaign.HullVariantCampaignModsBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = GameMixinSignatures.DModManager.TARGET_CLASS, remap = false)
public abstract class DModManagerCacheMixin {

    @Inject(
            method = GameMixinSignatures.DModManager.GET_NUM_DMODS,
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private static void ssoptimizer$useCachedDModCount(final @Nullable ShipVariantAPI variant,
                                                       final CallbackInfoReturnable<Integer> cir) {
        if (variant instanceof HullVariantCampaignModsBridge bridge) {
            cir.setReturnValue(bridge.ssoptimizer$getDModCount());
        }
    }

}
