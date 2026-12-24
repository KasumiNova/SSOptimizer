package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MrtFrameDataTest {

    @Test
    void segmentsMergeWhenStateMatchesAndSplitOnBlendOrNormSurfChange() {
        MrtFrameData data = new MrtFrameData();
        data.configureFrame(-100f, -200f, 800f, 600f, 1920, 1080, true);

        data.setWriteNormSurf(true);
        addDummy(data, 1, 770, 771, 0.5f);
        addDummy(data, 2, 770, 771, 0.5f);
        addDummy(data, 3, 770, 1, 0.5f);
        data.setWriteNormSurf(false);
        addDummy(data, 4, 770, 1, 0.5f);
        addDummy(data, 5, 770, 1, 0.5f);
        addDummy(data, 0, 770, 771, 0.5f);

        assertEquals(5, data.instanceCount());
        assertEquals(3, data.segmentCount());

        assertEquals(0, data.segStart(0));
        assertEquals(2, data.segCount(0));
        assertEquals(770, data.segBlendSrc(0));
        assertEquals(771, data.segBlendDst(0));
        assertTrue(data.segWriteNormSurf(0));
        assertEquals(MrtFrameData.NO_STENCIL, data.segStencilIndex(0));

        assertEquals(2, data.segStart(1));
        assertEquals(1, data.segCount(1));
        assertEquals(770, data.segBlendSrc(1));
        assertEquals(1, data.segBlendDst(1));
        assertTrue(data.segWriteNormSurf(1));
        assertEquals(MrtFrameData.NO_STENCIL, data.segStencilIndex(1));

        assertEquals(3, data.segStart(2));
        assertEquals(2, data.segCount(2));
        assertEquals(770, data.segBlendSrc(2));
        assertEquals(1, data.segBlendDst(2));
        assertFalse(data.segWriteNormSurf(2));
        assertEquals(MrtFrameData.NO_STENCIL, data.segStencilIndex(2));
    }

    @Test
    void inlineStencilMasksSplitSegmentsAndGrowCleanly() {
        MrtFrameData data = new MrtFrameData();
        float[] triA = {0f, 0f, 10f, 0f, 0f, 10f};
        float[] triB = {0f, 0f, 20f, 0f, 0f, 20f};

        addDummy(data, 10, 770, 771, 0.5f);
        int s0 = data.addStencilMask(triA, 100f, 200f, 0.5f);
        addDummyWithStencil(data, s0, 11, 770, 771, 0.5f);
        int s1 = data.addStencilMask(triB, 300f, 400f, 1.25f);
        addDummyWithStencil(data, s1, 12, 770, 771, 0.5f);
        addDummy(data, 13, 770, 771, 0.5f);
        addDummy(data, 14, 770, 771, 0.5f);

        assertEquals(5, data.instanceCount());
        assertEquals(4, data.segmentCount());
        assertEquals(2, data.stencilCount());

        assertEquals(MrtFrameData.NO_STENCIL, data.segStencilIndex(0));
        assertEquals(1, data.segCount(0));
        assertEquals(0, data.segStencilIndex(1));
        assertEquals(1, data.segCount(1));
        assertEquals(1, data.segStencilIndex(2));
        assertEquals(1, data.segCount(2));
        assertEquals(MrtFrameData.NO_STENCIL, data.segStencilIndex(3));
        assertEquals(2, data.segCount(3));

        assertSame(triA, data.stencilTrisXy(0));
        assertEquals(100f, data.stencilShipX(0));
        assertEquals(200f, data.stencilShipY(0));
        assertEquals(0.5f, data.stencilShipFacingRad(0));
        assertSame(triB, data.stencilTrisXy(1));

        for (int i = 0; i < 32; i++) {
            int idx = data.addStencilMask(triA, i, i * 2f, 0.1f * i);
            addDummyWithStencil(data, idx, 100 + i, 770, 771, 0.5f);
        }
        assertEquals(34, data.stencilCount());
        assertEquals(33, data.segStencilIndex(data.segmentCount() - 1));
    }

    @Test
    void growsBeyondInitialCapacityAndResetsCleanlyThroughPool() {
        MrtFrameData.Pool pool = new MrtFrameData.Pool();
        MrtFrameData data = pool.acquire();

        int total = 1500;
        for (int i = 0; i < total; i++) {
            data.setWriteNormSurf((i % 20) < 10);
            addDummy(data, i + 1, 770, (i % 50 == 0) ? 1 : 771, (i % 2 == 0) ? 0.7f : -1.0f);
        }
        int sIdx = data.addStencilMask(new float[]{0f, 0f, 1f, 0f, 0f, 1f}, 5f, 6f, 0.2f);
        addDummyWithStencil(data, sIdx, 9999, 770, 771, 0.5f);

        assertEquals(total + 1, data.instanceCount());
        assertEquals(1, data.baseTex(0));
        assertEquals(total, data.baseTex(total - 1));
        assertEquals(0, data.normTex(1));
        assertEquals(-1.0f, data.oneMinusFlatness(1));
        assertEquals(1, data.stencilCount());

        pool.recycle(data);
        MrtFrameData reused = pool.acquire();
        assertSame(data, reused);
        assertTrue(reused.isEmpty());
        assertEquals(0, reused.segmentCount());
        assertEquals(0, reused.stencilCount());
        assertNull(reused.stencilTrisXy(0));
        assertTrue(reused.isWriteNormSurf());
        assertFalse(reused.clearBeforeRender());
    }

    @Test
    void packRgbaUnorm8ClampsAndPreservesLittleEndianOrder() {
        int packed = MrtFrameData.packRgbaUnorm8(-0.2f, 0.5f, 1.5f, 1.0f);
        assertEquals(0, packed & 0xFF);
        assertEquals(128, (packed >>> 8) & 0xFF);
        assertEquals(255, (packed >>> 16) & 0xFF);
        assertEquals(255, (packed >>> 24) & 0xFF);
    }

    private static void addDummy(MrtFrameData data, int baseTex, int src, int dst, float flatness) {
        data.addInstance(
                baseTex, baseTex + 1000, baseTex + 2000, 0,
                src, dst,
                10f, 20f, 32f, 64f, 16f, 32f,
                45f,
                0f, 0f, 1f, 1f,
                0xFFFFFFFF,
                45f, flatness, 1.0f);
    }

    private static void addDummyWithStencil(MrtFrameData data, int stencilIdx, int baseTex,
                                            int src, int dst, float flatness) {
        data.addInstanceWithStencil(
                stencilIdx,
                baseTex, baseTex + 1000, baseTex + 2000, 0,
                src, dst,
                10f, 20f, 32f, 64f, 16f, 32f,
                45f,
                0f, 0f, 1f, 1f,
                0xFFFFFFFF,
                45f, flatness, 1.0f);
    }
}
