package github.kasuminova.ssoptimizer.common.campaign.econ;

import com.fs.starfarer.api.campaign.econ.MutableCommodityQuantity;
import com.fs.starfarer.api.combat.MutableStat;
import github.kasuminova.ssoptimizer.common.combat.StatMutationBridge;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IndustryCommoditySnapshotCacheTest {

    @Test
    void emptyMapReturnsIndependentEmptyListsAndNullMapThrows() {
        final IndustryCommoditySnapshotCache cache = new IndustryCommoditySnapshotCache();

        assertThrows(NullPointerException.class, () -> invokeGetPositiveWithNull(cache));

        final Map<String, MutableCommodityQuantity> empty = new LinkedHashMap<>();
        final List<MutableCommodityQuantity> fromEmpty = cache.getPositive(empty);
        assertTrue(fromEmpty.isEmpty());
        fromEmpty.add(new MutableCommodityQuantity("food"));
        final List<MutableCommodityQuantity> secondEmpty = cache.getPositive(empty);
        assertTrue(secondEmpty.isEmpty());
        assertNotSame(fromEmpty, secondEmpty);
    }

    @Test
    void cachesMultipleEntriesWithoutRescanningAndReturnsIndependentCopies() {
        final IndustryCommoditySnapshotCache cache = new IndustryCommoditySnapshotCache();
        final CountingLinkedHashMap map = new CountingLinkedHashMap();
        final List<TrackedMutableStat> stats = new ArrayList<>();
        final List<MutableCommodityQuantity> expectedPositive = new ArrayList<>();

        for (int i = 0; i < 16; i++) {
            final String id = "commodity_" + i;
            final float baseValue = (i % 4 == 0) ? 0f : (i + 1);
            final TrackedMutableStat stat = new TrackedMutableStat(baseValue);
            final MutableCommodityQuantity quantity = new StubCommodityQuantity(id, stat);
            map.put(id, quantity);
            stats.add(stat);
            if (baseValue > 0f) {
                expectedPositive.add(quantity);
            }
        }

        final List<MutableCommodityQuantity> first = cache.getPositive(map);
        assertEquals(12, first.size());
        assertEquals(expectedPositive, first);
        assertEquals(1, map.valuesCallCount);
        for (final TrackedMutableStat stat : stats) {
            assertEquals(1, stat.modifiedValueReadCount);
        }

        first.clear();
        first.add(new MutableCommodityQuantity("mutated"));

        final List<MutableCommodityQuantity> second = cache.getPositive(map);
        assertNotSame(first, second);
        assertEquals(expectedPositive, second);
        assertEquals(1, map.valuesCallCount);
        for (final TrackedMutableStat stat : stats) {
            assertEquals(1, stat.modifiedValueReadCount);
        }
    }

    @Test
    void refreshesAutomaticallyWhenStatGenerationChanges() {
        final IndustryCommoditySnapshotCache cache = new IndustryCommoditySnapshotCache();
        final CountingLinkedHashMap map = new CountingLinkedHashMap();

        final TrackedMutableStat foodStat = new TrackedMutableStat(3f);
        final TrackedMutableStat oreStat = new TrackedMutableStat(0f);
        final MutableCommodityQuantity food = new StubCommodityQuantity("food", foodStat);
        final MutableCommodityQuantity ore = new StubCommodityQuantity("ore", oreStat);
        map.put("food", food);
        map.put("ore", ore);

        assertEquals(List.of(food), cache.getPositive(map));
        assertEquals(1, map.valuesCallCount);

        oreStat.setValueAndBump(5f);
        assertEquals(List.of(food, ore), cache.getPositive(map));
        assertEquals(1, map.valuesCallCount);

        foodStat.setValueAndBump(-1f);
        oreStat.setValueAndBump(0f);
        final List<MutableCommodityQuantity> emptyPositive = cache.getPositive(map);
        assertTrue(emptyPositive.isEmpty());
        assertEquals(1, map.valuesCallCount);

        final int foodReadsBeforeHit = foodStat.modifiedValueReadCount;
        final int oreReadsBeforeHit = oreStat.modifiedValueReadCount;
        assertTrue(cache.getPositive(map).isEmpty());
        assertEquals(foodReadsBeforeHit, foodStat.modifiedValueReadCount);
        assertEquals(oreReadsBeforeHit, oreStat.modifiedValueReadCount);
    }

    @Test
    void rebuildsWhenMapSizeOrReferenceOrDirtyFlagChanges() {
        final IndustryCommoditySnapshotCache cache = new IndustryCommoditySnapshotCache();
        final CountingLinkedHashMap firstMap = new CountingLinkedHashMap();

        final TrackedMutableStat foodStat = new TrackedMutableStat(4f);
        final MutableCommodityQuantity food = new StubCommodityQuantity("food", foodStat);
        firstMap.put("food", food);
        assertEquals(List.of(food), cache.getPositive(firstMap));
        assertEquals(1, firstMap.valuesCallCount);

        final TrackedMutableStat fuelStat = new TrackedMutableStat(2f);
        final MutableCommodityQuantity fuel = new StubCommodityQuantity("fuel", fuelStat);
        firstMap.put("fuel", fuel);
        assertEquals(List.of(food, fuel), cache.getPositive(firstMap));
        assertEquals(2, firstMap.valuesCallCount);

        cache.markDirty();
        assertEquals(List.of(food, fuel), cache.getPositive(firstMap));
        assertEquals(3, firstMap.valuesCallCount);

        firstMap.clear();
        assertTrue(cache.getPositive(firstMap).isEmpty());

        final TrackedMutableStat metalsStat = new TrackedMutableStat(6f);
        final TrackedMutableStat suppliesStat = new TrackedMutableStat(3f);
        final MutableCommodityQuantity metals = new StubCommodityQuantity("metals", metalsStat);
        final MutableCommodityQuantity supplies = new StubCommodityQuantity("supplies", suppliesStat);
        firstMap.put("metals", metals);
        firstMap.put("supplies", supplies);
        assertEquals(List.of(metals, supplies), cache.getPositive(firstMap));

        final CountingLinkedHashMap secondMap = new CountingLinkedHashMap();
        secondMap.put("food", food);
        secondMap.put("fuel", fuel);
        assertEquals(List.of(food, fuel), cache.getPositive(secondMap));
        assertEquals(1, secondMap.valuesCallCount);
    }

    @Test
    void fallsBackWithoutCachingStaleResultWhenStatLacksBridge() {
        final IndustryCommoditySnapshotCache cache = new IndustryCommoditySnapshotCache();
        final CountingLinkedHashMap map = new CountingLinkedHashMap();

        final MutableStat plainStat = new MutableStat(2f);
        final MutableCommodityQuantity plainQuantity = new StubCommodityQuantity("organics", plainStat);
        map.put("organics", plainQuantity);

        assertEquals(List.of(plainQuantity), cache.getPositive(map));
        assertEquals(1, map.valuesCallCount);

        plainStat.modifyFlat("test_mod", -2f);
        assertTrue(cache.getPositive(map).isEmpty());
        assertEquals(2, map.valuesCallCount);

        plainStat.unmodifyFlat("test_mod");
        assertEquals(List.of(plainQuantity), cache.getPositive(map));
        assertEquals(3, map.valuesCallCount);

        final Map<String, MutableCommodityQuantity> nullEntryMap = new LinkedHashMap<>();
        nullEntryMap.put("null_entry", null);
        assertThrows(NullPointerException.class, () -> cache.getPositive(nullEntryMap));

        final Map<String, MutableCommodityQuantity> nullStatMap = new LinkedHashMap<>();
        nullStatMap.put("broken", new StubCommodityQuantity("broken", null));
        assertThrows(NullPointerException.class, () -> cache.getPositive(nullStatMap));
    }

    @SuppressWarnings("NullAway") // 刻意传入 null 以验证运行期空参访问抛出 NullPointerException
    private static void invokeGetPositiveWithNull(final IndustryCommoditySnapshotCache cache) {
        cache.getPositive(null);
    }

    private static final class CountingLinkedHashMap extends LinkedHashMap<String, MutableCommodityQuantity> {

        private int valuesCallCount;

        @Override
        public Collection<MutableCommodityQuantity> values() {
            this.valuesCallCount++;
            return super.values();
        }

    }

    private static final class StubCommodityQuantity extends MutableCommodityQuantity {

        private final @Nullable MutableStat customStat;

        private StubCommodityQuantity(final String commodityId, final @Nullable MutableStat customStat) {
            super(commodityId);
            this.customStat = customStat;
        }

        @Override
        public @Nullable MutableStat getQuantity() {
            return this.customStat;
        }

    }

    private static final class TrackedMutableStat extends MutableStat implements StatMutationBridge {

        private int generation;
        private int modifiedValueReadCount;

        private TrackedMutableStat(final float base) {
            super(base);
        }

        private void setValueAndBump(final float value) {
            setBaseValue(value);
            this.generation = (this.generation + 1) & 0xFFFF;
        }

        @Override
        public float getModifiedValue() {
            this.modifiedValueReadCount++;
            return super.getModifiedValue();
        }

        @Override
        public int ssoptimizer$getMutationGeneration() {
            return this.generation;
        }

    }

}
