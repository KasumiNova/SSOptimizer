package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.loading.specs.HullModSpec;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import github.kasuminova.ssoptimizer.common.campaign.HullVariantCampaignModsBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.List;

@Mixin(targets = GameMixinSignatures.CampaignFleet.TARGET_CLASS, remap = false)
public abstract class CampaignFleetHullModFilterMixin {
    @Redirect(
            method = GameMixinSignatures.CampaignFleet.ADVANCE,
            at = @At(value = "INVOKE", target = GameMixinSignatures.HullVariantSpec.GET_ALL_MODS_TARGET),
            remap = false)
    private List<HullModSpec> ssoptimizer$getActiveCampaignHullMods(final HullVariantSpec variant) {
        if (variant instanceof HullVariantCampaignModsBridge bridge) {
            return bridge.ssoptimizer$getCampaignAdvanceMods();
        }
        return variant.getAllMods();
    }
}
