package github.kasuminova.flare2d.bridge.opengl.batch;

import github.kasuminova.flare2d.bridge.opengl.queue.RenderFrame;
import github.kasuminova.flare2d.bridge.opengl.state.RenderExecutionState;
import github.kasuminova.flare2d.bridge.opengl.state.StateDedup;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VertexStreamStencilOpsTest {

    @Test
    void vertexStreamRoundTripsStencilColorMaskAndAlphaFunc() {
        VertexStream stream = new VertexStream();
        stream.stencilFunc(GL11.GL_EQUAL, 1, 0xFF);
        stream.stencilOp(GL11.GL_KEEP, GL11.GL_REPLACE, GL11.GL_INCR);
        stream.colorMask(0b0111);
        stream.alphaFunc(GL11.GL_NOTEQUAL, 0.25f);
        stream.lineWidth(2.5f);
        stream.hint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
        stream.hint(GL11.GL_POLYGON_SMOOTH_HINT, GL11.GL_FASTEST);

        assertTrue(stream.hasPendingMatrixOps());
        assertFalse(stream.hasPendingUntrackedStateOps());

        byte[] data = new byte[stream.length()];
        stream.copyTo(data);

        List<String> calls = new ArrayList<>();
        VertexStream.replay(data, data.length, new RecordingSink(calls));

        assertEquals(List.of(
                "stencilFunc:" + GL11.GL_EQUAL + ":1:255",
                "stencilOp:" + GL11.GL_KEEP + ":" + GL11.GL_REPLACE + ":" + GL11.GL_INCR,
                "colorMask:7",
                "alphaFunc:" + GL11.GL_NOTEQUAL + ":0.25",
                "lineWidth:2.5",
                "hint:" + GL11.GL_LINE_SMOOTH_HINT + ":" + GL11.GL_NICEST,
                "hint:" + GL11.GL_POLYGON_SMOOTH_HINT + ":" + GL11.GL_FASTEST), calls);
    }

    @Test
    void vertexArrayBatchMergesRedundantSameSegmentOpsAndPreservesAcrossDraws() {
        VertexArrayBatch batch = new VertexArrayBatch();
        batch.startReplay();

        batch.stencilFunc(GL11.GL_NEVER, 0, 1);
        batch.stencilFunc(GL11.GL_EQUAL, 1, 1);
        batch.stencilFunc(GL11.GL_EQUAL, 1, 1);
        batch.stencilOp(GL11.GL_REPLACE, GL11.GL_REPLACE, GL11.GL_REPLACE);
        batch.stencilOp(GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_KEEP);
        batch.colorMask(0b0111);
        batch.colorMask(0b1111);
        batch.alphaFunc(GL11.GL_GREATER, 0.5f);
        batch.alphaFunc(GL11.GL_NOTEQUAL, 0.0f);
        batch.lineWidth(1.0f);
        batch.lineWidth(3.0f);
        batch.lineWidth(3.0f);
        batch.hint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_FASTEST);
        batch.hint(GL11.GL_POLYGON_SMOOTH_HINT, GL11.GL_DONT_CARE);
        batch.hint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
        batch.hint(GL11.GL_POLYGON_SMOOTH_HINT, GL11.GL_DONT_CARE);

        batch.sprite(VertexStream.SPRITE_FLAG_BIND_TEXTURE, 10, 0xFFFFFFFF,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                0f, 0f, 32f, 32f, 16f, 16f, 0f, 0f, 0f, 1f, 1f);

        // 跨越绘制后相同值仍可去重，不同值则必须新增而非覆写前一条。
        batch.stencilFunc(GL11.GL_EQUAL, 1, 1);
        batch.stencilFunc(GL11.GL_NEVER, 0, 1);
        batch.colorMask(0b1111);
        batch.colorMask(0b0000);
        batch.lineWidth(3.0f);
        batch.lineWidth(1.5f);
        batch.hint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
        batch.hint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_FASTEST);
        batch.finishReplay();

        assertEquals(12, batch.opCount());
        assertEquals(VertexArrayBatch.OP_STENCIL_FUNC, batch.opKind(0));
        assertEquals(GL11.GL_EQUAL, batch.opArg(0, 0));
        assertEquals(1, batch.opArg(0, 1));
        assertEquals(1, batch.opArg(0, 2));

        assertEquals(VertexArrayBatch.OP_STENCIL_OP, batch.opKind(1));
        assertEquals(GL11.GL_KEEP, batch.opArg(1, 0));

        assertEquals(VertexArrayBatch.OP_COLOR_MASK, batch.opKind(2));
        assertEquals(0b1111, batch.opArg(2, 0));

        assertEquals(VertexArrayBatch.OP_ALPHA_FUNC, batch.opKind(3));
        assertEquals(GL11.GL_NOTEQUAL, batch.opArg(3, 0));
        assertEquals(0.0f, Float.intBitsToFloat(batch.opArg(3, 1)));

        assertEquals(VertexArrayBatch.OP_LINE_WIDTH, batch.opKind(4));
        assertEquals(3.0f, Float.intBitsToFloat(batch.opArg(4, 0)));

        assertEquals(VertexArrayBatch.OP_HINT, batch.opKind(5));
        assertEquals(GL11.GL_LINE_SMOOTH_HINT, batch.opArg(5, 0));
        assertEquals(GL11.GL_NICEST, batch.opArg(5, 1));

        assertEquals(VertexArrayBatch.OP_HINT, batch.opKind(6));
        assertEquals(GL11.GL_POLYGON_SMOOTH_HINT, batch.opArg(6, 0));
        assertEquals(GL11.GL_DONT_CARE, batch.opArg(6, 1));

        assertEquals(VertexArrayBatch.OP_SPRITE, batch.opKind(7));

        assertEquals(VertexArrayBatch.OP_STENCIL_FUNC, batch.opKind(8));
        assertEquals(GL11.GL_NEVER, batch.opArg(8, 0));

        assertEquals(VertexArrayBatch.OP_COLOR_MASK, batch.opKind(9));
        assertEquals(0b0000, batch.opArg(9, 0));

        assertEquals(VertexArrayBatch.OP_LINE_WIDTH, batch.opKind(10));
        assertEquals(1.5f, Float.intBitsToFloat(batch.opArg(10, 0)));

        assertEquals(VertexArrayBatch.OP_HINT, batch.opKind(11));
        assertEquals(GL11.GL_LINE_SMOOTH_HINT, batch.opArg(11, 0));
        assertEquals(GL11.GL_FASTEST, batch.opArg(11, 1));

        assertFalse(batch.canSkipSpriteRedundantStateOp(0));
        assertFalse(batch.canSkipSpriteRedundantStateOp(1));
        assertFalse(batch.canSkipSpriteRedundantStateOp(2));
        assertFalse(batch.canSkipSpriteRedundantStateOp(3));
        assertFalse(batch.canSkipSpriteRedundantStateOp(4));
        assertFalse(batch.canSkipSpriteRedundantStateOp(5));
        assertFalse(batch.canSkipSpriteRedundantStateOp(6));
    }

    @Test
    void vertexArrayBatchAppendTextQuadsMatchesPerVertexSemantics() {
        float[] quads = {
                0f, 10f, 8f, 2f, 0.0f, 0.25f, 0.5f, 0.75f,
                8f, 10f, 16f, 2f, 0.5f, 0.25f, 1.0f, 0.75f
        };

        VertexArrayBatch fastBatch = new VertexArrayBatch();
        fastBatch.startReplay();
        fastBatch.begin(GL11.GL_QUADS);
        fastBatch.appendTextQuads(quads, 0, 2, 100f, 200f, 2.0f, 12, 34, 56, 200);
        fastBatch.end();
        fastBatch.finishReplay();

        VertexArrayBatch refBatch = new VertexArrayBatch();
        refBatch.startReplay();
        VertexSink refSink = new VertexSink() {

            @Override
            public void begin(int mode) {
                refBatch.begin(mode);
            }

            @Override
            public void end() {
                refBatch.end();
            }

            @Override
            public void vertex2f(float x, float y) {
                refBatch.vertex2f(x, y);
            }

            @Override
            public void vertex3f(float x, float y, float z) {
                refBatch.vertex3f(x, y, z);
            }

            @Override
            public void vertex2d(double x, double y) {
                refBatch.vertex2d(x, y);
            }

            @Override
            public void vertex3d(double x, double y, double z) {
                refBatch.vertex3d(x, y, z);
            }

            @Override
            public void texCoord2f(float s, float t) {
                refBatch.texCoord2f(s, t);
            }

            @Override
            public void texCoord2d(double s, double t) {
                refBatch.texCoord2d(s, t);
            }

            @Override
            public void color4ub(byte r, byte g, byte b, byte a) {
                refBatch.color4ub(r, g, b, a);
            }

            @Override
            public void color3ub(byte r, byte g, byte b) {
                refBatch.color3ub(r, g, b);
            }

            @Override
            public void color3f(float r, float g, float b) {
                refBatch.color3f(r, g, b);
            }

            @Override
            public void color4f(float r, float g, float b, float a) {
                refBatch.color4f(r, g, b, a);
            }

            @Override
            public void color3d(double r, double g, double b) {
                refBatch.color3d(r, g, b);
            }

            @Override
            public void normal3f(float nx, float ny, float nz) {
                refBatch.normal3f(nx, ny, nz);
            }

            @Override
            public void enable(int cap) {
                refBatch.enable(cap);
            }

            @Override
            public void disable(int cap) {
                refBatch.disable(cap);
            }

            @Override
            public void blendFunc(int src, int dst) {
                refBatch.blendFunc(src, dst);
            }

            @Override
            public void bindTexture(int texture) {
                refBatch.bindTexture(texture);
            }

        };
        refSink.begin(GL11.GL_QUADS);
        refSink.appendTextQuads(quads, 0, 2, 100f, 200f, 2.0f, 12, 34, 56, 200);
        refSink.end();
        refBatch.finishReplay();

        assertEquals(refBatch.vertexCount(), fastBatch.vertexCount());
        assertEquals(refBatch.opCount(), fastBatch.opCount());
        assertEquals(refBatch.opDrawFlags(0), fastBatch.opDrawFlags(0));
        for (int v = 0; v < refBatch.vertexCount(); v++) {
            for (int c = 0; c < 3; c++) {
                assertEquals(refBatch.posAt(v, c), fastBatch.posAt(v, c), 1e-6f);
            }
            for (int c = 0; c < 2; c++) {
                assertEquals(refBatch.texAt(v, c), fastBatch.texAt(v, c), 1e-6f);
            }
            for (int c = 0; c < 4; c++) {
                assertEquals(refBatch.colorAt(v, c), fastBatch.colorAt(v, c));
            }
        }
    }

    @Test
    void stateDedupTracksStreamStencilColorMaskAndAlphaFunc() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();

        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_STENCIL_FUNC, GL11.GL_EQUAL, 1, 1, 0, true));
        dedup.recordStreamStencilFunc(frame, GL11.GL_EQUAL, 1, 1);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_STENCIL_FUNC, GL11.GL_EQUAL, 1, 1, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_STENCIL_FUNC, GL11.GL_NEVER, 0, 1, 0, true));

        dedup.recordStreamStencilOp(frame, GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_REPLACE);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_STENCIL_OP, GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_REPLACE, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_STENCIL_OP, GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_KEEP, 0, true));

        dedup.recordStreamColorMask(frame, 0b0111);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_COLOR_MASK, 1, 1, 1, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_COLOR_MASK, 1, 1, 1, 1, true));

        int zeroBits = Float.floatToRawIntBits(0.0f);
        int halfBits = Float.floatToRawIntBits(0.5f);
        dedup.recordStreamAlphaFunc(frame, GL11.GL_NOTEQUAL, zeroBits);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_ALPHA_FUNC, GL11.GL_NOTEQUAL, zeroBits, 0, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_ALPHA_FUNC, GL11.GL_NOTEQUAL, halfBits, 0, 0, true));

        int widthTwoBits = Float.floatToRawIntBits(2.0f);
        int widthOneBits = Float.floatToRawIntBits(1.0f);
        dedup.recordStreamLineWidth(frame, widthTwoBits);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_LINE_WIDTH, widthTwoBits, 0, 0, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_LINE_WIDTH, widthOneBits, 0, 0, 0, true));

        dedup.recordStreamHint(frame, GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
        dedup.recordStreamHint(frame, GL11.GL_POLYGON_SMOOTH_HINT, GL11.GL_FASTEST);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_HINT, GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST, 0, 0, true));
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_HINT, GL11.GL_POLYGON_SMOOTH_HINT, GL11.GL_FASTEST, 0, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_HINT, GL11.GL_LINE_SMOOTH_HINT, GL11.GL_FASTEST, 0, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_HINT, GL11.GL_FOG_HINT, GL11.GL_NICEST, 0, 0, true));

        dedup.invalidate();
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_STENCIL_FUNC, GL11.GL_EQUAL, 1, 1, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_STENCIL_OP, GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_REPLACE, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_COLOR_MASK, 1, 1, 1, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_ALPHA_FUNC, GL11.GL_NOTEQUAL, zeroBits, 0, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_LINE_WIDTH, widthTwoBits, 0, 0, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_HINT, GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST, 0, 0, true));
    }

    @Test
    void renderExecutionStateAllowsInstancedOnlyForNotEqualZeroAlphaTest() {
        RenderExecutionState state = new RenderExecutionState();
        assertTrue(state.canUseInstancedShader());

        state.onEnable(GL11.GL_ALPHA_TEST);
        // 默认 alphaFunc 为 GL_ALWAYS，不能走 discard-zero-alpha shader。
        assertFalse(state.canUseInstancedShader());
        assertTrue(state.isAlphaTestBlockingInstanced());

        state.onAlphaFunc(GL11.GL_NOTEQUAL, 0.0f);
        assertTrue(state.isAlphaTestNotEqualZero());
        assertTrue(state.canUseInstancedShader());
        assertFalse(state.isAlphaTestBlockingInstanced());

        state.onPushAttrib(GL11.GL_COLOR_BUFFER_BIT);
        state.onAlphaFunc(GL11.GL_GREATER, 0.5f);
        assertFalse(state.canUseInstancedShader());

        state.onPopAttrib();
        assertTrue(state.isAlphaTestNotEqualZero());
        assertTrue(state.canUseInstancedShader());

        // 显示列表若修改 alphaFunc，执行后必须回退安全路径。
        state.onNewList(42, GL11.GL_COMPILE);
        state.onAlphaFunc(GL11.GL_LESS, 0.1f);
        state.onEndList();
        assertTrue(state.canUseInstancedShader());
        state.onCallList(42);
        assertFalse(state.canUseInstancedShader());

        state.onDisable(GL11.GL_ALPHA_TEST);
        assertTrue(state.canUseInstancedShader());
    }

    private static final class RecordingSink implements VertexSink {

        private final List<String> out;

        RecordingSink(List<String> out) {
            this.out = out;
        }

        @Override
        public void begin(int mode) {
        }

        @Override
        public void end() {
        }

        @Override
        public void vertex2f(float x, float y) {
        }

        @Override
        public void vertex3f(float x, float y, float z) {
        }

        @Override
        public void vertex2d(double x, double y) {
        }

        @Override
        public void vertex3d(double x, double y, double z) {
        }

        @Override
        public void texCoord2f(float s, float t) {
        }

        @Override
        public void texCoord2d(double s, double t) {
        }

        @Override
        public void color4ub(byte r, byte g, byte b, byte a) {
        }

        @Override
        public void color3ub(byte r, byte g, byte b) {
        }

        @Override
        public void color3f(float r, float g, float b) {
        }

        @Override
        public void color4f(float r, float g, float b, float a) {
        }

        @Override
        public void color3d(double r, double g, double b) {
        }

        @Override
        public void normal3f(float nx, float ny, float nz) {
        }

        @Override
        public void enable(int cap) {
        }

        @Override
        public void disable(int cap) {
        }

        @Override
        public void blendFunc(int src, int dst) {
        }

        @Override
        public void bindTexture(int texture) {
        }

        @Override
        public void stencilFunc(int func, int ref, int mask) {
            out.add("stencilFunc:" + func + ":" + ref + ":" + mask);
        }

        @Override
        public void stencilOp(int fail, int zfail, int zpass) {
            out.add("stencilOp:" + fail + ":" + zfail + ":" + zpass);
        }

        @Override
        public void colorMask(int maskBits) {
            out.add("colorMask:" + maskBits);
        }

        @Override
        public void alphaFunc(int func, float ref) {
            out.add("alphaFunc:" + func + ":" + ref);
        }

        @Override
        public void lineWidth(float width) {
            out.add("lineWidth:" + width);
        }

        @Override
        public void hint(int target, int mode) {
            out.add("hint:" + target + ":" + mode);
        }

    }

}
