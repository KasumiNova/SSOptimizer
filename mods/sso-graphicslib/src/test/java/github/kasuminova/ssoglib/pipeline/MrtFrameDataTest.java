package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

    @Test
    void appendFromMatchesSequentialRecordingWithBoundaryMergeAndStencilOffset() {
        float[] tri0 = {0f, 0f, 10f, 0f, 0f, 10f};
        float[] tri1 = {1f, 2f, 20f, 2f, 1f, 20f};
        float[] tri2 = {-5f, 0f, 5f, 0f, 0f, 8f};

        MrtFrameData expected = new MrtFrameData();
        expected.setWriteNormSurf(true);
        addTagged(expected, MrtFrameData.NO_STENCIL, 1, 770, 771, 0.4f);
        int expS0 = expected.addStencilMask(tri0, 10f, 20f, 0.1f);
        addTagged(expected, expS0, 2, 770, 771, 0.5f);
        addTagged(expected, MrtFrameData.NO_STENCIL, 3, 770, 771, 0.6f);
        // 切片 1 开始，与前一段同状态无模板，应合并为同一段
        addTagged(expected, MrtFrameData.NO_STENCIL, 4, 770, 771, 0.7f);
        expected.setWriteNormSurf(false);
        addTagged(expected, MrtFrameData.NO_STENCIL, 5, 770, 1, -1.0f);
        int expS1 = expected.addStencilMask(tri1, 30f, 40f, 0.2f);
        addTagged(expected, expS1, 6, 770, 771, 0.8f);
        // 切片 2 开始，首段带模板，不得与前一个模板段合并
        int expS2 = expected.addStencilMask(tri2, 50f, 60f, 0.3f);
        addTagged(expected, expS2, 7, 770, 771, 0.9f);
        expected.setWriteNormSurf(true);
        addTagged(expected, MrtFrameData.NO_STENCIL, 8, 770, 771, 0.3f);

        MrtFrameData merged = new MrtFrameData();
        merged.setWriteNormSurf(true);
        addTagged(merged, MrtFrameData.NO_STENCIL, 1, 770, 771, 0.4f);
        int mS0 = merged.addStencilMask(tri0, 10f, 20f, 0.1f);
        addTagged(merged, mS0, 2, 770, 771, 0.5f);
        addTagged(merged, MrtFrameData.NO_STENCIL, 3, 770, 771, 0.6f);

        MrtFrameData slice1 = new MrtFrameData();
        slice1.setWriteNormSurf(true);
        addTagged(slice1, MrtFrameData.NO_STENCIL, 4, 770, 771, 0.7f);
        slice1.setWriteNormSurf(false);
        addTagged(slice1, MrtFrameData.NO_STENCIL, 5, 770, 1, -1.0f);
        int s1S0 = slice1.addStencilMask(tri1, 30f, 40f, 0.2f);
        addTagged(slice1, s1S0, 6, 770, 771, 0.8f);

        MrtFrameData emptySlice = new MrtFrameData();
        emptySlice.setWriteNormSurf(false);

        MrtFrameData slice2 = new MrtFrameData();
        slice2.setWriteNormSurf(false);
        int s2S0 = slice2.addStencilMask(tri2, 50f, 60f, 0.3f);
        addTagged(slice2, s2S0, 7, 770, 771, 0.9f);
        slice2.setWriteNormSurf(true);
        addTagged(slice2, MrtFrameData.NO_STENCIL, 8, 770, 771, 0.3f);

        merged.appendFrom(slice1);
        merged.appendFrom(emptySlice);
        merged.appendFrom(null);
        merged.appendFrom(slice2);

        assertFrameEquals(expected, merged);
    }

    @Test
    void appendFromGrowsAcrossMultipleLargeSlicesAndRejectsSelfAppend() {
        MrtFrameData dst = new MrtFrameData();
        MrtFrameData expected = new MrtFrameData();
        float[] tri = {0f, 0f, 1f, 0f, 0f, 1f};

        MrtFrameData[] slices = new MrtFrameData[4];
        for (int s = 0; s < slices.length; s++) {
            slices[s] = new MrtFrameData();
            for (int i = 0; i < 300; i++) {
                int id = s * 300 + i + 1;
                boolean writeNs = (id % 7) != 0;
                int dstBlend = (id % 11) == 0 ? 1 : 771;
                slices[s].setWriteNormSurf(writeNs);
                expected.setWriteNormSurf(writeNs);
                if (id % 80 == 0) {
                    int sIdx = slices[s].addStencilMask(tri, id, id * 2f, id * 0.01f);
                    int eIdx = expected.addStencilMask(tri, id, id * 2f, id * 0.01f);
                    addTagged(slices[s], sIdx, id, 770, dstBlend, 0.5f);
                    addTagged(expected, eIdx, id, 770, dstBlend, 0.5f);
                } else {
                    addTagged(slices[s], MrtFrameData.NO_STENCIL, id, 770, dstBlend, (id % 3 == 0) ? -1.0f : 0.6f);
                    addTagged(expected, MrtFrameData.NO_STENCIL, id, 770, dstBlend, (id % 3 == 0) ? -1.0f : 0.6f);
                }
            }
        }

        dst.reserveAdditional(1200, 200, 20);
        for (MrtFrameData slice : slices) {
            dst.appendFrom(slice);
        }
        assertFrameEquals(expected, dst);
        assertThrows(IllegalArgumentException.class, () -> dst.appendFrom(dst));
    }

    private static void addTagged(MrtFrameData data, int stencilIdx, int id, int src, int dst, float flatness) {
        data.addInstanceWithStencil(
                stencilIdx,
                id, id + 1000, id + 2000, id + 3000,
                src, dst,
                id * 1.5f, id * 2.5f, 32f + id, 64f + id, 16f, 32f,
                id * 0.25f,
                0.1f, 0.2f, 0.8f, 0.7f,
                0xFF000000 | id,
                id * 0.5f, flatness, 0.75f);
    }

    private static void assertFrameEquals(MrtFrameData expected, MrtFrameData actual) {
        assertEquals(expected.instanceCount(), actual.instanceCount());
        assertEquals(expected.segmentCount(), actual.segmentCount());
        assertEquals(expected.stencilCount(), actual.stencilCount());
        assertEquals(expected.isWriteNormSurf(), actual.isWriteNormSurf());

        for (int i = 0; i < expected.instanceCount(); i++) {
            assertEquals(expected.baseTex(i), actual.baseTex(i));
            assertEquals(expected.matTex(i), actual.matTex(i));
            assertEquals(expected.normTex(i), actual.normTex(i));
            assertEquals(expected.surfTex(i), actual.surfTex(i));
            assertEquals(expected.pivotX(i), actual.pivotX(i));
            assertEquals(expected.pivotY(i), actual.pivotY(i));
            assertEquals(expected.width(i), actual.width(i));
            assertEquals(expected.height(i), actual.height(i));
            assertEquals(expected.centerX(i), actual.centerX(i));
            assertEquals(expected.centerY(i), actual.centerY(i));
            assertEquals(expected.spriteAngleDeg(i), actual.spriteAngleDeg(i));
            assertEquals(expected.normAngleDeg(i), actual.normAngleDeg(i));
            assertEquals(expected.texX(i), actual.texX(i));
            assertEquals(expected.texY(i), actual.texY(i));
            assertEquals(expected.texW(i), actual.texW(i));
            assertEquals(expected.texH(i), actual.texH(i));
            assertEquals(expected.packedMatRgba(i), actual.packedMatRgba(i));
            assertEquals(expected.oneMinusFlatness(i), actual.oneMinusFlatness(i));
            assertEquals(expected.normSurfAlpha(i), actual.normSurfAlpha(i));
        }

        for (int s = 0; s < expected.segmentCount(); s++) {
            assertEquals(expected.segStart(s), actual.segStart(s));
            assertEquals(expected.segCount(s), actual.segCount(s));
            assertEquals(expected.segBlendSrc(s), actual.segBlendSrc(s));
            assertEquals(expected.segBlendDst(s), actual.segBlendDst(s));
            assertEquals(expected.segWriteNormSurf(s), actual.segWriteNormSurf(s));
            assertEquals(expected.segStencilIndex(s), actual.segStencilIndex(s));
        }

        for (int k = 0; k < expected.stencilCount(); k++) {
            assertSame(expected.stencilTrisXy(k), actual.stencilTrisXy(k));
            assertEquals(expected.stencilShipX(k), actual.stencilShipX(k));
            assertEquals(expected.stencilShipY(k), actual.stencilShipY(k));
            assertEquals(expected.stencilShipFacingRad(k), actual.stencilShipFacingRad(k));
        }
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
