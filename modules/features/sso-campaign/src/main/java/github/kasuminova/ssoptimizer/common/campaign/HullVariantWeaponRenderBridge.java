package github.kasuminova.ssoptimizer.common.campaign;

import org.jspecify.annotations.Nullable;

public interface HullVariantWeaponRenderBridge {

    ResolvedCampaignWeaponSlot[] ssoptimizer$getResolvedCampaignWeaponSlots(boolean renderAll, @Nullable String hullId);

    void ssoptimizer$invalidateWeaponRenderCache();

}
