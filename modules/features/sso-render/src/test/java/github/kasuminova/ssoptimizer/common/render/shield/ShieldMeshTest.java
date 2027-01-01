package github.kasuminova.ssoptimizer.common.render.shield;

import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShieldMeshTest {
    private static final int STRIDE = Standard2DPipelines.POS_UV_COLOR_SLOT_VERTEX_BYTES;

    @Test
    void fansExpandToTrianglesWithSlotZeroAndOppositeTextureRotation() {
        final float[] alpha = {0, 0.25f, 1f, 0.5f, 0};
        final var fan = new ShieldRenderHelper.Fan(120f, 32f, 0.6f, 0.75f, 1f, new Color(10, 20, 30, 180));
        final int tris = alpha.length - 1;
        final ByteBuffer buf = ByteBuffer.allocate(tris * 3 * STRIDE).order(ByteOrder.LITTLE_ENDIAN);

        for (int pass = 0; pass < 2; pass++) {
            fan.writePassTriangles(buf, 0, alpha, alpha.length, pass);
            final int centerAbgr = Standard2DPipelines.packAbgr(10, 20, 30, 0);

            for (int t = 0; t < tris; t++) {
                final int base = t * 3 * STRIDE;
                // v0 = center
                assertEquals(0f, buf.getFloat(base));
                assertEquals(0f, buf.getFloat(base + 4));
                assertEquals(0.5f, buf.getFloat(base + 8));
                assertEquals(0.5f, buf.getFloat(base + 12));
                assertEquals(centerAbgr, buf.getInt(base + 16));
                assertEquals(0f, buf.getFloat(base + 20));

                // v1 = P[t], v2 = P[t + 1]
                for (int corner = 0; corner < 2; corner++) {
                    final int i = t + corner;
                    final int off = base + (corner + 1) * STRIDE;
                    final double a = Math.toRadians(30 * i);
                    final double phase = a - Math.toRadians(60) + (pass == 0 ? 0.6 : -0.6);
                    assertEquals(32 * 1.07 * Math.cos(a), buf.getFloat(off), 1e-5);
                    assertEquals(32 * 1.07 * Math.sin(a), buf.getFloat(off + 4), 1e-5);
                    assertEquals(0.5 + 0.5 * Math.cos(phase), buf.getFloat(off + 8), 1e-6);
                    assertEquals(0.5 + 0.5 * Math.sin(phase), buf.getFloat(off + 12), 1e-6);
                    final int opacity = i == 0 || i == alpha.length - 1 ? 0 : (int) (0.75f * (1 - 0.45f * alpha[i]) * 180);
                    assertEquals(Standard2DPipelines.packAbgr(10, 20, 30, opacity), buf.getInt(off + 16));
                    assertEquals(0f, buf.getFloat(off + 20));
                }

                // 扇面按逆时针递增角度展开，(center, P[t], P[t+1]) 叉积必须为正
                assertTrue(signedArea2(buf, base) > 0f);
            }
        }
    }

    @Test
    void bandExpandsStripPairsIntoWindingPreservingTriangles() {
        final float[] alpha = {1, 0.5f, 0};
        final var band = new ShieldRenderHelper.Band(1.2f, 12f, 2.5f, 1.5f, 0.7f, 0.5f, 1, Color.BLUE);
        final int quads = alpha.length - 1;
        final ByteBuffer buf = ByteBuffer.allocate(quads * 6 * STRIDE).order(ByteOrder.LITTLE_ENDIAN);
        band.writeTriangles(buf, 0, alpha, alpha.length);

        for (int q = 0; q < quads; q++) {
            final int base = q * 6 * STRIDE;
            final double a0 = 0.6 * q;
            final double r0 = 12 + 1.5 * Math.sin(7 + 10 * a0);
            final double a1 = 0.6 * (q + 1);
            final double r1 = 12 + 1.5 * Math.sin(7 + 10 * a1);

            final int abgr0 = Standard2DPipelines.packAbgr(0, 0, 255,
                    q == 1 ? (int) (255f * 0.5f * (1 - 0.45f * alpha[q])) : 0);
            final int abgr1 = Standard2DPipelines.packAbgr(0, 0, 255,
                    (q + 1) == 1 ? (int) (255f * 0.5f * (1 - 0.45f * alpha[q + 1])) : 0);

            // Tri 0: (O0, I0, O1)
            assertVertex(buf, base, r0 * Math.cos(a0), r0 * Math.sin(a0), 0f, 0f, abgr0);
            assertVertex(buf, base + STRIDE, (r0 - 2.5) * Math.cos(a0), (r0 - 2.5) * Math.sin(a0), 0f, 1f, abgr0);
            assertVertex(buf, base + 2 * STRIDE, r1 * Math.cos(a1), r1 * Math.sin(a1), 0f, 0f, abgr1);
            // Tri 1: (O1, I0, I1)
            assertVertex(buf, base + 3 * STRIDE, r1 * Math.cos(a1), r1 * Math.sin(a1), 0f, 0f, abgr1);
            assertVertex(buf, base + 4 * STRIDE, (r0 - 2.5) * Math.cos(a0), (r0 - 2.5) * Math.sin(a0), 0f, 1f, abgr0);
            assertVertex(buf, base + 5 * STRIDE, (r1 - 2.5) * Math.cos(a1), (r1 - 2.5) * Math.sin(a1), 0f, 1f, abgr1);

            final float area0 = signedArea2(buf, base);
            final float area1 = signedArea2(buf, base + 3 * STRIDE);
            assertTrue(area0 < 0f && area1 < 0f, "两条带三角形应保持与原 GL_TRIANGLE_STRIP 相同的缠绕方向");
        }
    }

    @Test
    void cpuTransformAppliesRotationAndTranslationToWorldSpace() {
        final float[] alpha = {0.5f, 0.5f};
        final var fan = new ShieldRenderHelper.Fan(90f, 10f, 0f, 1f, 1f, new Color(255, 128, 64, 200));
        final ByteBuffer buf = ByteBuffer.allocate(3 * STRIDE).order(ByteOrder.LITTLE_ENDIAN);
        // 旋转 90 度后平移 (100, -50)：局部 (r, 0) -> (100, -50 + r)，局部 (0, r) -> (100 - r, -50)
        fan.writePassTriangles(buf, 0, alpha, 0, 1, 2, 0, 100f, -50f, 0f, 1f);

        final float r = 10f * 1.07f;
        assertEquals(100f, buf.getFloat(0), 1e-5);
        assertEquals(-50f, buf.getFloat(4), 1e-5);
        assertEquals(0f, buf.getFloat(20));
        assertEquals(100f, buf.getFloat(STRIDE), 1e-5);
        assertEquals(-50f + r, buf.getFloat(STRIDE + 4), 1e-5);
        assertEquals(0f, buf.getFloat(STRIDE + 20));
        assertEquals(100f - r, buf.getFloat(2 * STRIDE), 1e-5);
        assertEquals(-50f, buf.getFloat(2 * STRIDE + 4), 1e-5);
        assertEquals(0f, buf.getFloat(2 * STRIDE + 20));
    }

    @Test
    void staticWritersMatchFanAndBandRecordsBitExact() {
        final float[] alpha = {0.2f, 0.6f, 1.0f, 0.8f, 0.4f};
        final Color fanColor = new Color(40, 120, 220, 190);
        final Color bandColor = new Color(200, 160, 80, 255);
        final var fan = new ShieldRenderHelper.Fan(140f, 85f, 0.35f, 0.8f, 0.95f, fanColor);
        final var band = new ShieldRenderHelper.Band(2.2f, 85f, 5.5f, 1.2f, 0.4f, 0.8f, 0.95f, bandColor);
        final ByteBuffer expectedFan = ByteBuffer.allocate(4 * 3 * STRIDE).order(ByteOrder.LITTLE_ENDIAN);
        final ByteBuffer actualFan = ByteBuffer.allocate(4 * 3 * STRIDE).order(ByteOrder.LITTLE_ENDIAN);
        fan.writePassTriangles(expectedFan, 0, alpha, 0, 4, 5, 1, 12f, -7f, 0.6f, 0.8f);
        ShieldRenderHelper.writeFanPassTriangles(actualFan, 0, 140f, 85f, 0.35f, 0.8f, 0.95f,
                fanColor.getRed(), fanColor.getGreen(), fanColor.getBlue(), fanColor.getAlpha(),
                alpha, 0, 4, 5, 1, 12f, -7f, 0.6f, 0.8f);
        assertArrayEquals(expectedFan.array(), actualFan.array());

        final ByteBuffer expectedBand = ByteBuffer.allocate(4 * 6 * STRIDE).order(ByteOrder.LITTLE_ENDIAN);
        final ByteBuffer actualBand = ByteBuffer.allocate(4 * 6 * STRIDE).order(ByteOrder.LITTLE_ENDIAN);
        band.writeTriangles(expectedBand, 0, alpha, 0, 4, 5, 12f, -7f, 0.6f, 0.8f);
        ShieldRenderHelper.writeBandTriangles(actualBand, 0, 2.2f, 85f, 5.5f, 1.2f, 0.4f, 0.8f, 0.95f,
                bandColor.getRed(), bandColor.getGreen(), bandColor.getBlue(),
                alpha, 0, 4, 5, 12f, -7f, 0.6f, 0.8f);
        assertArrayEquals(expectedBand.array(), actualBand.array());
    }

    private static void assertVertex(final ByteBuffer buf, final int off,
                                     final double x, final double y,
                                     final float u, final float v, final int abgr) {
        assertEquals(x, buf.getFloat(off), 1e-5);
        assertEquals(y, buf.getFloat(off + 4), 1e-5);
        assertEquals(u, buf.getFloat(off + 8));
        assertEquals(v, buf.getFloat(off + 12));
        assertEquals(abgr, buf.getInt(off + 16));
        assertEquals(0f, buf.getFloat(off + 20));
    }

    private static float signedArea2(final ByteBuffer buf, final int triOffset) {
        final float x0 = buf.getFloat(triOffset);
        final float y0 = buf.getFloat(triOffset + 4);
        final float x1 = buf.getFloat(triOffset + STRIDE);
        final float y1 = buf.getFloat(triOffset + STRIDE + 4);
        final float x2 = buf.getFloat(triOffset + 2 * STRIDE);
        final float y2 = buf.getFloat(triOffset + 2 * STRIDE + 4);
        return (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0);
    }
}
