package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MrtSliceWorkspaceTest {

    @Test
    void planWeightedSlicesRespectsThresholdsAndWorkerCaps() {
        MrtSliceWorkspace ws = new MrtSliceWorkspace();

        assertEquals(0, ws.planWeightedSlices(0, 8));

        int belowShipThreshold = MrtSliceWorkspace.PARALLEL_SHIP_THRESHOLD - 1;
        int[] weights = ws.ensureShipWeightBuffer(belowShipThreshold);
        for (int i = 0; i < belowShipThreshold; i++) {
            weights[i] = 20;
        }
        assertEquals(1, ws.planWeightedSlices(belowShipThreshold, 8));
        assertEquals(0, ws.sliceStart(0));
        assertEquals(belowShipThreshold, ws.sliceEnd(0));

        int smallWeightItems = MrtSliceWorkspace.PARALLEL_SHIP_THRESHOLD;
        weights = ws.ensureShipWeightBuffer(smallWeightItems);
        for (int i = 0; i < smallWeightItems; i++) {
            weights[i] = 1;
        }
        assertEquals(1, ws.planWeightedSlices(smallWeightItems, 8));

        int manyItems = 100;
        weights = ws.ensureShipWeightBuffer(manyItems);
        for (int i = 0; i < manyItems; i++) {
            weights[i] = 20;
        }
        assertEquals(1, ws.planWeightedSlices(manyItems, 1));
        assertEquals(1, ws.planWeightedSlices(manyItems, 0));
        int slicesFor2Workers = ws.planWeightedSlices(manyItems, 2);
        assertEquals(4, slicesFor2Workers);
        int slicesFor16Workers = ws.planWeightedSlices(manyItems, 16);
        assertEquals(MrtSliceWorkspace.MAX_SLICES, slicesFor16Workers);
    }

    @Test
    void weightedPartitionCoversContiguouslyAndBalancesSkewedShipWeights() {
        MrtSliceWorkspace ws = new MrtSliceWorkspace();
        int shipCount = 80;
        int[] weights = ws.ensureShipWeightBuffer(shipCount);
        for (int i = 0; i < 8; i++) {
            weights[i] = 40;
        }
        for (int i = 8; i < shipCount; i++) {
            weights[i] = 2;
        }

        int slices = ws.planWeightedSlices(shipCount, 4);
        assertTrue(slices >= 4 && slices <= 8);

        int prevEnd = 0;
        int maxSliceWeight = 0;
        int minSliceWeight = Integer.MAX_VALUE;
        for (int s = 0; s < slices; s++) {
            int start = ws.sliceStart(s);
            int end = ws.sliceEnd(s);
            assertEquals(prevEnd, start);
            assertTrue(end > start);
            int sliceWeight = 0;
            for (int i = start; i < end; i++) {
                sliceWeight += weights[i];
            }
            maxSliceWeight = Math.max(maxSliceWeight, sliceWeight);
            minSliceWeight = Math.min(minSliceWeight, sliceWeight);
            prevEnd = end;
        }
        assertEquals(shipCount, prevEnd);
        assertTrue(maxSliceWeight <= 80, "skewed capital ships should not pile into one slice, got " + maxSliceWeight);
        assertTrue(minSliceWeight >= 40, "light fighter slices should be grouped, got " + minSliceWeight);
    }

    @Test
    void detachSliceFramesIntoPreservesOrderSkipsEmptyAndRecycles() {
        MrtSliceWorkspace ws = new MrtSliceWorkspace();
        MrtFrameData.Pool pool = new MrtFrameData.Pool();
        ws.acquireSliceFrames(pool, 3);

        MrtFrameData slice0 = ws.sliceFrame(0);
        MrtFrameData slice1 = ws.sliceFrame(1);
        MrtFrameData slice2 = ws.sliceFrame(2);
        assertNotNull(slice0);
        assertNotNull(slice1);
        assertNotNull(slice2);

        addOne(slice0, 101);
        addOne(slice2, 103);

        MrtFrameBatch batch = new MrtFrameBatch();
        ws.detachSliceFramesInto(batch, pool, 3);

        assertNull(ws.sliceFrame(0));
        assertNull(ws.sliceFrame(1));
        assertNull(ws.sliceFrame(2));
        assertEquals(2, batch.partCount());
        assertSame(slice0, batch.part(0));
        assertSame(slice2, batch.part(1));
        assertEquals(2, batch.totalInstanceCount());

        MrtFrameData recycledEmpty = pool.acquire();
        assertSame(slice1, recycledEmpty);
    }

    private static void addOne(MrtFrameData data, int baseTex) {
        data.addInstance(
                baseTex, 0, 0, 0,
                770, 771,
                1f, 2f, 10f, 10f, 5f, 5f,
                0f, 0f, 0f, 1f, 1f,
                0xFFFFFFFF, 0f, -1.0f, 1.0f);
    }

}
