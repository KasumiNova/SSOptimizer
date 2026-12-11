package github.kasuminova.ssoptimizer.bridge.batch;

import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.opengl.FakeRenderQueue;
import github.kasuminova.ssoptimizer.bridge.opengl.GL11;
import github.kasuminova.ssoptimizer.bridge.opengl.GL20;
import github.kasuminova.ssoptimizer.bridge.sprite.ModernSpriteBackend;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StreamUniformOpsTest {

    private FakeRenderQueue queue;
    private boolean savedStreamMatrixOps;
    private boolean savedStreamStateOps;
    private boolean savedStateDedup;
    private boolean savedShadowDedup;

    @BeforeEach
    void setUp() {
        savedStreamMatrixOps = BridgeSupport.streamMatrixOpsEnabled;
        savedStreamStateOps = BridgeSupport.streamStateOpsEnabled;
        savedStateDedup = BridgeSupport.stateDedupEnabled;
        savedShadowDedup = BridgeSupport.shadowStateDedupEnabled;
        queue = new FakeRenderQueue();
        GL11.install(queue);
        BridgeSupport.streamMatrixOpsEnabled = true;
        BridgeSupport.streamStateOpsEnabled = true;
        BridgeSupport.stateDedupEnabled = true;
        BridgeSupport.shadowStateDedupEnabled = true;
    }

    @AfterEach
    void tearDown() {
        BridgeSupport.streamMatrixOpsEnabled = savedStreamMatrixOps;
        BridgeSupport.streamStateOpsEnabled = savedStreamStateOps;
        BridgeSupport.stateDedupEnabled = savedStateDedup;
        BridgeSupport.shadowStateDedupEnabled = savedShadowDedup;
        GL11.uninstall();
    }

    @Test
    void vertexStreamAndBatchRoundTripAllFiveUniformOpsInOrder() {
        final VertexStream stream = new VertexStream();
        stream.begin(org.lwjgl.opengl.GL11.GL_QUADS);
        stream.vertex2f(0.0f, 0.0f);
        stream.vertex2f(1.0f, 0.0f);
        stream.vertex2f(1.0f, 1.0f);
        stream.vertex2f(0.0f, 1.0f);
        stream.end();

        stream.uniform1i(3, 42);
        stream.uniform1f(4, -1.25f);
        stream.uniform2f(5, 0.5f, -2.5f);
        stream.uniform3f(6, 1.0f, 2.0f, 3.0f);
        stream.uniform4f(7, 0.25f, 0.5f, 0.75f, 1.0f);
        stream.sprite(VertexStream.SPRITE_FLAG_BIND_TEXTURE, 99, 0xFFFFFFFF,
                org.lwjgl.opengl.GL11.GL_SRC_ALPHA, org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA,
                10.0f, 20.0f, 32.0f, 16.0f, 16.0f, 8.0f, 0.0f,
                0.0f, 0.0f, 1.0f, 1.0f);

        assertTrue(stream.hasPendingMatrixOps(), "Uniform 写入应仅标记 pendingMatrixOps");
        assertFalse(stream.hasPendingUntrackedStateOps(), "Uniform 写入不得污染 shadow-state 未跟踪标记");

        final int length = stream.length();
        final byte[] data = new byte[length];
        stream.copyTo(data);

        final RecordingSink sink = new RecordingSink();
        VertexStream.replay(data, length, sink);
        assertEquals(List.of(
                "begin:7",
                "end",
                "u1i:3=42",
                "u1f:4=-1.25",
                "u2f:5=0.5,-2.5",
                "u3f:6=1.0,2.0,3.0",
                "u4f:7=0.25,0.5,0.75,1.0",
                "sprite:99"), sink.events);

        final VertexArrayBatch batch = new VertexArrayBatch();
        VertexStream.replay(data, length, batch);
        assertEquals(7, batch.opCount());
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(0));
        assertEquals(VertexArrayBatch.OP_UNIFORM_1I, batch.opKind(1));
        assertEquals(3, batch.opArg(1, 0));
        assertEquals(42, batch.opArg(1, 1));
        assertEquals(VertexArrayBatch.OP_UNIFORM_1F, batch.opKind(2));
        assertEquals(4, batch.opArg(2, 0));
        assertEquals(-1.25f, Float.intBitsToFloat(batch.opArg(2, 1)));
        assertEquals(VertexArrayBatch.OP_UNIFORM_2F, batch.opKind(3));
        assertEquals(0.5f, Float.intBitsToFloat(batch.opArg(3, 1)));
        assertEquals(-2.5f, Float.intBitsToFloat(batch.opArg(3, 2)));
        assertEquals(VertexArrayBatch.OP_UNIFORM_3F, batch.opKind(4));
        assertEquals(3.0f, Float.intBitsToFloat(batch.opArg(4, 3)));
        assertEquals(VertexArrayBatch.OP_UNIFORM_4F, batch.opKind(5));
        assertEquals(7, batch.opArg(5, 0));
        assertEquals(0.25f, Float.intBitsToFloat(batch.opArg(5, 1)));
        assertEquals(0.5f, Float.intBitsToFloat(batch.opArg(5, 2)));
        assertEquals(0.75f, Float.intBitsToFloat(batch.opArg(5, 3)));
        assertEquals(1.0f, Float.intBitsToFloat(batch.opArg(5, 4)));
        assertEquals(VertexArrayBatch.OP_SPRITE, batch.opKind(6));
    }

    @Test
    void minusOneLocationIsSilentNoopWhileOtherInvalidLocationsArePreserved() {
        GL20.glUniform1i(-1, 1);
        GL20.glUniform1f(-1, 1.0f);
        GL20.glUniform2f(-1, 1.0f, 2.0f);
        GL20.glUniform3f(-1, 1.0f, 2.0f, 3.0f);
        GL20.glUniform4f(-1, 1.0f, 2.0f, 3.0f, 4.0f);

        assertTrue(BridgeSupport.vertexStream().isEmpty(), "location == -1 不应写入顶点流");
        assertEquals(0, queue.recorded.size(), "location == -1 不应向渲染队列提交命令");

        GL20.glUniform1i(-2, 7);
        assertFalse(BridgeSupport.vertexStream().isEmpty(), "非 -1 负数 location 必须保留原始错误语义");
    }

    @Test
    void glUniformStreamsWithSpritesWithoutFlushingOrInvalidatingShadowState() {
        GL11.glEnable(org.lwjgl.opengl.GL11.GL_BLEND);
        GL11.streamSprite(11, true, false, 0xFFFFFFFF,
                org.lwjgl.opengl.GL11.GL_SRC_ALPHA, org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA,
                0.0f, 0.0f, 16.0f, 16.0f, 8.0f, 8.0f, 0.0f,
                0.0f, 0.0f, 1.0f, 1.0f);
        GL20.glUniform1f(2, 0.75f);
        GL20.glUniform4f(3, 1.0f, 0.5f, 0.25f, 1.0f);
        GL11.streamSprite(12, true, false, 0xFFFFFFFF,
                org.lwjgl.opengl.GL11.GL_SRC_ALPHA, org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA,
                20.0f, 0.0f, 16.0f, 16.0f, 8.0f, 8.0f, 0.0f,
                0.0f, 0.0f, 1.0f, 1.0f);

        assertEquals(0, queue.recorded.size(), "Sprite 与 Uniform 交错应合并在同一个挂起流中，不得提前切批");

        // shadow-state 在 Uniform 并流后仍保持有效：streamSprite 离开态为 BLEND=false、TEXTURE_2D=true。
        final int lenBeforeRedundant = BridgeSupport.vertexStream().length();
        GL11.glDisable(org.lwjgl.opengl.GL11.GL_BLEND);
        GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
        assertEquals(lenBeforeRedundant, BridgeSupport.vertexStream().length(),
                "Uniform 不得清空 StateDedup shadow-state，冗余状态应继续被跳过");

        BridgeSupport.flushVertexStream();
        assertEquals(1, queue.recorded.size(), "整段 Sprite + Uniform 应合并为单个 VertexBatchCommand 提交");
    }

    @Test
    void redundantStateLookaheadDoesNotCrossUniformAndVboSessionIsPreserved() {
        final VertexArrayBatch batch = new VertexArrayBatch();
        batch.startReplay();
        batch.enable(org.lwjgl.opengl.GL11.GL_BLEND);
        batch.uniform1f(1, 0.5f);
        batch.sprite(VertexStream.SPRITE_FLAG_BIND_TEXTURE, 5, 0xFFFFFFFF,
                org.lwjgl.opengl.GL11.GL_SRC_ALPHA, org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA,
                0.0f, 0.0f, 10.0f, 10.0f, 5.0f, 5.0f, 0.0f,
                0.0f, 0.0f, 1.0f, 1.0f);
        batch.finishReplay();

        assertFalse(batch.canSkipSpriteRedundantStateOp(0),
                "幂等状态前瞻不得越过 OP_UNIFORM 指令");
        assertTrue(ModernSpriteBackend.shouldPreserveSessionOnUniform(ModernSpriteBackend.SessionMode.VBO));
        assertTrue(ModernSpriteBackend.shouldPreserveSessionOnUniform(ModernSpriteBackend.SessionMode.NONE));
        assertFalse(ModernSpriteBackend.shouldPreserveSessionOnUniform(ModernSpriteBackend.SessionMode.INSTANCED));
    }

    private static final class RecordingSink implements VertexSink {
        final List<String> events = new ArrayList<>();

        @Override
        public void begin(int mode) {
            events.add("begin:" + mode);
        }

        @Override
        public void end() {
            events.add("end");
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
        public void color4ub(byte red, byte green, byte blue, byte alpha) {
        }

        @Override
        public void color3ub(byte red, byte green, byte blue) {
        }

        @Override
        public void color3f(float red, float green, float blue) {
        }

        @Override
        public void color4f(float red, float green, float blue, float alpha) {
        }

        @Override
        public void color3d(double red, double green, double blue) {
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
        public void sprite(int flags, int textureId, int rgba, int blendSrc, int blendDest,
                           float x, float y, float width, float height,
                           float centerX, float centerY, float angle,
                           float u, float v, float texWidth, float texHeight) {
            events.add("sprite:" + textureId);
        }

        @Override
        public void uniform1i(int location, int v0) {
            events.add("u1i:" + location + "=" + v0);
        }

        @Override
        public void uniform1f(int location, float v0) {
            events.add("u1f:" + location + "=" + v0);
        }

        @Override
        public void uniform2f(int location, float v0, float v1) {
            events.add("u2f:" + location + "=" + v0 + "," + v1);
        }

        @Override
        public void uniform3f(int location, float v0, float v1, float v2) {
            events.add("u3f:" + location + "=" + v0 + "," + v1 + "," + v2);
        }

        @Override
        public void uniform4f(int location, float v0, float v1, float v2, float v3) {
            events.add("u4f:" + location + "=" + v0 + "," + v1 + "," + v2 + "," + v3);
        }
    }
}
