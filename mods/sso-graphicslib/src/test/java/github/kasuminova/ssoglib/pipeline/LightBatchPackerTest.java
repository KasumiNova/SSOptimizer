package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;

import java.nio.FloatBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LightBatchPackerTest {

    @Test
    void bucketsFourLightTypesAndPacksExpectedStd140Layout() {
        LightBatchPacker packer = new LightBatchPacker();
        packer.addPoint(0.2f, 0.3f, 0.5f, 1.0f, 0.5f, 0.25f, 0.8f, 1.5f, 0.1f);
        packer.addDirectional(0.0f, 0.0f, -1.0f, 0.9f, 0.9f, 1.0f, 0.6f, 0.4f);
        packer.addCone(0.4f, 0.6f, 0.25f, 0.2f, 0.8f, 0.4f, 0.7f, 0.5f, 1.5f, 0.05f);
        packer.addLine(0.1f, 0.2f, 0.8f, 0.9f, 0.4f, 1.0f, 0.1f, 0.1f, 0.9f, 0.08f);

        assertEquals(1, packer.dirEnd());
        assertEquals(2, packer.pointEnd());
        assertEquals(3, packer.lineEnd());
        assertEquals(4, packer.coneEnd());
        assertEquals(4, packer.totalCount());

        FloatBuffer buf = packer.packForUpload();
        assertEquals(4 * LightBatchPacker.FLOATS_PER_LIGHT, buf.remaining());

        // Directional (index 0): rawDir=(0,0,-1) -> d=(0,0,1), H=normalize(0,0,2)=(0,0,1)
        assertEquals(0.0f, buf.get(0), 1e-6f);
        assertEquals(0.0f, buf.get(1), 1e-6f);
        assertEquals(1.0f, buf.get(2), 1e-6f);
        assertEquals(0.6f, buf.get(3), 1e-6f);
        assertEquals(0.4f, buf.get(7), 1e-6f);
        assertEquals(1.0f, buf.get(10), 1e-6f);

        // Point (index 1, offset 12): invSize = 2.0, sizeSq = 0.25
        assertEquals(0.2f, buf.get(12), 1e-6f);
        assertEquals(0.5f, buf.get(14), 1e-6f);
        assertEquals(2.0f, buf.get(15), 1e-6f);
        assertEquals(0.25f, buf.get(22), 1e-6f);

        // Line (index 2, offset 24): x2=0.8, y2=0.9, height=0.08, sizeSq=0.16
        assertEquals(0.8f, buf.get(32), 1e-6f);
        assertEquals(0.9f, buf.get(33), 1e-6f);
        assertEquals(0.08f, buf.get(34), 1e-6f);
        assertEquals(0.16f, buf.get(35), 1e-6f);

        // Cone (index 3, offset 36): arcStart=0.5, arcEnd=1.5, height=0.05, sizeSq=0.0625
        assertEquals(0.5f, buf.get(44), 1e-6f);
        assertEquals(1.5f, buf.get(45), 1e-6f);
        assertEquals(0.05f, buf.get(46), 1e-6f);
        assertEquals(0.0625f, buf.get(47), 1e-6f);
    }

    @Test
    void respectsMaxLightCapacityAndIgnoresNonPositiveSize() {
        LightBatchPacker packer = new LightBatchPacker();
        packer.addPoint(0.5f, 0.5f, 0.0f, 1f, 1f, 1f, 1f, 1f, 0.1f);
        assertEquals(0, packer.totalCount());

        for (int i = 0; i < LightBatchPacker.MAX_LIGHTS + 20; i++) {
            packer.addPoint(0.5f, 0.5f, 0.2f, 1f, 1f, 1f, 1f, 1f, 0.1f);
        }
        assertEquals(LightBatchPacker.MAX_LIGHTS, packer.totalCount());
    }

}
