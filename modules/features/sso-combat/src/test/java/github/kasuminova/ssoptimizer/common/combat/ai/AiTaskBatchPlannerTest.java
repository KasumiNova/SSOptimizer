package github.kasuminova.ssoptimizer.common.combat.ai;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiTaskBatchPlannerTest {

    private record Item(String id, int weight) implements AiTaskBatchPlanner.WeightedItem {
    }

    @Test
    void sortWeightedPrefixDescendingHandlesSmallAndLargeCountsWithoutTouchingTail() {
        final List<Item> small = new ArrayList<>(List.of(
                new Item("frigate", 10),
                new Item("capital", 90),
                new Item("destroyer", 30),
                new Item("cruiser", 60),
                new Item("tail-untouched", 999)));

        AiTaskBatchPlanner.sortWeightedPrefixDescending(small, 4);

        assertEquals(List.of("capital", "cruiser", "destroyer", "frigate", "tail-untouched"),
                small.stream().map(Item::id).toList());

        final List<Item> large = new ArrayList<>(50);
        for (int i = 0; i < 45; i++) {
            large.add(new Item("n-" + i, (i * 17) % 45));
        }
        large.add(new Item("tail", 1000));

        AiTaskBatchPlanner.sortWeightedPrefixDescending(large, 45);

        for (int i = 1; i < 45; i++) {
            assertTrue(large.get(i - 1).weight() >= large.get(i).weight(),
                    "大批量前缀必须保持降序: index " + i);
        }
        assertEquals("tail", large.get(45).id(), "有效前缀之后的池槽位不得被排序改动");
    }

    @Test
    void groupByIdentityKeyPreservesOrderAndDistinguishesDistinctEqualInstances() {
        final String wingA = new String("wing");
        final String wingB = new String("wing");
        final List<String> keys = new ArrayList<>();
        keys.add(wingA);
        keys.add(wingB);
        keys.add(wingA);
        keys.add(null);
        keys.add(wingB);
        keys.add(null);

        final List<String> values = List.of("a1", "b1", "a2", "n1", "b2", "n2");
        final List<List<String>> groups = AiTaskBatchPlanner.groupByIdentityKey(keys, values);

        assertEquals(4, groups.size());
        assertEquals(List.of("a1", "a2"), groups.get(0));
        assertEquals(List.of("b1", "b2"), groups.get(1));
        assertEquals(List.of("n1"), groups.get(2));
        assertEquals(List.of("n2"), groups.get(3));
    }

    @Test
    void computeMissileBatchCountSplitsByFixedChunkSize() {
        assertEquals(0, AiTaskBatchPlanner.computeMissileBatchCount(0));
        assertEquals(1, AiTaskBatchPlanner.computeMissileBatchCount(1));
        assertEquals(1, AiTaskBatchPlanner.computeMissileBatchCount(AiTaskBatchPlanner.MISSILE_BATCH_SIZE));
        assertEquals(2, AiTaskBatchPlanner.computeMissileBatchCount(AiTaskBatchPlanner.MISSILE_BATCH_SIZE + 1));
        assertEquals(2, AiTaskBatchPlanner.computeMissileBatchCount(AiTaskBatchPlanner.MISSILE_BATCH_SIZE * 2));
        assertEquals(3, AiTaskBatchPlanner.computeMissileBatchCount(AiTaskBatchPlanner.MISSILE_BATCH_SIZE * 2 + 1));
    }

    @Test
    void assembleDispatchOrderPlacesHeavyShipsThenLargestWingsThenMissileBatches() {
        final List<Item> ships = List.of(
                new Item("frigate", 20),
                new Item("capital", 96),
                new Item("cruiser", 64));
        final List<Item> wings = List.of(
                new Item("wing-small", 2),
                new Item("wing-full", 5));
        final List<String> missileBatches = List.of("missile-batch-0", "missile-batch-1");

        final List<Object> ordered = AiTaskBatchPlanner.assembleDispatchOrder(ships, wings, missileBatches);

        assertEquals(List.of(
                        new Item("capital", 96),
                        new Item("cruiser", 64),
                        new Item("frigate", 20),
                        new Item("wing-full", 5),
                        new Item("wing-small", 2),
                        "missile-batch-0",
                        "missile-batch-1"),
                ordered);
    }
}
