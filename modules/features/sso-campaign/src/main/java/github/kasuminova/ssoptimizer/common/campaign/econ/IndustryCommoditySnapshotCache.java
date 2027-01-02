package github.kasuminova.ssoptimizer.common.campaign.econ;

import com.fs.starfarer.api.campaign.econ.MutableCommodityQuantity;
import com.fs.starfarer.api.combat.MutableStat;
import github.kasuminova.ssoptimizer.common.combat.StatMutationBridge;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 缓存单侧产业商品映射表（supply 或 demand）中数量大于 0 的条目快照。
 * 每次查询返回独立的新 ArrayList，避免调用方修改返回值影响缓存。
 */
public final class IndustryCommoditySnapshotCache {

    private @Nullable Map<String, MutableCommodityQuantity> cachedMap;

    private int     cachedMapSize = -1;
    private boolean dirty         = true;

    private MutableCommodityQuantity @Nullable [] cachedEntries;
    private StatMutationBridge @Nullable []       cachedStats;

    private int @Nullable [] cachedGenerations;

    private @Nullable ArrayList<MutableCommodityQuantity> cachedPositive;

    public List<MutableCommodityQuantity> getPositive(final Map<String, MutableCommodityQuantity> map) {
        if (map.isEmpty()) {
            if (this.cachedMap != null || !this.dirty) {
                reset();
            }
            return new ArrayList<>(0);
        }

        final int size = map.size();
        if (!this.dirty && map == this.cachedMap && size == this.cachedMapSize) {
            final MutableCommodityQuantity[] entries = this.cachedEntries;
            final StatMutationBridge[] stats = this.cachedStats;
            final int[] gens = this.cachedGenerations;
            if (entries != null && stats != null && gens != null) {
                boolean valid = true;
                for (int i = 0; i < size; i++) {
                    if (stats[i].ssoptimizer$getMutationGeneration() != gens[i]) {
                        valid = false;
                        break;
                    }
                }
                if (valid) {
                    return copyPositive(this.cachedPositive);
                }
                return refreshFromEntries(map, size, entries, stats, gens);
            }
        }

        return rebuildFromMap(map, size);
    }

    public void markDirty() {
        this.dirty = true;
    }

    public void reset() {
        this.cachedMap = null;
        this.cachedMapSize = -1;
        this.dirty = true;
        this.cachedEntries = null;
        this.cachedStats = null;
        this.cachedGenerations = null;
        this.cachedPositive = null;
    }

    private List<MutableCommodityQuantity> refreshFromEntries(final Map<String, MutableCommodityQuantity> map,
                                                              final int size,
                                                              final MutableCommodityQuantity[] entries,
                                                              final StatMutationBridge[] stats,
                                                              final int[] gens) {
        this.dirty = true;
        final ArrayList<MutableCommodityQuantity> positive = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            final MutableCommodityQuantity quantity = entries[i];
            final MutableStat stat = quantity.getQuantity();
            if (stat != stats[i]) {
                return rebuildFromMap(map, size);
            }
            if (stat.getModifiedValue() > 0f) {
                positive.add(quantity);
            }
            gens[i] = stats[i].ssoptimizer$getMutationGeneration();
        }
        this.cachedPositive = positive.isEmpty() ? null : positive;
        this.dirty = false;
        return copyPositive(this.cachedPositive);
    }

    private List<MutableCommodityQuantity> rebuildFromMap(final Map<String, MutableCommodityQuantity> map,
                                                          final int size) {
        this.dirty = true;
        final ArrayList<MutableCommodityQuantity> positive = new ArrayList<>(size);
        final MutableCommodityQuantity[] existingEntries = this.cachedEntries;
        final MutableCommodityQuantity[] entries = existingEntries != null && existingEntries.length == size
                ? existingEntries
                : new MutableCommodityQuantity[size];
        final StatMutationBridge[] existingStats = this.cachedStats;
        final StatMutationBridge[] stats = existingStats != null && existingStats.length == size
                ? existingStats
                : new StatMutationBridge[size];
        final int[] existingGens = this.cachedGenerations;
        final int[] gens = existingGens != null && existingGens.length == size
                ? existingGens
                : new int[size];

        boolean cacheable = true;
        int index = 0;
        for (final MutableCommodityQuantity quantity : map.values()) {
            final MutableStat stat = quantity.getQuantity();
            if (stat.getModifiedValue() > 0f) {
                positive.add(quantity);
            }
            if (cacheable) {
                if (index < size && stat instanceof StatMutationBridge bridge) {
                    entries[index] = quantity;
                    stats[index] = bridge;
                    gens[index] = bridge.ssoptimizer$getMutationGeneration();
                    index++;
                } else {
                    cacheable = false;
                }
            }
        }

        if (!cacheable || index != size) {
            reset();
            return positive.isEmpty() ? new ArrayList<>(0) : positive;
        }

        this.cachedMap = map;
        this.cachedMapSize = size;
        this.cachedEntries = entries;
        this.cachedStats = stats;
        this.cachedGenerations = gens;
        this.cachedPositive = positive.isEmpty() ? null : positive;
        this.dirty = false;
        return copyPositive(this.cachedPositive);
    }

    private static List<MutableCommodityQuantity> copyPositive(final @Nullable ArrayList<MutableCommodityQuantity> positive) {
        if (positive == null || positive.isEmpty()) {
            return new ArrayList<>(0);
        }
        // ArrayList(Collection) 对 ArrayList 入参直接复用 toArray() 的单次拷贝结果，不再二次复制。
        return new ArrayList<>(positive);
    }

}
