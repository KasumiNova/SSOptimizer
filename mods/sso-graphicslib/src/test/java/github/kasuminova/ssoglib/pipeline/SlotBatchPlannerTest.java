package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SlotBatchPlannerTest {

    @Test
    void plansSixteenSlotBatchesWithDeduplicationAndSplitsWhenFull() {
        MrtFrameData data = new MrtFrameData();
        // 每个实例占用 4 个独立纹理，16 槽位恰好容纳 4 个实例；第 5 个实例触发切批
        for (int i = 0; i < 6; i++) {
            int base = i * 4 + 1;
            data.addInstance(
                    base, base + 1, base + 2, base + 3,
                    770, 771,
                    0f, 0f, 10f, 10f, 5f, 5f, 0f,
                    0f, 0f, 1f, 1f, 0xFFFFFFFF,
                    0f, 1.0f, 1.0f);
        }

        SlotBatchPlanner planner = new SlotBatchPlanner();
        planner.plan(data, 0, data.instanceCount(), 16, 1024);

        assertEquals(2, planner.batchCount());
        assertEquals(0, planner.batchStart(0));
        assertEquals(4, planner.batchLength(0));
        assertEquals(16, planner.batchSlotCount(0));

        assertEquals(4, planner.batchStart(1));
        assertEquals(2, planner.batchLength(1));
        assertEquals(8, planner.batchSlotCount(1));

        // 验证第 5 个实例（localIdx=4）在新批中从 0..3 重新分配槽位
        assertEquals(0, SlotBatchPlanner.unpackFirst(planner.packedLo(4)));
        assertEquals(1, SlotBatchPlanner.unpackSecond(planner.packedLo(4)));
        assertEquals(2, SlotBatchPlanner.unpackFirst(planner.packedHi(4)));
        assertEquals(3, SlotBatchPlanner.unpackSecond(planner.packedHi(4)));
        assertEquals(17, planner.batchSlotTexture(1, 0));
        assertEquals(20, planner.batchSlotTexture(1, 3));
    }

    @Test
    void plansThirtyTwoSlotBatchesAndReusesSharedTextures() {
        MrtFrameData data = new MrtFrameData();
        // 8 个实例各有 4 个不同纹理（共 32 纹理），在 32 槽位下应合并为单批
        for (int i = 0; i < 8; i++) {
            int base = i * 4 + 100;
            data.addInstance(
                    base, base + 1, base + 2, base + 3,
                    770, 771,
                    0f, 0f, 10f, 10f, 5f, 5f, 0f,
                    0f, 0f, 1f, 1f, 0xFFFFFFFF,
                    0f, 1.0f, 1.0f);
        }
        // 再加 2 个复用已有纹理且缺失 surf 通道的实例，仍应留在同一批内
        data.addInstance(
                100, 105, 110, 0,
                770, 771,
                0f, 0f, 10f, 10f, 5f, 5f, 0f,
                0f, 0f, 1f, 1f, 0xFFFFFFFF,
                0f, 1.0f, 1.0f);
        data.addInstance(
                128, 0, 0, 0,
                770, 771,
                0f, 0f, 10f, 10f, 5f, 5f, 0f,
                0f, 0f, 1f, 1f, 0xFFFFFFFF,
                0f, -1.0f, 1.0f);

        SlotBatchPlanner planner = new SlotBatchPlanner();
        planner.plan(data, 0, data.instanceCount(), 32, 1024);

        assertEquals(1, planner.batchCount());
        assertEquals(10, planner.batchLength(0));
        assertEquals(32, planner.batchSlotCount(0));

        // 第 9 个实例复用了已有槽位且 surf 为 ABSENT_INDEX
        int s0 = SlotBatchPlanner.unpackFirst(planner.packedLo(8));
        int s1 = SlotBatchPlanner.unpackSecond(planner.packedLo(8));
        int s2 = SlotBatchPlanner.unpackFirst(planner.packedHi(8));
        int s3 = SlotBatchPlanner.unpackSecond(planner.packedHi(8));
        assertEquals(100, planner.batchSlotTexture(0, s0));
        assertEquals(105, planner.batchSlotTexture(0, s1));
        assertEquals(110, planner.batchSlotTexture(0, s2));
        assertEquals(SlotBatchPlanner.ABSENT_INDEX, s3);

        // 第 10 个实例仅 base 有贴图
        assertEquals(SlotBatchPlanner.ABSENT_INDEX, SlotBatchPlanner.unpackSecond(planner.packedLo(9)));
        assertEquals(SlotBatchPlanner.ABSENT_INDEX, SlotBatchPlanner.unpackFirst(planner.packedHi(9)));
        assertEquals(SlotBatchPlanner.ABSENT_INDEX, SlotBatchPlanner.unpackSecond(planner.packedHi(9)));
    }

    @Test
    void respectsMaxBatchInstancesLimitAndSegmentOffset() {
        MrtFrameData data = new MrtFrameData();
        for (int i = 0; i < 10; i++) {
            data.addInstance(
                    7, 8, 9, 10,
                    770, 771,
                    0f, 0f, 10f, 10f, 5f, 5f, 0f,
                    0f, 0f, 1f, 1f, 0xFFFFFFFF,
                    0f, 1.0f, 1.0f);
        }

        SlotBatchPlanner planner = new SlotBatchPlanner();
        planner.plan(data, 3, 7, 16, 3);

        assertEquals(3, planner.batchCount());
        assertEquals(3, planner.batchStart(0));
        assertEquals(3, planner.batchLength(0));
        assertEquals(6, planner.batchStart(1));
        assertEquals(3, planner.batchLength(1));
        assertEquals(9, planner.batchStart(2));
        assertEquals(1, planner.batchLength(2));
        for (int b = 0; b < planner.batchCount(); b++) {
            assertTrue(planner.batchSlotCount(b) <= 4);
        }
    }

}
