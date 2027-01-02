package github.kasuminova.ssoptimizer.common.campaign;

import com.fs.starfarer.loading.specs.HullModSpec;
import com.fs.starfarer.loading.specs.ShipHullSpec;

import java.util.List;

public final class HullVariantSpecCacheState {

    // 绑定宿主实例，防止 HullVariantSpec 浅拷贝后与原实例共享缓存。
    public final Object owner;

    public List<HullModSpec> campaignAdvanceMods;

    public int cachedHullModSize         = -1;
    public int cachedCampaignModsVersion = -1;
    public int cachedDModCount           = -1;
    public int cachedDModHullModSize     = -1;
    public int cachedDModVersion         = -1;

    public ResolvedCampaignWeaponSlot[] allWeaponRenderSlots;
    public ResolvedCampaignWeaponSlot[] decorativeWeaponRenderSlots;

    public String       missingWeaponSlotId;
    public ShipHullSpec cachedWeaponHullSpec;
    public int          cachedWeaponCount = -1;

    public HullVariantSpecCacheState(final Object owner) {
        this.owner = owner;
    }

}
