package github.kasuminova.sectorbench.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import github.kasuminova.sectorbench.metrics.HullQuotaPlanner.HullBucket;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

public final class ModdedRosterBuilder {

    private ModdedRosterBuilder() {
    }

    public static RosterPools build(long seed, boolean includeRestricted, int maxFleetPoints) {
        Logger log = Global.getLogger(ModdedRosterBuilder.class);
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
                log.debug("跳过无法解析的变体: " + variantId, e);
                continue;
            }
            if (!isEligibleCombatVariant(variant, includeRestricted, maxFleetPoints)) {
                continue;
            }
            String hullId = variant.getHullSpec().getHullId();
            if (hullId != null && !hullId.isBlank() && !variantByHull.containsKey(hullId)) {
                variantByHull.put(hullId, variant);
            }
        }

        if (variantByHull.isEmpty()) {
            log.warn("未扫描到可用模组战斗变体，回退到原版固定编队");
            return VanillaRoster.pools();
        }

        EnumMap<HullBucket, List<String>> grouped = new EnumMap<>(HullBucket.class);
        for (HullBucket bucket : HullBucket.values()) {
            grouped.put(bucket, new ArrayList<>());
        }
        for (ShipVariantAPI variant : variantByHull.values()) {
            HullBucket bucket = RosterPools.bucketOf(variant.getHullSpec().getHullSize());
            grouped.computeIfAbsent(bucket, ignored -> new ArrayList<>()).add(variant.getHullVariantId());
        }

        for (HullBucket bucket : HullBucket.values()) {
            List<String> list = grouped.computeIfAbsent(bucket, ignored -> new ArrayList<>());
            Collections.sort(list);
            Collections.shuffle(list, new Random(seed ^ (0x9E3779B97F4A7C15L * (bucket.index() + 1L))));
        }

        RosterPools pools = new RosterPools(
                grouped.getOrDefault(HullBucket.CAPITAL, List.of()),
                grouped.getOrDefault(HullBucket.CRUISER, List.of()),
                grouped.getOrDefault(HullBucket.DESTROYER, List.of()),
                grouped.getOrDefault(HullBucket.FRIGATE, List.of()));

        log.info("SectorBench 混战船池构建完成: 扫描变体 " + allIds.size()
                + " 个，纳入唯一战斗船体 " + pools.totalCount()
                + " 种 [主 " + pools.variantsFor(HullBucket.CAPITAL).size()
                + " / 巡 " + pools.variantsFor(HullBucket.CRUISER).size()
                + " / 驱 " + pools.variantsFor(HullBucket.DESTROYER).size()
                + " / 护 " + pools.variantsFor(HullBucket.FRIGATE).size()
                + "] (seed=" + seed
                + ", maxFP=" + (maxFleetPoints > 0 ? maxFleetPoints : "unlimited") + ")");
        return pools;
    }

    static boolean isFleetPointsWithinLimit(int fleetPoints, int maxFleetPoints) {
        if (fleetPoints <= 0) {
            return false;
        }
        return maxFleetPoints <= 0 || fleetPoints <= maxFleetPoints;
    }

    private static boolean isEligibleCombatVariant(@Nullable ShipVariantAPI variant, boolean includeRestricted, int maxFleetPoints) {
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
        if (!isFleetPointsWithinLimit(hull.getFleetPoints(), maxFleetPoints)) {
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
