package github.kasuminova.ssoptimizer.common.font.gl;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.bridge.opengl.batch.VertexSink;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.command.CommandSink;
import github.kasuminova.flare2d.pass.RenderPassDescriptor;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.font.gl.FontDraw.PackedText;
import github.kasuminova.ssoptimizer.common.font.gl.FontTextDraw.EncodedExitState;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
                new int[] {7, 7},
                new int[] {1, 2},
                new byte[] {PackedText.COLOR_ROLE_STROKE, PackedText.COLOR_ROLE_FILL},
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
                new int[] {3, 9},
                new int[] {1, 2},
                new byte[] {PackedText.COLOR_ROLE_PER_QUAD, PackedText.COLOR_ROLE_PER_QUAD},
                new int[] {0xFF010203, 0xFF040506});
        final FontTextDraw draw = FontTextDraw.fromPacked(
                packed, 0f, 0f, 0, 0, 0, true, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

        final RecordingSink sink = new RecordingSink();
        draw.replay(sink);

        assertEquals(2, sink.begins);
        assertEquals(2, sink.ends);
        assertEquals(List.of(3, 9), sink.boundTextures);
        assertEquals(List.of(0xFF010203, 0xFF040506), sink.colors);
    }

    @Test
    void encodeModernPacksInterleavedVerticesAndMergesSameTextureRuns() {
        final float[] geometry = {
                0f, 10f, 8f, 0f, 0.1f, 0.2f, 0.3f, 0.4f,
                1f, 9f, 7f, 1f, 0.5f, 0.6f, 0.7f, 0.8f,
                12f, 10f, 20f, 0f, 0.2f, 0.3f, 0.4f, 0.5f
        };
        final PackedText packed = new PackedText(
                geometry, true, 3,
                new int[] {7, 7, 11},
                new int[] {1, 2, 3},
                new byte[] {PackedText.COLOR_ROLE_STROKE, PackedText.COLOR_ROLE_FILL, PackedText.COLOR_ROLE_SHADOW},
                null);
        final RenderPipeline pipeline = RenderPipeline.create(GlBackend.lwjgl3(), FontDraw.buildAlphaPipelineDescriptor());
        final BlendMode blend = BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        final CommandEncoder encoder = CommandEncoder.create();

        final EncodedExitState exit = FontTextDraw.encodeModern(
                packed, 100f, 200f, 0x40AABBCC, 0x80112233, 0xFF445566, true, pipeline, blend, encoder);
        assertTrue(exit.hasQuads());
        assertTrue(exit.hasLastTexture());
        assertEquals(11, exit.lastTextureId());
        assertEquals(0x40AABBCC, exit.lastColor());

        final CapturingQuadSink sink = new CapturingQuadSink();
        final CommandSegment segment = encoder.seal();
        segment.replay(sink);
        segment.release();

        assertEquals(2, sink.draws.size());
        final RecordedQuadDraw first = sink.draws.get(0);
        assertEquals(7, first.textureId);
        assertEquals(2, first.quadCount);
        assertEquals(2 * 4 * FontTextDraw.VERTEX_BYTES, first.bytes.length);
        assertPackedVertex(first.bytes, 0, 100f, 210f, 0.1f, 0.4f, 0x80112233);
        assertPackedVertex(first.bytes, 1, 100f, 200f, 0.1f, 0.2f, 0x80112233);
        assertPackedVertex(first.bytes, 2, 108f, 200f, 0.3f, 0.2f, 0x80112233);
        assertPackedVertex(first.bytes, 3, 108f, 210f, 0.3f, 0.4f, 0x80112233);
        assertPackedVertex(first.bytes, 4, 101f, 209f, 0.5f, 0.8f, 0xFF445566);
        assertPackedVertex(first.bytes, 7, 107f, 209f, 0.7f, 0.8f, 0xFF445566);

        final RecordedQuadDraw second = sink.draws.get(1);
        assertEquals(11, second.textureId);
        assertEquals(1, second.quadCount);
        assertPackedVertex(second.bytes, 0, 112f, 210f, 0.2f, 0.5f, 0x40AABBCC);
        assertPackedVertex(second.bytes, 2, 120f, 200f, 0.4f, 0.3f, 0x40AABBCC);
    }

    @Test
    void encodeModernNonAtlasInheritsLegacyTextureAndPacksShearedQuads() {
        final float[] geometry = {
                1f, 2f, 0.1f, 0.9f,
                3f, 4f, 0.2f, 0.8f,
                5f, 6f, 0.3f, 0.7f,
                7f, 8f, 0.4f, 0.6f,
                10f, 20f, 0.5f, 0.5f,
                11f, 21f, 0.6f, 0.4f,
                12f, 22f, 0.7f, 0.3f,
                13f, 23f, 0.8f, 0.2f
        };
        final PackedText packed = new PackedText(
                geometry, false, 2,
                new int[] {3, 9},
                new int[] {1, 2},
                new byte[] {PackedText.COLOR_ROLE_PER_QUAD, PackedText.COLOR_ROLE_PER_QUAD},
                new int[] {0xFF010203, 0x7F040506});
        final RenderPipeline pipeline = RenderPipeline.create(GlBackend.lwjgl3(), FontDraw.buildRgbaPipelineDescriptor());
        final BlendMode blend = BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
        final CommandEncoder encoder = CommandEncoder.create();

        final EncodedExitState exit = FontTextDraw.encodeModern(
                packed, 5f, -2f, 0, 0, 0, false, pipeline, blend, encoder);
        assertTrue(exit.hasQuads());
        assertFalse(exit.hasLastTexture());
        assertEquals(0x7F040506, exit.lastColor());

        final CapturingQuadSink sink = new CapturingQuadSink();
        final CommandSegment segment = encoder.seal();
        segment.replay(sink);
        segment.release();

        assertEquals(1, sink.draws.size());
        final RecordedQuadDraw draw = sink.draws.get(0);
        assertEquals(CommandEncoder.TEXTURE_INHERIT_LEGACY, draw.textureId);
        assertEquals(2, draw.quadCount);
        assertEquals(blend, draw.blendOverride);
        assertPackedVertex(draw.bytes, 0, 6f, 0f, 0.1f, 0.9f, 0xFF010203);
        assertPackedVertex(draw.bytes, 3, 12f, 6f, 0.4f, 0.6f, 0xFF010203);
        assertPackedVertex(draw.bytes, 4, 15f, 18f, 0.5f, 0.5f, 0x7F040506);
        assertPackedVertex(draw.bytes, 7, 18f, 21f, 0.8f, 0.2f, 0x7F040506);
    }

    @Test
    void encodeModernReusesCachedVertexSnapshotAndInvalidatesOnParamChange() {
        final float[] geometry = {
                0f, 10f, 8f, 0f, 0.1f, 0.2f, 0.3f, 0.4f,
                10f, 10f, 18f, 0f, 0.5f, 0.6f, 0.7f, 0.8f
        };
        final PackedText packed = new PackedText(
                geometry, true, 2,
                new int[] {7, 7},
                new int[] {1, 2},
                new byte[] {PackedText.COLOR_ROLE_SHADOW, PackedText.COLOR_ROLE_FILL},
                null);
        final RenderPipeline pipeline = RenderPipeline.create(GlBackend.lwjgl3(), FontDraw.buildAlphaPipelineDescriptor());
        final BlendMode blend = BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

        final byte[] firstBytes = captureSingleDrawBytes(packed, 10f, 20f, 0x40112233, 0, 0xFF445566, pipeline, blend);
        final byte[] secondBytes = captureSingleDrawBytes(packed, 10f, 20f, 0x40112233, 0, 0xFF445566, pipeline, blend);
        final byte[] thirdBytes = captureSingleDrawBytes(packed, 10f, 20f, 0x40112233, 0, 0xFF445566, pipeline, blend);
        assertTrue(packed.cachedVertexReady);
        assertArrayEquals(firstBytes, secondBytes);
        assertArrayEquals(firstBytes, thirdBytes);

        final byte[] movedBytes = captureSingleDrawBytes(packed, 30f, 40f, 0x40112233, 0, 0xFF778899, pipeline, blend);
        assertFalse(packed.cachedVertexReady);
        assertPackedVertex(movedBytes, 0, 30f, 50f, 0.1f, 0.4f, 0x40112233);
        assertPackedVertex(movedBytes, 4, 40f, 50f, 0.5f, 0.8f, 0xFF778899);
    }

    private static byte[] captureSingleDrawBytes(final PackedText packed,
                                                 final float offsetX,
                                                 final float offsetY,
                                                 final int shadowColor,
                                                 final int strokeColor,
                                                 final int fillColor,
                                                 final RenderPipeline pipeline,
                                                 final BlendMode blend) {
        final CommandEncoder encoder = CommandEncoder.create();
        FontTextDraw.encodeModern(packed, offsetX, offsetY, shadowColor, strokeColor, fillColor, true, pipeline, blend, encoder);
        final CapturingQuadSink sink = new CapturingQuadSink();
        final CommandSegment segment = encoder.seal();
        segment.replay(sink);
        segment.release();
        assertEquals(1, sink.draws.size());
        return sink.draws.get(0).bytes;
    }

    private static void assertPackedVertex(final byte[] bytes,
                                           final int vertexIndex,
                                           final float x,
                                           final float y,
                                           final float u,
                                           final float v,
                                           final int argb) {
        final ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
        final int offset = vertexIndex * FontTextDraw.VERTEX_BYTES;
        assertEquals(x, buf.getFloat(offset), 1e-6f);
        assertEquals(y, buf.getFloat(offset + 4), 1e-6f);
        assertEquals(u, buf.getFloat(offset + 8), 1e-6f);
        assertEquals(v, buf.getFloat(offset + 12), 1e-6f);
        assertEquals((byte) (argb >>> 16), buf.get(offset + 16));
        assertEquals((byte) (argb >>> 8), buf.get(offset + 17));
        assertEquals((byte) argb, buf.get(offset + 18));
        assertEquals((byte) (argb >>> 24), buf.get(offset + 19));
        assertEquals(0.0f, buf.getFloat(offset + FontTextDraw.TEX_SLOT_OFFSET), 1e-6f);
    }

    private record RecordedQuadDraw(
            int textureId,
            @Nullable BlendMode blendOverride,
            int quadCount,
            byte[] bytes
    ) {
    }

    private static final class CapturingQuadSink implements CommandSink {

        final List<RecordedQuadDraw> draws = new ArrayList<>();

        @Override
        public void onDrawInstanced(final RenderPipeline pipeline, final @Nullable BlendMode blendOverride,
                                    final int textureId, final ByteBuffer dataPage, final int offset,
                                    final int byteLength, final int instanceCount) {
        }

        @Override
        public void onBeginRenderPass(final RenderPassDescriptor descriptor) {
        }

        @Override
        public void onEndRenderPass() {
        }

        @Override
        public void onDrawArrays(final RenderPipeline pipeline, final @Nullable BlendMode blendOverride,
                                 final int textureId, final ByteBuffer dataPage, final int offset,
                                 final int byteLength, final int vertexCount) {
        }

        @Override
        public void onDrawQuads(final RenderPipeline pipeline, final @Nullable BlendMode blendOverride,
                                final int textureId, final int @Nullable [] textures, final int textureCount,
                                final ByteBuffer dataPage, final int offset, final int byteLength,
                                final int quadCount) {
            assertNull(textures);
            assertEquals(-1, textureCount);
            final byte[] copy = new byte[byteLength];
            dataPage.get(offset, copy);
            draws.add(new RecordedQuadDraw(textureId, blendOverride, quadCount, copy));
        }

        @Override
        public void onDrawIndexed(final RenderPipeline pipeline, final @Nullable BlendMode blendOverride,
                                  final int textureId, final int elementBufferId, final int indexCount,
                                  final int indexType, final long indicesOffset, final ByteBuffer dataPage,
                                  final int offset, final int byteLength, final int vertexCount) {
        }

        @Override
        public void onUploadBuffer(final int target, final int bufferId, final long dstOffset,
                                   final ByteBuffer dataPage, final int offset, final int byteLength) {
        }

        @Override
        public void onCopyBuffer(final int srcBufferId, final long srcOffset, final int dstBufferId,
                                 final long dstOffset, final long byteLength) {
        }

        @Override
        public void onReadPixels(final int x, final int y, final int width, final int height,
                                 final int format, final int type, final ByteBuffer dst) {
        }

        @Override
        public void onLegacy(final Runnable legacyAction) {
        }

    }

    private static void assertVertex(final float[] actual, final float x, final float y, final float u, final float v) {
        assertEquals(x, actual[0], 1e-6f);
        assertEquals(y, actual[1], 1e-6f);
        assertEquals(u, actual[2], 1e-6f);
        assertEquals(v, actual[3], 1e-6f);
    }

    private static final class RecordingSink implements VertexSink {

        int                 begins;
        int                 ends;
        final List<Integer> boundTextures = new ArrayList<>();
        final List<Integer> colors        = new ArrayList<>();
        final List<float[]> vertices      = new ArrayList<>();
        private float       lastU;
        private float       lastV;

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
            vertices.add(new float[] {x, y, lastU, lastV});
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
