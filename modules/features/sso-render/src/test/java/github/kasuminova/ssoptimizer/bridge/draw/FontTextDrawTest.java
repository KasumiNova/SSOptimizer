package github.kasuminova.ssoptimizer.bridge.draw;

import github.kasuminova.ssoptimizer.bridge.batch.VertexSink;
import github.kasuminova.ssoptimizer.bridge.draw.FontDraw.PackedText;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FontTextDrawTest {

    @Test
    void axisAlignedReplayAppliesOffsetAndColorsWhileMergingSameTextureBatch() {
        final float[] geometry = {
                // quad 0: stroke on tex 7
                0f, 10f, 8f, 0f, 0.1f, 0.2f, 0.3f, 0.4f,
                // quad 1: fill on tex 7
                1f, 9f, 7f, 1f, 0.5f, 0.6f, 0.7f, 0.8f
        };
        final PackedText packed = new PackedText(
                geometry, true, 2,
                new int[]{7, 7},
                new int[]{1, 2},
                new byte[]{PackedText.COLOR_ROLE_STROKE, PackedText.COLOR_ROLE_FILL},
                null);
        final FontTextDraw draw = FontTextDraw.fromPacked(
                packed, 100f, 200f, 0, 0x80112233, 0xFF445566, true, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

        final RecordingSink sink = new RecordingSink();
        draw.replay(sink);

        assertEquals(1, sink.begins, "同纹理跨颜色角色应合并为单个 GL_QUADS 批次");
        assertEquals(1, sink.ends);
        assertEquals(List.of(7), sink.boundTextures);
        assertEquals(List.of(0x80112233, 0xFF445566), sink.colors);
        assertEquals(8, sink.vertices.size());

        // quad 0: (100, 210), (100, 200), (108, 200), (108, 210)
        assertVertex(sink.vertices.get(0), 100f, 210f, 0.1f, 0.4f);
        assertVertex(sink.vertices.get(1), 100f, 200f, 0.1f, 0.2f);
        assertVertex(sink.vertices.get(2), 108f, 200f, 0.3f, 0.2f);
        assertVertex(sink.vertices.get(3), 108f, 210f, 0.3f, 0.4f);

        // quad 1: (101, 209), (101, 201), (107, 201), (107, 209)
        assertVertex(sink.vertices.get(4), 101f, 209f, 0.5f, 0.8f);
        assertVertex(sink.vertices.get(5), 101f, 201f, 0.5f, 0.6f);
        assertVertex(sink.vertices.get(6), 107f, 201f, 0.7f, 0.6f);
        assertVertex(sink.vertices.get(7), 107f, 209f, 0.7f, 0.8f);
    }

    @Test
    void textureChangeSplitsBatchAndPerQuadColorAppliesPerGlyph() {
        final float[] geometry = {
                0f, 4f, 4f, 0f, 0f, 0f, 1f, 1f,
                5f, 4f, 9f, 0f, 0f, 0f, 1f, 1f
        };
        final PackedText packed = new PackedText(
                geometry, true, 2,
                new int[]{3, 9},
                new int[]{1, 2},
                new byte[]{PackedText.COLOR_ROLE_PER_QUAD, PackedText.COLOR_ROLE_PER_QUAD},
                new int[]{0xFF010203, 0xFF040506});
        final FontTextDraw draw = FontTextDraw.fromPacked(
                packed, 0f, 0f, 0, 0, 0, true, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

        final RecordingSink sink = new RecordingSink();
        draw.replay(sink);

        assertEquals(2, sink.begins);
        assertEquals(2, sink.ends);
        assertEquals(List.of(3, 9), sink.boundTextures);
        assertEquals(List.of(0xFF010203, 0xFF040506), sink.colors);
    }

    private static void assertVertex(final float[] actual, final float x, final float y, final float u, final float v) {
        assertEquals(x, actual[0], 1e-6f);
        assertEquals(y, actual[1], 1e-6f);
        assertEquals(u, actual[2], 1e-6f);
        assertEquals(v, actual[3], 1e-6f);
    }

    private static final class RecordingSink implements VertexSink {
        int begins;
        int ends;
        final List<Integer> boundTextures = new ArrayList<>();
        final List<Integer> colors = new ArrayList<>();
        final List<float[]> vertices = new ArrayList<>();
        private float lastU;
        private float lastV;

        @Override
        public void begin(final int mode) {
            begins++;
        }

        @Override
        public void end() {
            ends++;
        }

        @Override
        public void vertex2f(final float x, final float y) {
            vertices.add(new float[]{x, y, lastU, lastV});
        }

        @Override
        public void vertex3f(final float x, final float y, final float z) {
        }

        @Override
        public void vertex2d(final double x, final double y) {
        }

        @Override
        public void vertex3d(final double x, final double y, final double z) {
        }

        @Override
        public void texCoord2f(final float s, final float t) {
            lastU = s;
            lastV = t;
        }

        @Override
        public void texCoord2d(final double s, final double t) {
        }

        @Override
        public void color4ub(final byte red, final byte green, final byte blue, final byte alpha) {
            final int argb = ((alpha & 0xFF) << 24)
                    | ((red & 0xFF) << 16)
                    | ((green & 0xFF) << 8)
                    | (blue & 0xFF);
            colors.add(argb);
        }

        @Override
        public void color3ub(final byte red, final byte green, final byte blue) {
        }

        @Override
        public void color3f(final float red, final float green, final float blue) {
        }

        @Override
        public void color4f(final float red, final float green, final float blue, final float alpha) {
        }

        @Override
        public void color3d(final double red, final double green, final double blue) {
        }

        @Override
        public void normal3f(final float nx, final float ny, final float nz) {
        }

        @Override
        public void enable(final int cap) {
        }

        @Override
        public void disable(final int cap) {
        }

        @Override
        public void blendFunc(final int src, final int dst) {
        }

        @Override
        public void bindTexture(final int texture) {
            boundTextures.add(texture);
        }
    }
}
