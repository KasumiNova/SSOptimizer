package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MrtSliceWorkspaceTest {

    @Test
    void computeSliceCountRespectsThresholdAndWorkerCap() {
        int threshold = MrtSliceWorkspace.PARALLEL_SHIP_THRESHOLD;
        int grain = MrtSliceWorkspace.MIN_SHIPS_PER_SLICE;

        assertEquals(1, MrtSliceWorkspace.computeSliceCount(0, 8));
        assertEquals(1, MrtSliceWorkspace.computeSliceCount(threshold - 1, 8));
        assertEquals(1, MrtSliceWorkspace.computeSliceCount(threshold * 4, 1));
        assertEquals(1, MrtSliceWorkspace.computeSliceCount(threshold * 4, 0));

        assertEquals(Math.max(2, threshold / grain), MrtSliceWorkspace.computeSliceCount(threshold, 8));
        assertEquals(Math.min(9, Math.max(2, (grain * 5) / grain)),
                MrtSliceWorkspace.computeSliceCount(Math.max(threshold, grain * 5), 8));
        assertEquals(9, MrtSliceWorkspace.computeSliceCount(Math.max(threshold, grain * 20), 8));
        assertEquals(3, MrtSliceWorkspace.computeSliceCount(Math.max(threshold, grain * 20), 2));
    }

    @Test
    void sliceBoundariesPartitionContiguouslyAndBalanced() {
        int threshold = MrtSliceWorkspace.PARALLEL_SHIP_THRESHOLD;
        int[] itemCounts = {threshold, threshold + 1, threshold + 5, threshold * 2 + 1, threshold * 5, threshold * 16 + 7};
        int[] workerCounts = {2, 4, 8, 12};

        for (int items : itemCounts) {
            for (int workers : workerCounts) {
                int slices = MrtSliceWorkspace.computeSliceCount(items, workers);
                assertTrue(slices >= 2 && slices <= workers + 1);
                int prevEnd = 0;
                int minSize = Integer.MAX_VALUE;
                int maxSize = Integer.MIN_VALUE;
                for (int k = 0; k < slices; k++) {
                    int start = MrtSliceWorkspace.sliceStart(items, slices, k);
                    int end = MrtSliceWorkspace.sliceEnd(items, slices, k);
                    assertEquals(prevEnd, start);
                    assertTrue(end > start);
                    int len = end - start;
                    minSize = Math.min(minSize, len);
                    maxSize = Math.max(maxSize, len);
                    prevEnd = end;
                }
                assertEquals(items, prevEnd);
                assertTrue(maxSize - minSize <= 1);
            }
        }
    }

    @Test
    void mergeIntoAndResetPreservesSliceOrderAndClearsSliceState() {
        MrtSliceWorkspace workspace = new MrtSliceWorkspace();
        workspace.ensureCapacity(3);
        float[] tri = {0f, 0f, 10f, 0f, 0f, 10f};

        for (int k = 0; k < 3; k++) {
            MrtFrameData slice = workspace.frame(k);
            slice.reset();
            int sIdx = slice.addStencilMask(tri, k * 10f, k * 20f, k * 0.5f);
            slice.addInstanceWithStencil(
                    sIdx,
                    100 + k, 200 + k, 0, 0,
                    770, 771,
                    1f, 2f, 10f, 10f, 5f, 5f,
                    0f, 0f, 0f, 1f, 1f,
                    0xFFFFFFFF, 0f, -1.0f, 1.0f);
        }

        MrtFrameData target = new MrtFrameData();
        workspace.mergeIntoAndReset(target, 3);

        assertEquals(3, target.instanceCount());
        assertEquals(3, target.stencilCount());
        for (int k = 0; k < 3; k++) {
            assertEquals(100 + k, target.baseTex(k));
            assertEquals(k, target.segStencilIndex(k));
            assertTrue(workspace.frame(k).isEmpty());
            assertEquals(0, workspace.frame(k).stencilCount());
            assertNull(workspace.frame(k).stencilTrisXy(0));
        }
    }
}
