package github.kasuminova.sectorbench.combat;

import com.fs.starfarer.api.combat.ShipAPI;
import github.kasuminova.sectorbench.metrics.HullQuotaPlanner.HullBucket;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

public final class RosterPools {

    private final Map<HullBucket, List<String>> pools;

    private final int totalCount;

    public RosterPools(List<String> capitals,
                       List<String> cruisers,
                       List<String> destroyers,
                       List<String> frigates) {
        EnumMap<HullBucket, List<String>> map = new EnumMap<>(HullBucket.class);
        map.put(HullBucket.CAPITAL, List.copyOf(capitals));
        map.put(HullBucket.CRUISER, List.copyOf(cruisers));
        map.put(HullBucket.DESTROYER, List.copyOf(destroyers));
        map.put(HullBucket.FRIGATE, List.copyOf(frigates));
        this.pools = map;
        this.totalCount = capitals.size() + cruisers.size() + destroyers.size() + frigates.size();
    }

    public List<String> variantsFor(HullBucket bucket) {
        return pools.getOrDefault(bucket, List.of());
    }

    public int totalCount() {
        return totalCount;
    }

    public List<String> samplePreview(int maxCount) {
        List<String> preview = new ArrayList<>(maxCount);
        int cursor = 0;
        HullBucket[] order = {HullBucket.FRIGATE, HullBucket.DESTROYER, HullBucket.CRUISER, HullBucket.CAPITAL};
        while (preview.size() < maxCount && cursor < 16) {
            boolean addedAny = false;
            for (HullBucket bucket : order) {
                List<String> list = variantsFor(bucket);
                if (cursor < list.size() && preview.size() < maxCount) {
                    preview.add(list.get(cursor));
                    addedAny = true;
                }
            }
            if (!addedAny) {
                break;
            }
            cursor++;
        }
        return preview;
    }

    public static HullBucket bucketOf(ShipAPI.@Nullable HullSize hullSize) {
        if (hullSize == null) {
            return HullBucket.FRIGATE;
        }
        return switch (hullSize) {
            case CAPITAL_SHIP -> HullBucket.CAPITAL;
            case CRUISER -> HullBucket.CRUISER;
            case DESTROYER -> HullBucket.DESTROYER;
            default -> HullBucket.FRIGATE;
        };
    }

}
