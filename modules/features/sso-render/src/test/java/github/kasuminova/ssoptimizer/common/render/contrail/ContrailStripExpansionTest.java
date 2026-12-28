package github.kasuminova.ssoptimizer.common.render.contrail;

import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContrailStripExpansionTest {
    private static final int STRIP_STRIDE = Standard2DPipelines.POS_UV_COLOR_VERTEX_BYTES;
    private static final int TRI_STRIDE = Standard2DPipelines.POS_UV_COLOR_SLOT_VERTEX_BYTES;

    @Test
    void stripTrianglesPreserveWindingSkipDegeneratesAndWriteSlotZero() {
        final float[][] stripVerts = {
                // 第一段尾迹 (0..3)
                {0f, 0f, 0.0f, 0.01f},
                {0f, 2f, 0.0f, 0.99f},
                {4f, 0f, 0.5f, 0.01f},
                {4f, 2f, 0.5f, 0.99f},
                // 组间重复连接顶点 (4..5)，与顶点 3 位置重合
                {4f, 2f, 0.5f, 0.99f},
                {4f, 2f, 0.5f, 0.99f},
                // 第二段尾迹 (6..9)
                {10f, 0f, 0.0f, 0.01f},
                {10f, 2f, 0.0f, 0.99f},
                {14f, 0f, 0.5f, 0.01f},
                {14f, 2f, 0.5f, 0.99f}
        };
        final int[] colors = new int[stripVerts.length];
        final ByteBuffer strip = ByteBuffer.allocate(stripVerts.length * STRIP_STRIDE).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < stripVerts.length; i++) {
            colors[i] = Standard2DPipelines.packAbgr(10 + i * 10, 20 + i * 5, 30 + i * 3, 200);
            final int off = i * STRIP_STRIDE;
            strip.putFloat(off, stripVerts[i][0]);
            strip.putFloat(off + 4, stripVerts[i][1]);
            strip.putFloat(off + 8, stripVerts[i][2]);
            strip.putFloat(off + 12, stripVerts[i][3]);
            strip.putInt(off + 16, colors[i]);
        }

        // i=2: (2,3,4)=(4,0),(4,2),(4,2) 退化；i=3: (4,3,5) 退化；i=4: (4,5,6) 退化
        assertFalse(ContrailDraw.isDegenerateStripTriangle(strip, 0));
        assertFalse(ContrailDraw.isDegenerateStripTriangle(strip, 1));
        assertTrue(ContrailDraw.isDegenerateStripTriangle(strip, 2));
        assertTrue(ContrailDraw.isDegenerateStripTriangle(strip, 3));
        assertTrue(ContrailDraw.isDegenerateStripTriangle(strip, 4));
        assertFalse(ContrailDraw.isDegenerateStripTriangle(strip, 5));
        assertFalse(ContrailDraw.isDegenerateStripTriangle(strip, 6));
        assertFalse(ContrailDraw.isDegenerateStripTriangle(strip, 7));

        final int totalStripTris = stripVerts.length - 2;
        final ByteBuffer fullOut = ByteBuffer.allocate(totalStripTris * 3 * TRI_STRIDE).order(ByteOrder.LITTLE_ENDIAN);
        final int writtenTris = ContrailDraw.writeStripTriangles(strip, 0, totalStripTris, fullOut, 0);
        assertEquals(5, writtenTris);

        final int[][] expectedIndices = {
                {0, 1, 2}, // i=0 (偶数)
                {2, 1, 3}, // i=1 (奇数)
                {6, 5, 7}, // i=5 (奇数)
                {6, 7, 8}, // i=6 (偶数)
                {8, 7, 9}  // i=7 (奇数)
        };
        for (int t = 0; t < expectedIndices.length; t++) {
            for (int c = 0; c < 3; c++) {
                final int vIdx = expectedIndices[t][c];
                final int off = (t * 3 + c) * TRI_STRIDE;
                assertEquals(stripVerts[vIdx][0], fullOut.getFloat(off));
                assertEquals(stripVerts[vIdx][1], fullOut.getFloat(off + 4));
                assertEquals(stripVerts[vIdx][2], fullOut.getFloat(off + 8));
                assertEquals(stripVerts[vIdx][3], fullOut.getFloat(off + 12));
                assertEquals(colors[vIdx], fullOut.getInt(off + 16));
                assertEquals(0.0f, fullOut.getFloat(off + 20));
            }
        }

        // 第一段与第二段内部两个三角形的 2D 有向面积符号保持一致
        assertEquals(Math.signum(signedArea2(fullOut, 0)), Math.signum(signedArea2(fullOut, 3 * TRI_STRIDE)));
        assertEquals(Math.signum(signedArea2(fullOut, 9 * TRI_STRIDE)), Math.signum(signedArea2(fullOut, 12 * TRI_STRIDE)));

        // 分块写入结果与整块写入逐字节一致
        final ByteBuffer chunkedOut = ByteBuffer.allocate(writtenTris * 3 * TRI_STRIDE).order(ByteOrder.LITTLE_ENDIAN);
        final int firstPart = ContrailDraw.writeStripTriangles(strip, 0, 5, chunkedOut, 0);
        final int secondPart = ContrailDraw.writeStripTriangles(strip, 5, totalStripTris,
                chunkedOut, firstPart * 3 * TRI_STRIDE);
        assertEquals(writtenTris, firstPart + secondPart);
        final byte[] expectedBytes = new byte[writtenTris * 3 * TRI_STRIDE];
        fullOut.slice(0, expectedBytes.length).get(expectedBytes);
        assertArrayEquals(expectedBytes, chunkedOut.array());
    }

    private static float signedArea2(final ByteBuffer buf, final int triOffset) {
        final float x0 = buf.getFloat(triOffset);
        final float y0 = buf.getFloat(triOffset + 4);
        final float x1 = buf.getFloat(triOffset + TRI_STRIDE);
        final float y1 = buf.getFloat(triOffset + TRI_STRIDE + 4);
        final float x2 = buf.getFloat(triOffset + 2 * TRI_STRIDE);
        final float y2 = buf.getFloat(triOffset + 2 * TRI_STRIDE + 4);
        return (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0);
    }
}
