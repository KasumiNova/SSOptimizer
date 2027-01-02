package github.kasuminova.ssoptimizer.common.render.campaign;

import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CampaignStripExpansionTest {

    private static final int TRI_STRIDE = Standard2DPipelines.POS_UV_COLOR_SLOT_VERTEX_BYTES;

    @Test
    void expandStripToTrianglesSkipsDegenerateJoinTrianglesAndKeepsWinding() {
        final CampaignTrailPairs pairs = new CampaignTrailPairs();
        pairs.add(0f, 1f, 0f, 1f, 1f, 0.0f, 0x11223344);
        pairs.add(4f, 1f, 0f, 1f, 1f, 0.5f, 0x55667788);
        pairs.join();
        pairs.add(10f, 1f, 0f, 1f, 1f, 0.0f, 0x99AABBCC);
        pairs.add(14f, 1f, 0f, 1f, 1f, 0.5f, 0xDDEEFF11);

        final int maxTris = pairs.vertexCount() - 2;
        final ByteBuffer out = ByteBuffer.allocate(maxTris * 3 * TRI_STRIDE).order(ByteOrder.LITTLE_ENDIAN);
        final int tris = CampaignArrayDraw.expandStripToTriangles(pairs, out);
        // 共 10 个顶点 -> 8 个原始 strip 三角形，join 插入的一对重复右端点产生 3 个退化三角形，余 5 个非退化三角形
        assertEquals(5, tris);

        // 第一段 quad：v0=(0,0), v1=(0,2), v2=(4,0), v3=(4,2) -> (v0,v1,v2) 与 (v2,v1,v3)
        assertVertex(out, 0, 0f, 0f, 0.0f, 0.01f, Integer.reverseBytes(0x11223344));
        assertVertex(out, TRI_STRIDE, 0f, 2f, 0.0f, 0.99f, Integer.reverseBytes(0x11223344));
        assertVertex(out, 2 * TRI_STRIDE, 4f, 0f, 0.5f, 0.01f, Integer.reverseBytes(0x55667788));

        assertVertex(out, 3 * TRI_STRIDE, 4f, 0f, 0.5f, 0.01f, Integer.reverseBytes(0x55667788));
        assertVertex(out, 4 * TRI_STRIDE, 0f, 2f, 0.0f, 0.99f, Integer.reverseBytes(0x11223344));
        assertVertex(out, 5 * TRI_STRIDE, 4f, 2f, 0.5f, 0.99f, Integer.reverseBytes(0x55667788));

        // 验证两段主体矩形内部缠绕方向一致
        assertEquals(Math.signum(signedArea2(out, 0)), Math.signum(signedArea2(out, 3 * TRI_STRIDE)));
        assertEquals(Math.signum(signedArea2(out, 9 * TRI_STRIDE)), Math.signum(signedArea2(out, 12 * TRI_STRIDE)));
    }

    @Test
    void fullyDegenerateStripProducesZeroTriangles() {
        final CampaignArrayMesh collapsed = new CampaignArrayMesh() {

            @Override
            public MeshKind kind() {
                return MeshKind.QUAD_STRIP;
            }

            @Override
            public int vertexCount() {
                return 4;
            }

            @Override
            public void expand(final Vertex out) {
                for (int i = 0; i < 4; i++) {
                    out.put(5f, 5f, 0f, 0f, 0xFFFFFFFF);
                }
            }

        };
        final ByteBuffer out = ByteBuffer.allocate(2 * 3 * TRI_STRIDE).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(0, CampaignArrayDraw.expandStripToTriangles(collapsed, out));
    }

    private static void assertVertex(final ByteBuffer buf, final int off,
                                     final float x, final float y, final float u, final float v,
                                     final int packedAbgr) {
        assertEquals(x, buf.getFloat(off));
        assertEquals(y, buf.getFloat(off + 4));
        assertEquals(u, buf.getFloat(off + 8));
        assertEquals(v, buf.getFloat(off + 12));
        assertEquals(packedAbgr, buf.getInt(off + 16));
        assertEquals(0.0f, buf.getFloat(off + 20));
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
