package github.kasuminova.ssomagiclib.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TrailBatchPlannerTest {

    @Test
    void groupsByBlendModeAndSplitsWhenUniqueTexturesExceedSlotLimit() {
        TrailFrameData data = new TrailFrameData();
        data.reset(0.0f, 0.0f, 1000.0f, 1000.0f, true);

        // 混合模式 A (770, 771): 纹理 10, 20, 10, 30, 40（slotLimit=2 应拆成 2 批：[10, 20] 和 [30, 40]）
        // 混合模式 B (770, 1): 纹理 99, 0（无纹理槽位应为 -1，不占用纹理槽）
        addDummyTrail(data, 3, 770, 771, 10); // idx 0, 2 quads
        addDummyTrail(data, 4, 770, 1, 99);   // idx 1, 3 quads
        addDummyTrail(data, 2, 770, 771, 20); // idx 2, 1 quad
        addDummyTrail(data, 5, 770, 771, 10); // idx 3, 4 quads (复用 slot 0)
        addDummyTrail(data, 3, 770, 1, 0);    // idx 4, 2 quads (无纹理 slot=-1)
        addDummyTrail(data, 2, 770, 771, 30); // idx 5, 1 quad (触发拆批)
        addDummyTrail(data, 3, 770, 771, 40); // idx 6, 2 quads

        TrailBatchPlanner planner = new TrailBatchPlanner();
        planner.plan(data, 2);

        assertEquals(3, data.batchCount());
        assertEquals(15, data.totalMaxQuads());

        // Batch 0: (770, 771), 3 trails (idx 0, 2, 3), slots [10, 20]
        assertEquals(770, data.batchBlendSrc(0));
        assertEquals(771, data.batchBlendDst(0));
        assertEquals(0, data.batchOrderStart(0));
        assertEquals(3, data.batchOrderCount(0));
        assertEquals(2, data.batchSlotCount(0));
        assertEquals(10, data.batchSlotTexturesArray()[data.batchSlotOffset(0)]);
        assertEquals(20, data.batchSlotTexturesArray()[data.batchSlotOffset(0) + 1]);
        assertEquals(0, data.orderedTexSlot(0));
        assertEquals(1, data.orderedTexSlot(1));
        assertEquals(0, data.orderedTexSlot(2));

        // Batch 1: (770, 771), 2 trails (idx 5, 6), slots [30, 40]
        assertEquals(3, data.batchOrderStart(1));
        assertEquals(2, data.batchOrderCount(1));
        assertEquals(2, data.batchSlotCount(1));
        assertEquals(30, data.batchSlotTexturesArray()[data.batchSlotOffset(1)]);
        assertEquals(40, data.batchSlotTexturesArray()[data.batchSlotOffset(1) + 1]);

        // Batch 2: (770, 1), 2 trails (idx 1, 4), slots [99]
        assertEquals(770, data.batchBlendSrc(2));
        assertEquals(1, data.batchBlendDst(2));
        assertEquals(5, data.batchOrderStart(2));
        assertEquals(2, data.batchOrderCount(2));
        assertEquals(1, data.batchSlotCount(2));
        assertEquals(99, data.batchSlotTexturesArray()[data.batchSlotOffset(2)]);
        assertEquals(0, data.orderedTexSlot(5));
        assertEquals(-1, data.orderedTexSlot(6));

        // 校验 quadBase 连续且无重叠
        int expectedBase = 0;
        for (int o = 0; o < data.trailCount(); o++) {
            assertEquals(expectedBase, data.orderedQuadBase(o));
            expectedBase += data.trailPartCount(data.orderedTrailIdx(o)) - 1;
        }
        assertEquals(15, expectedBase);
    }

    private static void addDummyTrail(TrailFrameData data, int partCount, int src, int dst, int texId) {
        int start = data.reserveParts(partCount);
        for (int i = 0; i < partCount; i++) {
            data.setPart(start + i, i * 10.0f, 0.0f, 5.0f, 1.0f, 0.0f, 0xFFFFFF, 1.0f, 100.0f);
        }
        data.addTrail(start, partCount, src, dst, texId, 0.0f, 0.0f, false);
    }

}
