package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MrtFrameBatchTest {

    @Test
    void batchTracksPartsTotalInstancesGrowsAndRecyclesParts() {
        MrtFrameData.Pool framePool = new MrtFrameData.Pool();
        MrtFrameBatch.Pool batchPool = new MrtFrameBatch.Pool();

        MrtFrameBatch batch = batchPool.acquire();
        batch.configureFrame(-50f, -80f, 1600f, 900f, 1920, 1080, true);

        MrtFrameData emptyPart = framePool.acquire();
        batch.addPart(emptyPart);
        assertEquals(0, batch.partCount());
        assertTrue(batch.isEmpty());
        framePool.recycle(emptyPart);

        int partCount = 24;
        MrtFrameData[] added = new MrtFrameData[partCount];
        int expectedInstances = 0;
        for (int p = 0; p < partCount; p++) {
            MrtFrameData part = framePool.acquire();
            int count = (p % 3) + 1;
            for (int i = 0; i < count; i++) {
                part.addInstance(
                        100 + p * 10 + i, 0, 0, 0,
                        770, 771,
                        1f, 2f, 16f, 16f, 8f, 8f,
                        0f, 0f, 0f, 1f, 1f,
                        0xFFFFFFFF, 0f, -1.0f, 1.0f);
            }
            expectedInstances += count;
            added[p] = part;
            batch.addPart(part);
        }

        assertEquals(partCount, batch.partCount());
        assertEquals(expectedInstances, batch.totalInstanceCount());
        assertFalse(batch.isEmpty());
        for (int p = 0; p < partCount; p++) {
            assertSame(added[p], batch.part(p));
        }

        batch.recyclePartsAndReset(framePool);
        assertEquals(0, batch.partCount());
        assertEquals(0, batch.totalInstanceCount());
        assertTrue(batch.isEmpty());
        assertFalse(batch.clearBeforeRender());

        batchPool.recycle(batch);
        assertSame(batch, batchPool.acquire());
    }

}
