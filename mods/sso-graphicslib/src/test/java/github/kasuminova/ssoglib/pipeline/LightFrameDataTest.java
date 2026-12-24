package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;

import java.nio.FloatBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

class LightFrameDataTest {

    @Test
    void packsFourLightBucketsIdenticallyToLightBatchPackerUploadBuffer() {
        LightBatchPacker packer = new LightBatchPacker();
        packer.addPoint(0.25f, 0.35f, 0.5f, 1.0f, 0.6f, 0.2f, 0.9f, 1.2f, 0.15f);
        packer.addDirectional(0.1f, -0.2f, -0.9f, 0.8f, 0.9f, 1.0f, 0.5f, 0.7f);
        packer.addLine(0.1f, 0.2f, 0.7f, 0.8f, 0.4f, 0.9f, 0.2f, 0.1f, 0.85f, 0.06f);
        packer.addCone(0.45f, 0.55f, 0.3f, 0.3f, 0.8f, 0.5f, 0.65f, 0.25f, 1.75f, 0.04f);

        LightFrameData frame = new LightFrameData();
        frame.packLightsFrom(packer);

        assertEquals(1, frame.dirEnd());
        assertEquals(2, frame.pointEnd());
        assertEquals(3, frame.lineEnd());
        assertEquals(4, frame.coneEnd());
        assertEquals(4, frame.totalLights());
        assertEquals(4 * LightBatchPacker.FLOATS_PER_LIGHT, frame.lightFloatCount());

        FloatBuffer expected = packer.packForUpload();
        float[] actual = frame.lightDataArray();
        assertEquals(expected.remaining(), frame.lightFloatCount());
        for (int i = 0; i < frame.lightFloatCount(); i++) {
            assertEquals(expected.get(i), actual[i], 0.0f);
        }
    }

    @Test
    void poolRecyclesInstanceAndResetsAllFieldsCleanly() {
        LightFrameData.Pool pool = new LightFrameData.Pool();
        LightFrameData frame = pool.acquire();

        LightBatchPacker packer = new LightBatchPacker();
        packer.addPoint(0.5f, 0.5f, 0.25f, 1f, 1f, 1f, 1f, 1f, 0.1f);
        frame.packLightsFrom(packer);
        frame.configureScreenAndTextures(10, 11, 12, 13, true, 1920, 1080,
                1.0f, 1.0f, 1920, 1080, 0, true);
        frame.configureBloom(true, 960, 540, 21, 22, 23, 31, 32, 33);

        pool.recycle(frame);
        LightFrameData reused = pool.acquire();
        assertSame(frame, reused);
        assertEquals(0, reused.totalLights());
        assertEquals(0, reused.dirEnd());
        assertEquals(0, reused.pointEnd());
        assertEquals(0, reused.lineEnd());
        assertEquals(0, reused.coneEnd());
        assertEquals(0, reused.screenTex());
        assertEquals(0, reused.hdrBufferId());
        assertFalse(reused.firstScreenCopy());
        assertFalse(reused.bloomEnabled());
        assertFalse(reused.extraScreenClear());
    }

    @Test
    void handlesEmptyAndNullPacker() {
        LightFrameData frame = new LightFrameData();
        LightBatchPacker empty = new LightBatchPacker();
        frame.packLightsFrom(empty);
        assertEquals(0, frame.totalLights());
        assertEquals(0, frame.lightFloatCount());

        frame.packLightsFrom(null);
        assertEquals(0, frame.totalLights());
        assertEquals(0, frame.coneEnd());
    }
}
