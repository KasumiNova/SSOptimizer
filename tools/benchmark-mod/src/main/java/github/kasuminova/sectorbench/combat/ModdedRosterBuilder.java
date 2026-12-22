package github.kasuminova.sectorbench.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import github.kasuminova.sectorbench.metrics.HullQuotaPlanner.HullBucket;
import org.apache.log4j.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

public final class ModdedRosterBuilder {
    private static final Logger LOG = Global.getLogger(ModdedRosterBuilder.class);

    private ModdedRosterBuilder() {
    }

    public static RosterPools build(long seed, boolean includeRestricted) {
        List<String> allIds = new ArrayList<>(Global.getSettings().getAllVariantIds());
        Collections.sort(allIds);

        Map<String, ShipVariantAPI> variantByHull = new LinkedHashMap<>();
        for (String variantId : allIds) {
            if (variantId == null || variantId.isBlank()) {
                continue;
            }
            ShipVariantAPI variant;
            try {
                variant = Global.getSettings().getVariant(variantId);
            } catch (RuntimeException e) {
                LOG.debug("跳过无法解析的变体: " + variantId, e);
                continue;
            }
            if (!isEligibleCombatVariant(variant, includeRestricted)) {
                continue;
            }
            String hullId = variant.getHullSpec().getHullId();
            if (hullId != null && !hullId.isBlank() && !variantByHull.containsKey(hullId)) {
                variantByHull.put(hullId, variant);
            }
        }

        if (variantByHull.isEmpty()) {
            LOG.warn("未扫描到可用模组战斗变体，回退到原版固定编队");
            return VanillaRoster.pools();
        }

        EnumMap<HullBucket, List<String>> grouped = new EnumMap<>(HullBucket.class);
        for (HullBucket bucket : HullBucket.values()) {
            grouped.put(bucket, new ArrayList<>());
        }
        for (ShipVariantAPI variant : variantByHull.values()) {
            HullBucket bucket = RosterPools.bucketOf(variant.getHullSpec().getHullSize());
            grouped.get(bucket).add(variant.getHullVariantId());
        }

        for (HullBucket bucket : HullBucket.values()) {
            List<String> list = grouped.get(bucket);
            Collections.sort(list);
            Collections.shuffle(list, new Random(seed ^ (0x9E3779B97F4A7C15L * (bucket.index() + 1L))));
        }

        RosterPools pools = new RosterPools(
                grouped.get(HullBucket.CAPITAL),
                grouped.get(HullBucket.CRUISER),
                grouped.get(HullBucket.DESTROYER),
                grouped.get(HullBucket.FRIGATE));

        LOG.info("SectorBench 混战船池构建完成: 扫描变体 " + allIds.size()
                + " 个，纳入唯一战斗船体 " + pools.totalCount()
                + " 种 [主 " + pools.variantsFor(HullBucket.CAPITAL).size()
                + " / 巡 " + pools.variantsFor(HullBucket.CRUISER).size()
                + " / 驱 " + pools.variantsFor(HullBucket.DESTROYER).size()
                + " / 护 " + pools.variantsFor(HullBucket.FRIGATE).size()
                + "] (seed=" + seed + ")");
        return pools;
    }

    private static boolean isEligibleCombatVariant(ShipVariantAPI variant, boolean includeRestricted) {
        if (variant == null
                || variant.isEmptyHullVariant()
                || variant.isFighter()
                || variant.isStation()
                || variant.isCivilian()) {
            return false;
        }
        ShipHullSpecAPI hull = variant.getHullSpec();
        if (hull == null) {
            return false;
        }
        ShipAPI.HullSize size = hull.getHullSize();
        if (size == null || size == ShipAPI.HullSize.FIGHTER || size == ShipAPI.HullSize.DEFAULT) {
            return false;
        }
        if (hull.getFleetPoints() <= 0) {
            return false;
        }
        if (!includeRestricted && (hull.hasTag(Tags.RESTRICTED) || variant.hasTag(Tags.RESTRICTED))) {
            return false;
        }
        EnumSet<ShipHullSpecAPI.ShipTypeHints> hints = hull.getHints();
        if (hints != null) {
            if (hints.contains(ShipHullSpecAPI.ShipTypeHints.STATION)
                    || hints.contains(ShipHullSpecAPI.ShipTypeHints.MODULE)
                    || hints.contains(ShipHullSpecAPI.ShipTypeHints.UNDER_PARENT)
                    || hints.contains(ShipHullSpecAPI.ShipTypeHints.HIDE_IN_CODEX)
                    || hints.contains(ShipHullSpecAPI.ShipTypeHints.CIVILIAN)) {
                return false;
            }
        }
        return true;
    }
}
