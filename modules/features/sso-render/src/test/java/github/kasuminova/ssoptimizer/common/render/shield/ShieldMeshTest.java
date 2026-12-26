package github.kasuminova.ssoptimizer.common.render.shield;

import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ShieldMeshTest {
    private static final int STRIDE = Standard2DPipelines.POS_UV_COLOR_VERTEX_BYTES;

    @Test
    void fansShareTheirPerimeterAndRotateTextureInOppositeDirections() {
        final float[] alpha = {0, 0.25f, 1f, 0.5f, 0};
        final var fan = new ShieldRenderHelper.Fan(120f, 32f, 0.6f, 0.75f, 1f, new Color(10, 20, 30, 180));
        final ByteBuffer buf = ByteBuffer.allocate((alpha.length + 1) * STRIDE).order(ByteOrder.LITTLE_ENDIAN);

        for (int pass = 0; pass < 2; pass++) {
            fan.writePass(buf, 0, alpha, alpha.length, pass);
            assertEquals(0f, buf.getFloat(0));
            assertEquals(0f, buf.getFloat(4));
            assertEquals(0.5f, buf.getFloat(8));
            assertEquals(0.5f, buf.getFloat(12));
            assertEquals(Standard2DPipelines.packAbgr(10, 20, 30, 0), buf.getInt(16));

            for (int i = 0; i < alpha.length; i++) {
                final int off = (i + 1) * STRIDE;
                final double a = Math.toRadians(30 * i);
                final double phase = a - Math.toRadians(60) + (pass == 0 ? 0.6 : -0.6);
                assertEquals(32 * 1.07 * Math.cos(a), buf.getFloat(off), 1e-5);
                assertEquals(32 * 1.07 * Math.sin(a), buf.getFloat(off + 4), 1e-5);
                assertEquals(0.5 + 0.5 * Math.cos(phase), buf.getFloat(off + 8), 1e-6);
                assertEquals(0.5 + 0.5 * Math.sin(phase), buf.getFloat(off + 12), 1e-6);
                final int opacity = i == 0 || i == alpha.length - 1 ? 0 : (int) (0.75f * (1 - 0.45f * alpha[i]) * 180);
                assertEquals(Standard2DPipelines.packAbgr(10, 20, 30, opacity), buf.getInt(off + 16));
            }
        }
    }

    @Test
    void bandPairsShareAngleAndSeparateByBandWidth() {
        final float[] alpha = {1, 0.5f, 0};
        final var band = new ShieldRenderHelper.Band(1.2f, 12f, 2.5f, 1.5f, 0.7f, 0.5f, 1, Color.BLUE);
        final ByteBuffer buf = ByteBuffer.allocate(2 * alpha.length * STRIDE).order(ByteOrder.LITTLE_ENDIAN);
        band.writeStrip(buf, 0, alpha, alpha.length);

        for (int i = 0; i < alpha.length; i++) {
            final double angle = 0.6 * i;
            final double radius = 12 + 1.5 * Math.sin(7 + 10 * angle);
            final int outerOff = (2 * i) * STRIDE;
            final int innerOff = (2 * i + 1) * STRIDE;
            assertEquals(radius * Math.cos(angle), buf.getFloat(outerOff), 1e-5);
            assertEquals(radius * Math.sin(angle), buf.getFloat(outerOff + 4), 1e-5);
            assertEquals((radius - 2.5) * Math.cos(angle), buf.getFloat(innerOff), 1e-5);
            assertEquals((radius - 2.5) * Math.sin(angle), buf.getFloat(innerOff + 4), 1e-5);
            assertEquals(0f, buf.getFloat(outerOff + 8));
            assertEquals(0f, buf.getFloat(outerOff + 12));
            assertEquals(0f, buf.getFloat(innerOff + 8));
            assertEquals(1f, buf.getFloat(innerOff + 12));
            final int opacity = i == 1 ? (int) (255f * 0.5f * (1 - 0.45f * alpha[i])) : 0;
            final int expectedAbgr = Standard2DPipelines.packAbgr(0, 0, 255, opacity);
            assertEquals(expectedAbgr, buf.getInt(innerOff + 16));
            assertEquals(expectedAbgr, buf.getInt(outerOff + 16));
        }
    }

    @Test
    void cpuTransformAppliesRotationAndTranslationToWorldSpace() {
        final float[] alpha = {0.5f, 0.5f};
        final var fan = new ShieldRenderHelper.Fan(90f, 10f, 0f, 1f, 1f, new Color(255, 128, 64, 200));
        final ByteBuffer buf = ByteBuffer.allocate(3 * STRIDE).order(ByteOrder.LITTLE_ENDIAN);
        // 旋转 90 度后平移 (100, -50)：局部 (r, 0) -> (100, -50 + r)，局部 (0, r) -> (100 - r, -50)
        fan.writePass(buf, 0, alpha, 0, 2, 2, 0, 100f, -50f, 0f, 1f);

        final float r = 10f * 1.07f;
        assertEquals(100f, buf.getFloat(0), 1e-5);
        assertEquals(-50f, buf.getFloat(4), 1e-5);
        assertEquals(100f, buf.getFloat(STRIDE), 1e-5);
        assertEquals(-50f + r, buf.getFloat(STRIDE + 4), 1e-5);
        assertEquals(100f - r, buf.getFloat(2 * STRIDE), 1e-5);
        assertEquals(-50f, buf.getFloat(2 * STRIDE + 4), 1e-5);
    }
}
