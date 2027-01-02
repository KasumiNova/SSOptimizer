package github.kasuminova.ssoptimizer.common.campaign;

public interface HullVariantWeaponRenderBridge {

    ResolvedCampaignWeaponSlot[] ssoptimizer$getResolvedCampaignWeaponSlots(boolean renderAll, String hullId);

    void ssoptimizer$invalidateWeaponRenderCache();

}
