package github.kasuminova.ssoptimizer.common.render.entity;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModernEntityPlanAndPrngTest {

    @Test
    void jitterPrngMatchesJavaUtilRandomFloatSequenceBitForBit() {
        final long[] seeds = {0L, 1L, -1L, 0x123456789ABCDEF0L, 987654321012345L};
        for (final long seed : seeds) {
            final Random jdk = new Random(seed);
            final JitterPrng prng = new JitterPrng(seed);
            for (int i = 0; i < 64; i++) {
                assertEquals(jdk.nextFloat(), prng.nextFloat(), 0.0f,
                        "seed=" + seed + ", step=" + i);
            }
        }
    }

    @Test
    void planSkipsEmptyPacksAdjacentLightChunksSortsLptAndPreservesExactSlotOrder() {
        final ModernEntityPlan plan = new ModernEntityPlan(3);
        assertTrue(plan.isEmpty());

        plan.append(2, "skip-0", ModernEntityKind.SKIP, 0);
        plan.append(2, "light-a", ModernEntityKind.PARALLEL_LIGHT, 4);
        plan.append(2, "light-b", ModernEntityKind.PARALLEL_LIGHT, 4);
        plan.append(2, "light-c", ModernEntityKind.PARALLEL_LIGHT, 4);
        plan.append(2, "light-d", ModernEntityKind.PARALLEL_LIGHT, 4); // 第 4 个满 3 拆新槽
        plan.append(2, "serial-1", ModernEntityKind.SAFE_SERIAL, 0);
        plan.append(3, "ship-frigate", ModernEntityKind.PARALLEL_HEAVY, 350);
        plan.append(1, "ship-capital", ModernEntityKind.PARALLEL_HEAVY, 1000);
        plan.append(4, "light-other-layer", ModernEntityKind.PARALLEL_LIGHT, 4);

        assertFalse(plan.isEmpty());
        plan.finalizeInterval();

        // 槽位严格保持原始逻辑顺序：
        // 0: [light-a, light-b, light-c] (weight 12)
        // 1: [light-d] (weight 4)
        // 2: [serial-1] (SAFE_SERIAL)
        // 3: [ship-frigate] (weight 350)
        // 4: [ship-capital] (weight 1000)
        // 5: [light-other-layer] (weight 4)
        assertEquals(6, plan.slotCount());
        assertEquals(ModernEntityPlan.SLOT_PARALLEL, plan.slotType(0));
        assertEquals(3, plan.slotItemCount(0));
        assertEquals(ModernEntityPlan.SLOT_PARALLEL, plan.slotType(1));
        assertEquals(1, plan.slotItemCount(1));
        assertEquals(ModernEntityPlan.SLOT_SAFE_SERIAL, plan.slotType(2));
        assertEquals(ModernEntityPlan.SLOT_PARALLEL, plan.slotType(3));
        assertEquals(ModernEntityPlan.SLOT_PARALLEL, plan.slotType(4));
        assertEquals(ModernEntityPlan.SLOT_PARALLEL, plan.slotType(5));

        // 串行表仅包含槽位 2。
        assertEquals(1, plan.serialTaskCount());
        assertEquals(2, plan.serialSlotAt(0));

        // 并行派发表按权重降序（LPT）：4(1000) -> 3(350) -> 0(12) -> 1(4) -> 5(4)。
        assertEquals(5, plan.parallelTaskCount());
        assertEquals(4, plan.parallelSlotAt(0));
        assertEquals(3, plan.parallelSlotAt(1));
        assertEquals(0, plan.parallelSlotAt(2));
        assertEquals(1, plan.parallelSlotAt(3));
        assertEquals(5, plan.parallelSlotAt(4));

        // 按槽位 0..slotCount-1 遍历还原出的实体顺序必须与原始输入完全一致。
        final List<Object> restored = new ArrayList<>();
        for (int s = 0; s < plan.slotCount(); s++) {
            final int start = plan.slotItemStart(s);
            final int count = plan.slotItemCount(s);
            for (int i = start; i < start + count; i++) {
                restored.add(plan.itemAt(i));
            }
        }
        assertEquals(
                List.of("light-a", "light-b", "light-c", "light-d", "serial-1",
                        "ship-frigate", "ship-capital", "light-other-layer"),
                restored
        );

        assertThrows(IllegalArgumentException.class,
                () -> plan.append(1, "barrier", ModernEntityKind.STRONG_BARRIER, 0));

        plan.reset();
        assertTrue(plan.isEmpty());
        assertEquals(0, plan.slotCount());
        assertEquals(0, plan.parallelTaskCount());
        assertEquals(0, plan.serialTaskCount());
    }

    @Test
    void regionUvMappingRespectsAtlasOffsetAndInset() {
        final float[] plain = ModernSpriteGeometry.computeRegionUv(
                0.25f, 0.5f, 0.5f, 0.25f,
                0.0f, 0.0f, 0.8f, 0.6f,
                false, 0.001f, 0.001f);
        assertEquals(0.25f * 0.8f + 0.001f, plain[0], 1e-6f);
        assertEquals(0.5f * 0.6f + 0.001f, plain[1], 1e-6f);
        assertEquals(0.75f * 0.8f - 0.001f, plain[2], 1e-6f);
        assertEquals(0.75f * 0.6f - 0.001f, plain[3], 1e-6f);

        final float[] atlased = ModernSpriteGeometry.computeRegionUv(
                0.25f, 0.5f, 0.5f, 0.25f,
                0.1f, 0.2f, 0.4f, 0.2f,
                true, 0.0005f, 0.00025f);
        assertEquals(0.1f + 0.25f * 0.4f + 0.0005f, atlased[0], 1e-6f);
        assertEquals(0.2f + 0.5f * 0.2f + 0.00025f, atlased[1], 1e-6f);
        assertEquals(0.1f + 0.75f * 0.4f - 0.0005f, atlased[2], 1e-6f);
        assertEquals(0.2f + 0.75f * 0.2f - 0.00025f, atlased[3], 1e-6f);
    }

    @Test
    void brightnessMatchScaleDarkensOnlyWhenShipIsDarkerThanCover() {
        assertEquals(0.5f, ShipModernEncoder.computeBrightnessMatchScale(0.4f, 0.8f), 1e-6f);
        assertEquals(1.0f, ShipModernEncoder.computeBrightnessMatchScale(0.8f, 0.8f), 1e-6f);
        assertEquals(1.0f, ShipModernEncoder.computeBrightnessMatchScale(0.95f, 0.5f), 1e-6f);
        assertEquals(1.0f, ShipModernEncoder.computeBrightnessMatchScale(0.5f, 0.0f), 1e-6f);
    }

    @Test
    void lightChunkSplitsByWeightBudgetBeforeItemCountLimit() {
        final ModernEntityPlan plan = new ModernEntityPlan(32, 64);
        for (int i = 0; i < 10; i++) {
            plan.append(3, "missile-" + i, ModernEntityKind.PARALLEL_LIGHT, 16);
        }
        plan.finalizeInterval();
        // 10 * 16 = 160，按权重上限 64 切分为 4 + 4 + 2 三块
        assertEquals(3, plan.parallelTaskCount());
        assertEquals(4, plan.slotItemCount(0));
        assertEquals(4, plan.slotItemCount(1));
        assertEquals(2, plan.slotItemCount(2));
        assertEquals(160, plan.totalParallelWeight());
    }

    @Test
    void adjacentSafeSerialItemsCoalesceAcrossLayersAndSplitAroundParallelItems() {
        final ModernEntityPlan plan = new ModernEntityPlan(32, 64);
        plan.append(1, "ray-1", ModernEntityKind.SAFE_SERIAL, 0);
        plan.append(1, "ray-2", ModernEntityKind.SAFE_SERIAL, 0);
        plan.append(2, "beam-1", ModernEntityKind.SAFE_SERIAL, 0);
        plan.append(2, "ship-1", ModernEntityKind.PARALLEL_HEAVY, 350);
        plan.append(2, "ray-3", ModernEntityKind.SAFE_SERIAL, 0);
        plan.append(3, "arc-1", ModernEntityKind.SAFE_SERIAL, 0);
        plan.finalizeInterval();

        assertEquals(3, plan.slotCount());
        assertEquals(2, plan.serialTaskCount());
        assertEquals(1, plan.parallelTaskCount());
        assertEquals(350, plan.totalParallelWeight());

        assertEquals(ModernEntityPlan.SLOT_SAFE_SERIAL, plan.slotType(0));
        assertEquals(0, plan.slotItemStart(0));
        assertEquals(3, plan.slotItemCount(0));
        assertEquals(1, plan.itemLayerOrdinalAt(0));
        assertEquals(1, plan.itemLayerOrdinalAt(1));
        assertEquals(2, plan.itemLayerOrdinalAt(2));

        assertEquals(ModernEntityPlan.SLOT_PARALLEL, plan.slotType(1));
        assertEquals(3, plan.slotItemStart(1));
        assertEquals(1, plan.slotItemCount(1));

        assertEquals(ModernEntityPlan.SLOT_SAFE_SERIAL, plan.slotType(2));
        assertEquals(4, plan.slotItemStart(2));
        assertEquals(2, plan.slotItemCount(2));

        final List<Object> restored = new ArrayList<>();
        for (int s = 0; s < plan.slotCount(); s++) {
            final int start = plan.slotItemStart(s);
            final int count = plan.slotItemCount(s);
            for (int i = start; i < start + count; i++) {
                restored.add(plan.itemAt(i));
            }
        }
        assertEquals(List.of("ray-1", "ray-2", "beam-1", "ship-1", "ray-3", "arc-1"), restored);
    }

    @Test
    void ballisticSortByTextureIdIsStableAndAscending() {
        final int[] indices = {10, 11, 12, 13, 14, 15};
        final int[] texIds = {30, 10, 30, 20, 10, 20};
        BallisticProjectileEncoder.sortByTextureId(indices, texIds, indices.length);
        assertArrayEquals(new int[] {10, 10, 20, 20, 30, 30}, texIds);
        assertArrayEquals(new int[] {11, 14, 13, 15, 10, 12}, indices);
    }

}
