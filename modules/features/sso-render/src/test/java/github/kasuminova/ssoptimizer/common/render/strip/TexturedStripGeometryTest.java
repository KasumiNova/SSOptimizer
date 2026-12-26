package github.kasuminova.ssoptimizer.common.render.strip;

import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TexturedStripGeometryTest {
    private static final int STRIDE = Standard2DPipelines.POS_UV_COLOR_VERTEX_BYTES;

    private record Vertex(float x, float y, float u, float v, int abgr) {
    }

    private static Vertex readVertex(final ByteBuffer buf, final int vertexIndex) {
        final int off = vertexIndex * STRIDE;
        return new Vertex(
                buf.getFloat(off),
                buf.getFloat(off + 4),
                buf.getFloat(off + 8),
                buf.getFloat(off + 12),
                buf.getInt(off + 16));
    }

    @Test
    void batchExpandsEachStripIntoFourClosedTrianglesWithExpectedUvAndAbgr() {
        final float[] geometry = {
                1, 2, 1, 8, 2, 4, -0.5f, 0.5f, 2,
                4, 5, 4, 5, 8, 16, 1, 0, 1
        };
        final int[] colors = {0x123456c8, 0xaabbccff};
        final ByteBuffer buf = ByteBuffer.allocate(2 * TexturedStripRenderHelper.BYTES_PER_STRIP)
                .order(ByteOrder.LITTLE_ENDIAN);

        TexturedStripRenderHelper.writeBatchTriangles(buf, 0, geometry, colors, 0, 2);

        final Vertex center = new Vertex(1, 5, 0.5f, 0.5f, Standard2DPipelines.packAbgr(0x12, 0x34, 0x56, 0x64));
        final Vertex p0 = new Vertex(0, 2, 0, 0, Standard2DPipelines.packAbgr(0x12, 0x34, 0x56, 0x00));
        final Vertex p1 = new Vertex(2, 2, 0, 1, Standard2DPipelines.packAbgr(0x12, 0x34, 0x56, 0x00));
        final Vertex p2 = new Vertex(3, 8, 1, 1, Standard2DPipelines.packAbgr(0x12, 0x34, 0x56, 0xff));
        final Vertex p3 = new Vertex(-1, 8, 1, 0, Standard2DPipelines.packAbgr(0x12, 0x34, 0x56, 0xff));

        final Vertex[] expectedFirst = {
                center, p0, p1,
                center, p1, p2,
                center, p2, p3,
                center, p3, p0
        };
        for (int i = 0; i < expectedFirst.length; i++) {
            assertEquals(expectedFirst[i], readVertex(buf, i), "第 1 条 strip 顶点 " + i);
        }
        // 首尾闭合：第 4 个三角形末顶点回到 p0
        assertEquals(readVertex(buf, 1), readVertex(buf, 11));

        final int secondCenterAbgr = Standard2DPipelines.packAbgr(0xaa, 0xbb, 0xcc, 0x00);
        final int secondEdgeAbgr = Standard2DPipelines.packAbgr(0xaa, 0xbb, 0xcc, 0xff);
        for (int i = 0; i < TexturedStripRenderHelper.VERTICES_PER_STRIP; i++) {
            final Vertex v = readVertex(buf, TexturedStripRenderHelper.VERTICES_PER_STRIP + i);
            assertEquals(4f, v.x());
            assertEquals(5f, v.y());
            assertEquals(i % 3 == 0 ? secondCenterAbgr : secondEdgeAbgr, v.abgr());
        }
    }

    @Test
    void batchSliceWritesFromStartStripAtTargetByteOffset() {
        final float[] geometry = {
                1, 2, 1, 8, 2, 4, 1, 1, 1,
                4, 5, 4, 5, 8, 16, 1, 0, 1
        };
        final int[] colors = {0x123456ff, 0xaabbccff};
        final int prefixBytes = STRIDE;
        final ByteBuffer buf = ByteBuffer.allocate(prefixBytes + TexturedStripRenderHelper.BYTES_PER_STRIP)
                .order(ByteOrder.LITTLE_ENDIAN);

        TexturedStripRenderHelper.writeBatchTriangles(buf, prefixBytes, geometry, colors, 1, 1);

        final int secondCenterAbgr = Standard2DPipelines.packAbgr(0xaa, 0xbb, 0xcc, 0x00);
        final int secondEdgeAbgr = Standard2DPipelines.packAbgr(0xaa, 0xbb, 0xcc, 0xff);
        for (int i = 0; i < TexturedStripRenderHelper.VERTICES_PER_STRIP; i++) {
            final Vertex v = readVertex(buf, 1 + i);
            assertEquals(4f, v.x());
            assertEquals(5f, v.y());
            assertEquals(i % 3 == 0 ? secondCenterAbgr : secondEdgeAbgr, v.abgr());
        }
    }
}
