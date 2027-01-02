package github.kasuminova.ssoptimizer.common.campaign;

import com.fs.starfarer.loading.specs.HullModSpec;
import com.fs.starfarer.loading.specs.ShipHullSpec;
import org.jspecify.annotations.Nullable;

import java.util.List;

public final class HullVariantSpecCacheState {

    // 绑定宿主实例，防止 HullVariantSpec 浅拷贝后与原实例共享缓存。
    public final Object owner;

    public @Nullable List<HullModSpec> campaignAdvanceMods;

    public int cachedHullModSize         = -1;
    public int cachedCampaignModsVersion = -1;
    public int cachedDModCount           = -1;
    public int cachedDModHullModSize     = -1;
    public int cachedDModVersion         = -1;

    public ResolvedCampaignWeaponSlot @Nullable [] allWeaponRenderSlots;
    public ResolvedCampaignWeaponSlot @Nullable [] decorativeWeaponRenderSlots;

    public @Nullable String       missingWeaponSlotId;
    public @Nullable ShipHullSpec cachedWeaponHullSpec;

    public int cachedWeaponCount = -1;

    public HullVariantSpecCacheState(final Object owner) {
        this.owner = owner;
    }

}
