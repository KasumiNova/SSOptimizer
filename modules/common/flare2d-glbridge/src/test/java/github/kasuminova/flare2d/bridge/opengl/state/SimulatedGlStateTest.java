package github.kasuminova.flare2d.bridge.opengl.state;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SimulatedGlStateTest {

    private static final float EPS = 1e-6f;

    private static FloatBuffer directFloatBuffer(final int capacity) {
        return ByteBuffer.allocateDirect(capacity * 4).asFloatBuffer();
    }

    private static float[] matrixOf(final SimulatedGlState state, final int pname) {
        final FloatBuffer out = directFloatBuffer(16);
        assertTrue(state.getFloat(pname, out), "矩阵 getter 仿真必须命中: " + pname);
        assertEquals(0, out.position(), "必须保持 buffer position 不变");
        final float[] values = new float[16];
        out.get(values);
        return values;
    }

    private static void assertIdentity(final float[] m) {
        for (int i = 0; i < 16; i++) {
            final float expected = (i % 5) == 0 ? 1.0f : 0.0f;
            assertEquals(expected, m[i], EPS, "单位阵元素[" + i + "]");
        }
    }

    @Test
    void initialMatricesAreIdentity() {
        final SimulatedGlState state = new SimulatedGlState();
        assertIdentity(matrixOf(state, GL11.GL_MODELVIEW_MATRIX));
        assertIdentity(matrixOf(state, GL11.GL_PROJECTION_MATRIX));
        assertIdentity(matrixOf(state, GL11.GL_TEXTURE_MATRIX));
    }

    @Test
    void translateThenScaleComposesAsRightMultiply() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onTranslate(1, 2, 3);
        state.onScale(2, 2, 2);
        // M = I * T * S：列 0/1/2 被缩放，末列为平移量
        final float[] m = matrixOf(state, GL11.GL_MODELVIEW_MATRIX);
        assertEquals(2.0f, m[0], EPS);
        assertEquals(2.0f, m[5], EPS);
        assertEquals(2.0f, m[10], EPS);
        assertEquals(1.0f, m[12], EPS);
        assertEquals(2.0f, m[13], EPS);
        assertEquals(3.0f, m[14], EPS);
        assertEquals(1.0f, m[15], EPS);
    }

    @Test
    void rotateNinetyDegreesAroundZ() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onRotate(90, 0, 0, 1);
        final float[] m = matrixOf(state, GL11.GL_MODELVIEW_MATRIX);
        // 列主序：col0=(cos,sin,0,0)=(0,1,0,0)，col1=(-sin,cos,0,0)=(-1,0,0,0)
        assertEquals(0.0f, m[0], EPS);
        assertEquals(1.0f, m[1], EPS);
        assertEquals(-1.0f, m[4], EPS);
        assertEquals(0.0f, m[5], EPS);
    }

    @Test
    void orthoAppliesToSelectedMatrixModeOnly() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onMatrixMode(GL11.GL_PROJECTION);
        state.onOrtho(0, 100, 0, 50, -1, 1);
        final float[] p = matrixOf(state, GL11.GL_PROJECTION_MATRIX);
        assertEquals(0.02f, p[0], EPS);
        assertEquals(0.04f, p[5], EPS);
        assertEquals(-1.0f, p[10], EPS);
        assertEquals(-1.0f, p[12], EPS);
        assertEquals(-1.0f, p[13], EPS);
        assertEquals(0.0f, p[14], EPS);
        assertEquals(1.0f, p[15], EPS);
        assertIdentity(matrixOf(state, GL11.GL_MODELVIEW_MATRIX));
    }

    @Test
    void pushPopMatrixRestoresTop() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onTranslate(5, 6, 7);
        state.onPushMatrix();
        state.onLoadIdentity();
        assertIdentity(matrixOf(state, GL11.GL_MODELVIEW_MATRIX));
        state.onPopMatrix();
        final float[] m = matrixOf(state, GL11.GL_MODELVIEW_MATRIX);
        assertEquals(5.0f, m[12], EPS);
        assertEquals(6.0f, m[13], EPS);
        assertEquals(7.0f, m[14], EPS);
    }

    @Test
    void loadAndMultMatrixFromDoubleBuffer() {
        final SimulatedGlState state = new SimulatedGlState();
        final DoubleBuffer load = ByteBuffer.allocateDirect(16 * 8).asDoubleBuffer();
        for (int i = 0; i < 16; i++) {
            load.put(i + 0.5);
        }
        load.flip();
        state.onLoadMatrix(load);
        final float[] m = matrixOf(state, GL11.GL_MODELVIEW_MATRIX);
        for (int i = 0; i < 16; i++) {
            assertEquals((float) (i + 0.5), m[i], EPS, "load 元素[" + i + "]");
        }
        // 以单位阵右乘：M * I = M
        final DoubleBuffer identity = ByteBuffer.allocateDirect(16 * 8).asDoubleBuffer();
        for (int i = 0; i < 16; i++) {
            identity.put((i % 5) == 0 ? 1.0 : 0.0);
        }
        identity.flip();
        state.onMultMatrix(identity);
        final float[] after = matrixOf(state, GL11.GL_MODELVIEW_MATRIX);
        for (int i = 0; i < 16; i++) {
            assertEquals(m[i], after[i], EPS, "mult 单位阵后元素[" + i + "]不变");
        }
    }

    @Test
    void scalarGroupsAreTracked() {
        final SimulatedGlState state = new SimulatedGlState();
        assertEquals(0, state.getInteger(GL20.GL_CURRENT_PROGRAM));
        state.onUseProgram(42);
        assertEquals(42, state.getInteger(GL20.GL_CURRENT_PROGRAM));

        assertEquals(GL13.GL_TEXTURE0, state.getInteger(GL13.GL_ACTIVE_TEXTURE));
        state.onActiveTexture(GL13.GL_TEXTURE0 + 3);
        assertEquals(GL13.GL_TEXTURE0 + 3, state.getInteger(GL13.GL_ACTIVE_TEXTURE));

        assertEquals(GL11.GL_BACK, state.getInteger(GL11.GL_DRAW_BUFFER));
        state.onDrawBuffer(GL11.GL_FRONT);
        assertEquals(GL11.GL_FRONT, state.getInteger(GL11.GL_DRAW_BUFFER));

        assertEquals(GL11.GL_MODELVIEW, state.getInteger(GL11.GL_MATRIX_MODE));
        state.onMatrixMode(GL11.GL_PROJECTION);
        assertEquals(GL11.GL_PROJECTION, state.getInteger(GL11.GL_MATRIX_MODE));
    }

    @Test
    void viewportIsInvalidUntilFirstRecord() {
        final SimulatedGlState state = new SimulatedGlState();
        assertNull(state.getInteger(GL11.GL_VIEWPORT), "首个 glViewport 前必须失效");
        assertFalse(state.getInteger(GL11.GL_VIEWPORT, IntBuffer.allocate(4)));
        state.onViewport(1, 2, 300, 200);
        assertEquals(1, state.getInteger(GL11.GL_VIEWPORT));
        final IntBuffer out = IntBuffer.allocate(4);
        assertTrue(state.getInteger(GL11.GL_VIEWPORT, out));
        assertEquals(0, out.position());
        assertEquals(1, out.get(0));
        assertEquals(2, out.get(1));
        assertEquals(300, out.get(2));
        assertEquals(200, out.get(3));
    }

    @Test
    void textureBindingsArePerUnitAndClearedOnDelete() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onBindTexture(GL11.GL_TEXTURE_2D, 11);
        assertEquals(11, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        state.onActiveTexture(GL13.GL_TEXTURE0 + 1);
        assertEquals(0, state.getInteger(GL11.GL_TEXTURE_BINDING_2D), "另一单元互不影响");
        state.onBindTexture(GL11.GL_TEXTURE_2D, 22);
        state.onActiveTexture(GL13.GL_TEXTURE0);
        assertEquals(11, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        state.onDeleteTexture(11);
        assertEquals(0, state.getInteger(GL11.GL_TEXTURE_BINDING_2D), "删除后绑定清零");
        state.onActiveTexture(GL13.GL_TEXTURE0 + 1);
        assertEquals(22, state.getInteger(GL11.GL_TEXTURE_BINDING_2D), "其余单元不受影响");
    }

    @Test
    void popAttribRestoresSnapshotByMaskBits() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onViewport(0, 0, 100, 100);
        state.onPushAttrib(GL11.GL_VIEWPORT_BIT);
        state.onViewport(5, 6, 700, 500);
        state.onPopAttrib();
        // VIEWPORT_BIT：pop 恢复 push 时的快照
        assertEquals(0, state.getInteger(GL11.GL_VIEWPORT));
        final IntBuffer out = IntBuffer.allocate(4);
        assertTrue(state.getInteger(GL11.GL_VIEWPORT, out));
        assertEquals(0, out.position());
        assertEquals(0, out.get(0));
        assertEquals(0, out.get(1));
        assertEquals(100, out.get(2));
        assertEquals(100, out.get(3));

        state.onMatrixMode(GL11.GL_PROJECTION);
        state.onPushAttrib(GL11.GL_TRANSFORM_BIT);
        state.onMatrixMode(GL11.GL_TEXTURE);
        state.onPopAttrib();
        assertEquals(GL11.GL_PROJECTION, state.getInteger(GL11.GL_MATRIX_MODE),
                "TRANSFORM_BIT：pop 恢复 push 时的 matrixMode");

        // 未按位保存的分组不受 pop 影响
        state.onViewport(1, 1, 50, 50);
        state.onPushAttrib(GL11.GL_TRANSFORM_BIT);
        state.onViewport(2, 2, 60, 60);
        state.onPopAttrib();
        assertEquals(2, state.getInteger(GL11.GL_VIEWPORT), "TRANSFORM_BIT 不触碰 viewport");
    }

    @Test
    void popAttribWithoutPairIsNoOp() {
        // GL 规范：栈下溢仅报 GL_STACK_UNDERFLOW，状态不变；簿记同样保持不变
        final SimulatedGlState state = new SimulatedGlState();
        state.onViewport(7, 8, 100, 100);
        state.onMatrixMode(GL11.GL_PROJECTION);
        state.onPopAttrib();
        assertEquals(7, state.getInteger(GL11.GL_VIEWPORT), "下溢 pop 为空操作，viewport 不变");
        assertEquals(GL11.GL_PROJECTION, state.getInteger(GL11.GL_MATRIX_MODE),
                "下溢 pop 为空操作，matrixMode 不变");
    }

    @Test
    void drawBuffersTracksFirstBuffer() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onDrawBuffer(GL11.GL_BACK);
        // glDrawBuffers([FRONT, ...]) 的单值查询语义即 DRAW_BUFFER0=FRONT
        state.onDrawBuffers(GL11.GL_FRONT);
        assertEquals(GL11.GL_FRONT, state.getInteger(GL11.GL_DRAW_BUFFER));
        state.onDrawBuffer(GL11.GL_BACK);
        assertEquals(GL11.GL_BACK, state.getInteger(GL11.GL_DRAW_BUFFER));
    }

    @Test
    void untrackedPnamesReturnNull() {
        final SimulatedGlState state = new SimulatedGlState();
        assertNull(state.getInteger(GL11.GL_FOG_COLOR));
        assertFalse(state.getInteger(GL11.GL_FOG_COLOR, IntBuffer.allocate(4)));
        assertFalse(state.getFloat(GL11.GL_FOG_COLOR, directFloatBuffer(16)));
        assertEquals(0, state.getInteger(GL11.GL_BLEND));
        assertEquals(0.0f, state.getFloat(GL11.GL_BLEND));
    }

    @Test
    void contextRecreatedResetsToDefaults() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onUseProgram(9);
        state.onActiveTexture(GL13.GL_TEXTURE0 + 2);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 33);
        state.onViewport(1, 1, 50, 50);
        state.onMatrixMode(GL11.GL_PROJECTION);
        state.onTranslate(1, 2, 3);
        state.onPushAttrib(GL11.GL_VIEWPORT_BIT);

        state.onContextRecreated();

        assertEquals(0, state.getInteger(GL20.GL_CURRENT_PROGRAM));
        assertEquals(GL13.GL_TEXTURE0, state.getInteger(GL13.GL_ACTIVE_TEXTURE));
        assertEquals(0, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        assertNull(state.getInteger(GL11.GL_VIEWPORT));
        assertEquals(GL11.GL_MODELVIEW, state.getInteger(GL11.GL_MATRIX_MODE));
        assertIdentity(matrixOf(state, GL11.GL_PROJECTION_MATRIX));
        // attrib 栈一并复位：再次 pop 为下溢空操作，不得抛异常
        state.onPopAttrib();
        assertNull(state.getInteger(GL11.GL_VIEWPORT));
    }

    @Test
    void colorMatrixModeOperationsAreIgnoredButModeIsTracked() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onMatrixMode(GL11.GL_COLOR);
        state.onLoadIdentity();
        state.onTranslate(9, 9, 9);
        assertEquals(GL11.GL_COLOR, state.getInteger(GL11.GL_MATRIX_MODE));
        state.onMatrixMode(GL11.GL_MODELVIEW);
        assertIdentity(matrixOf(state, GL11.GL_MODELVIEW_MATRIX));
    }

    @Test
    void matrixStackOverflowKeepsTopUnchanged() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onTranslate(1, 0, 0);
        for (int i = 0; i < SimulatedGlState.MAX_MATRIX_STACK + 8; i++) {
            state.onPushMatrix();
        }
        final float[] m = matrixOf(state, GL11.GL_MODELVIEW_MATRIX);
        assertEquals(1.0f, m[12], EPS, "溢出后栈顶保持（真实 GL 报 STACK_OVERFLOW 且栈不变）");
    }

    @Test
    void enableCapsDefaultDisabledAndTracked() {
        final SimulatedGlState state = new SimulatedGlState();
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_TEXTURE_2D));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_BLEND));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_ALPHA_TEST));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_STENCIL_TEST));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_SCISSOR_TEST));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_DEPTH_TEST));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_CULL_FACE));
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_DITHER));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_TEXTURE_GEN_S));
        assertNull(state.getBoolean(GL11.GL_AUTO_NORMAL), "未跟踪能力必须回退阻塞通道");

        state.onEnable(GL11.GL_BLEND);
        state.onEnable(GL11.GL_STENCIL_TEST);
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_BLEND));
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_STENCIL_TEST));
        state.onDisable(GL11.GL_BLEND);
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_BLEND));
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_STENCIL_TEST), "其余能力互不影响");
    }

    @Test
    void pushAttribEnableBitRestoresAllTrackedCaps() {
        final SimulatedGlState state = new SimulatedGlState();
        // ENABLE_BIT 双归属：五个跟踪能力的 enable 位全部入 enable 组
        state.onPushAttrib(GL11.GL_ENABLE_BIT);
        state.onEnable(GL11.GL_TEXTURE_2D);
        state.onEnable(GL11.GL_BLEND);
        state.onEnable(GL11.GL_ALPHA_TEST);
        state.onEnable(GL11.GL_STENCIL_TEST);
        state.onEnable(GL11.GL_SCISSOR_TEST);
        state.onPopAttrib();
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_TEXTURE_2D));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_BLEND));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_ALPHA_TEST));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_STENCIL_TEST));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_SCISSOR_TEST));
    }

    @Test
    void pushAttribFunctionalGroupsRestoreOnlyOwnCaps() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onEnable(GL11.GL_TEXTURE_2D);
        state.onPushAttrib(GL11.GL_TEXTURE_BIT);
        state.onDisable(GL11.GL_TEXTURE_2D);
        state.onEnable(GL11.GL_BLEND);
        state.onPopAttrib();
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_TEXTURE_2D),
                "TEXTURE_BIT 恢复 TEXTURE_2D enable");
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_BLEND),
                "TEXTURE_BIT 不触碰 BLEND enable");

        state.onPushAttrib(GL11.GL_STENCIL_BUFFER_BIT);
        state.onEnable(GL11.GL_STENCIL_TEST);
        state.onEnable(GL11.GL_SCISSOR_TEST);
        state.onPopAttrib();
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_STENCIL_TEST),
                "STENCIL_BUFFER_BIT 恢复 STENCIL_TEST enable");
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_SCISSOR_TEST),
                "STENCIL_BUFFER_BIT 不触碰 SCISSOR_TEST enable");
    }

    @Test
    void blendEquationAndAlphaStateTrackedAndRestored() {
        final SimulatedGlState state = new SimulatedGlState();
        assertEquals(GL14.GL_FUNC_ADD, state.getInteger(GL14.GL_BLEND_EQUATION));
        assertEquals(GL11.GL_ALWAYS, state.getInteger(GL11.GL_ALPHA_TEST_FUNC));

        state.onBlendEquation(GL14.GL_FUNC_REVERSE_SUBTRACT);
        state.onAlphaFunc(GL11.GL_GEQUAL, 0.5f);
        assertEquals(GL14.GL_FUNC_REVERSE_SUBTRACT, state.getInteger(GL14.GL_BLEND_EQUATION));
        assertEquals(GL11.GL_GEQUAL, state.getInteger(GL11.GL_ALPHA_TEST_FUNC));
        final FloatBuffer ref = directFloatBuffer(16);
        assertTrue(state.getFloat(GL11.GL_ALPHA_TEST_REF, ref));
        assertEquals(0.5f, ref.get(0), EPS);

        // COLOR_BUFFER_BIT 快照恢复两个标量
        state.onPushAttrib(GL11.GL_COLOR_BUFFER_BIT);
        state.onBlendEquation(GL14.GL_FUNC_ADD);
        state.onAlphaFunc(GL11.GL_NEVER, 0.1f);
        state.onPopAttrib();
        assertEquals(GL14.GL_FUNC_REVERSE_SUBTRACT, state.getInteger(GL14.GL_BLEND_EQUATION));
        assertEquals(GL11.GL_GEQUAL, state.getInteger(GL11.GL_ALPHA_TEST_FUNC));
        final FloatBuffer refAfter = directFloatBuffer(16);
        assertTrue(state.getFloat(GL11.GL_ALPHA_TEST_REF, refAfter));
        assertEquals(0.5f, refAfter.get(0), EPS);

        // ENABLE_BIT 不含这两个标量：pop 后不恢复
        state.onPushAttrib(GL11.GL_ENABLE_BIT);
        state.onBlendEquation(GL14.GL_MIN);
        state.onPopAttrib();
        assertEquals(GL14.GL_MIN, state.getInteger(GL14.GL_BLEND_EQUATION),
                "ENABLE_BIT 不覆盖 blendEquation");
    }

    @Test
    void bufferBindingsTrackedAndClientAttribRestoresArrayBinding() {
        final SimulatedGlState state = new SimulatedGlState();
        assertEquals(0, state.getInteger(GL15.GL_ARRAY_BUFFER_BINDING));
        assertEquals(0, state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING));

        state.onBindBuffer(GL15.GL_ARRAY_BUFFER, 7);
        state.onBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 9);
        assertEquals(7, state.getInteger(GL15.GL_ARRAY_BUFFER_BINDING));
        assertEquals(9, state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING));

        state.onPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        state.onBindBuffer(GL15.GL_ARRAY_BUFFER, 42);
        state.onBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 43);
        state.onPopClientAttrib();
        assertEquals(7, state.getInteger(GL15.GL_ARRAY_BUFFER_BINDING),
                "CLIENT_VERTEX_ARRAY_BIT 恢复 ARRAY_BUFFER 绑定");
        assertEquals(43, state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING),
                "ELEMENT_ARRAY_BUFFER 是 server 状态，client attrib 不恢复");
    }

    @Test
    void unpairedPopIsNoOpForNewGroups() {
        // 与 server 栈同理：下溢 pop 为空操作，所有分组簿记保持不变
        final SimulatedGlState state = new SimulatedGlState();
        state.onEnable(GL11.GL_BLEND);
        state.onBlendEquation(GL14.GL_FUNC_REVERSE_SUBTRACT);
        state.onAlphaFunc(GL11.GL_GEQUAL, 0.5f);
        state.onPopAttrib();
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_BLEND), "下溢 pop 为空操作，enable 位不变");
        assertEquals(GL14.GL_FUNC_REVERSE_SUBTRACT, state.getInteger(GL14.GL_BLEND_EQUATION),
                "下溢 pop 为空操作，blendEquation 不变");
        assertEquals(GL11.GL_GEQUAL, state.getInteger(GL11.GL_ALPHA_TEST_FUNC),
                "下溢 pop 为空操作，alpha 状态不变");
        final FloatBuffer ref = directFloatBuffer(16);
        assertTrue(state.getFloat(GL11.GL_ALPHA_TEST_REF, ref));
        assertEquals(0.5f, ref.get(0), EPS);

        state.onBindBuffer(GL15.GL_ARRAY_BUFFER, 7);
        state.onPopClientAttrib();
        assertEquals(7, state.getInteger(GL15.GL_ARRAY_BUFFER_BINDING),
                "下溢 client pop 为空操作，ARRAY_BUFFER 绑定不变");
        assertEquals(0, state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING),
                "ELEMENT_ARRAY_BUFFER 不受 client attrib 影响");
    }

    @Test
    void contextRecreatedResetsNewGroups() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onEnable(GL11.GL_BLEND);
        state.onEnable(GL11.GL_SCISSOR_TEST);
        state.onBlendEquation(GL14.GL_FUNC_REVERSE_SUBTRACT);
        state.onAlphaFunc(GL11.GL_GEQUAL, 0.5f);
        state.onBindBuffer(GL15.GL_ARRAY_BUFFER, 7);
        state.onBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 9);
        state.onPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);

        state.onContextRecreated();

        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_BLEND));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_SCISSOR_TEST));
        assertEquals(GL14.GL_FUNC_ADD, state.getInteger(GL14.GL_BLEND_EQUATION));
        assertEquals(GL11.GL_ALWAYS, state.getInteger(GL11.GL_ALPHA_TEST_FUNC));
        assertEquals(0, state.getInteger(GL15.GL_ARRAY_BUFFER_BINDING));
        assertEquals(0, state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING));
        // client attrib 栈一并复位：再次 pop 为下溢空操作，绑定保持有效
        state.onPopClientAttrib();
        assertEquals(0, state.getInteger(GL15.GL_ARRAY_BUFFER_BINDING));
    }

    @Test
    void adoptionResyncsAfterInvalidation() {
        final SimulatedGlState state = new SimulatedGlState();
        // viewport 在首个 glViewport 录制前无效，是天然的失效初始态
        assertNull(state.getInteger(GL11.GL_VIEWPORT));

        // 阻塞通道读回的权威值采入簿记：getter 恢复仿真命中
        state.adoptViewport(1, 2, 300, 200);
        final IntBuffer vp = IntBuffer.allocate(4);
        assertTrue(state.getInteger(GL11.GL_VIEWPORT, vp), "VIEWPORT 采入后 buffer 形式恢复命中");
        assertEquals(0, vp.position());
        assertEquals(1, vp.get(0));
        assertEquals(2, vp.get(1));
        assertEquals(300, vp.get(2));
        assertEquals(200, vp.get(3));

        // 采入后继续参与 attrib 快照恢复（簿记已重新生效）
        state.onPushAttrib(GL11.GL_VIEWPORT_BIT);
        state.onViewport(5, 6, 640, 480);
        state.onPopAttrib();
        final IntBuffer vp2 = IntBuffer.allocate(4);
        assertTrue(state.getInteger(GL11.GL_VIEWPORT, vp2), "采入后的值被 push 快照、pop 恢复");
        assertEquals(0, vp2.position());
        assertEquals(1, vp2.get(0));
        assertEquals(300, vp2.get(2));

        state.adoptBoolean(GL11.GL_BLEND, true);
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_BLEND));
        state.adoptInteger(GL14.GL_BLEND_EQUATION, GL14.GL_FUNC_REVERSE_SUBTRACT);
        assertEquals(GL14.GL_FUNC_REVERSE_SUBTRACT, state.getInteger(GL14.GL_BLEND_EQUATION));

        // 未跟踪能力的 adopt 是 no-op
        state.adoptBoolean(GL11.GL_AUTO_NORMAL, true);
        assertNull(state.getBoolean(GL11.GL_AUTO_NORMAL));
    }

    @Test
    void alphaFuncAndRefValidityAreIndependent() {
        // adopt 按 func/ref 粒度独立写入：采入 func 不触碰 ref
        final SimulatedGlState state = new SimulatedGlState();
        state.onAlphaFunc(GL11.GL_GEQUAL, 0.5f);

        state.adoptInteger(GL11.GL_ALPHA_TEST_FUNC, GL11.GL_NEVER);
        assertEquals(GL11.GL_NEVER, state.getInteger(GL11.GL_ALPHA_TEST_FUNC), "func 单独采入生效");
        final FloatBuffer ref = directFloatBuffer(16);
        assertTrue(state.getFloat(GL11.GL_ALPHA_TEST_REF, ref));
        assertEquals(0.5f, ref.get(0), EPS, "ref 不受 func 采入影响");
        state.adoptAlphaRef(0.25f);
        final FloatBuffer ref2 = directFloatBuffer(16);
        assertTrue(state.getFloat(GL11.GL_ALPHA_TEST_REF, ref2));
        assertEquals(0.25f, ref2.get(0), EPS);
    }

    @Test
    void programNameLifecycle() {
        final SimulatedGlState state = new SimulatedGlState();
        assertFalse(state.isProgram(7), "未创建的名字不是 program");

        state.onCreateProgram(7);
        assertTrue(state.isProgram(7));

        // 非当前 program 删除立即失效
        state.onDeleteProgram(7);
        assertFalse(state.isProgram(7));
    }

    @Test
    void deleteWhileInUseDefersProgramInvalidation() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onCreateProgram(7);
        state.onCreateProgram(9);
        state.onUseProgram(7);

        // 使用中删除：GL 规范延迟销毁，isProgram 仍为 true
        state.onDeleteProgram(7);
        assertTrue(state.isProgram(7), "使用中删除的 program 在解绑前仍有效");

        // 切换到其他 program 后销毁；无关 program 的切换不影响仍当前的删除标记
        state.onUseProgram(9);
        assertFalse(state.isProgram(7), "解绑后删除生效");
        assertTrue(state.isProgram(9));
    }

    @Test
    void textureNameLifecycle() {
        final SimulatedGlState state = new SimulatedGlState();
        assertFalse(state.isTexture(3));

        // gen 即入册
        state.onGenTexture(3);
        assertTrue(state.isTexture(3));
        state.onDeleteTexture(3);
        assertFalse(state.isTexture(3));

        // GL1.x bind-创建语义：bind 未 gen 的名字也入册；名字 0 不是纹理
        state.onBindTexture(GL11.GL_TEXTURE_2D, 11);
        assertTrue(state.isTexture(11));
        state.onBindTexture(GL11.GL_TEXTURE_2D, 0);
        assertFalse(state.isTexture(0), "名字 0 是无纹理占位，不入册");

        // 绑定簿记与名字簿记独立：删除后绑定槽清零
        assertEquals(0, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
    }

    @Test
    void texLevel0ParamsTrackedAtUploadAndClearedAtDelete() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onBindTexture(GL11.GL_TEXTURE_2D, 5);
        state.onTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, 64, 32);

        assertEquals(64, state.getTexLevelParam(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH));
        assertEquals(32, state.getTexLevelParam(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT));
        assertEquals(GL11.GL_RGBA, state.getTexLevelParam(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT));
        assertEquals(0, state.getTexLevelParam(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_BORDER));

        // 非零 level 与不支持的 pname 不跟踪
        assertNull(state.getTexLevelParam(GL11.GL_TEXTURE_2D, 1, GL11.GL_TEXTURE_WIDTH));
        // 未上传参数的纹理回退
        state.onBindTexture(GL11.GL_TEXTURE_2D, 6);
        assertNull(state.getTexLevelParam(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH));
        // 删除后簿记清除
        state.onBindTexture(GL11.GL_TEXTURE_2D, 5);
        state.onDeleteTexture(5);
        assertNull(state.getTexLevelParam(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH));
    }

    @Test
    void directTextureUploadRecordsLevel0WithoutChangingCurrentBinding() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onBindTexture(GL11.GL_TEXTURE_2D, 7);
        state.onDirectTextureUploaded(42, GL11.GL_RGBA, 4096, 4096);

        assertEquals(7, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        assertTrue(state.isTexture(42));

        state.onBindTexture(GL11.GL_TEXTURE_2D, 42);
        assertEquals(4096, state.getTexLevelParam(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH));
        assertEquals(4096, state.getTexLevelParam(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT));
        assertEquals(GL11.GL_RGBA, state.getTexLevelParam(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT));
    }

    @Test
    void capsCacheAdoptAndContextRecreation() {
        final SimulatedGlState state = new SimulatedGlState();
        assertTrue(SimulatedGlState.isCapConstant(GL11.GL_MAX_TEXTURE_SIZE));
        assertFalse(SimulatedGlState.isCapConstant(GL11.GL_VIEWPORT), "动态状态不是 caps 常量");

        assertNull(state.cachedCap(GL11.GL_MAX_TEXTURE_SIZE));
        state.adoptCap(GL11.GL_MAX_TEXTURE_SIZE, 16384);
        assertEquals(16384, state.cachedCap(GL11.GL_MAX_TEXTURE_SIZE));

        // 上下文重建：名字簿记/纹理参数/caps 全部归零
        state.onCreateProgram(7);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 5);
        state.onTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, 8, 8);
        state.onContextRecreated();
        assertNull(state.cachedCap(GL11.GL_MAX_TEXTURE_SIZE));
        assertFalse(state.isProgram(7));
        assertFalse(state.isTexture(5));
        assertNull(state.getTexLevelParam(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH));
    }

    @Test
    void frustumComputesPerspectiveProjectionMatrix() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onMatrixMode(GL11.GL_PROJECTION);
        state.onLoadIdentity();
        state.onFrustum(-2.0, 2.0, -1.0, 1.0, 1.0, 11.0);

        final FloatBuffer out = directFloatBuffer(16);
        assertTrue(state.getFloat(GL11.GL_PROJECTION_MATRIX, out));
        assertEquals(0.5f, out.get(0), EPS);
        assertEquals(1.0f, out.get(5), EPS);
        assertEquals(0.0f, out.get(8), EPS);
        assertEquals(0.0f, out.get(9), EPS);
        assertEquals(-1.2f, out.get(10), EPS);
        assertEquals(-1.0f, out.get(11), EPS);
        assertEquals(-2.2f, out.get(14), EPS);
        assertEquals(0.0f, out.get(15), EPS);
    }

    @Test
    void callListInvalidatesTrackedStateAndPreservesInvalidLowerMatrixSlots() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onViewport(0, 0, 1280, 720);
        state.onEnable(GL11.GL_BLEND);
        state.onActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 9);
        state.onTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, 128, 64);
        state.onMatrixMode(GL11.GL_MODELVIEW);
        state.onTranslate(10.0, 20.0, 0.0);

        state.onCallList();
        assertNull(state.getInteger(GL11.GL_MATRIX_MODE));
        assertNull(state.getInteger(org.lwjgl.opengl.GL13.GL_ACTIVE_TEXTURE));
        assertNull(state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        assertNull(state.getTexLevelParam(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH));
        assertNull(state.getBoolean(GL11.GL_BLEND));
        assertFalse(state.getFloat(GL11.GL_MODELVIEW_MATRIX, directFloatBuffer(16)));
        assertFalse(state.getInteger(GL11.GL_VIEWPORT, IntBuffer.allocate(4)));

        // push -> loadIdentity -> pop 仅使压栈顶槽恢复有效，pop 后底层失效槽位不得误返回旧矩阵
        state.onMatrixMode(GL11.GL_MODELVIEW);
        state.onPushMatrix();
        state.onLoadIdentity();
        final FloatBuffer pushedIdentity = directFloatBuffer(16);
        assertTrue(state.getFloat(GL11.GL_MODELVIEW_MATRIX, pushedIdentity));
        assertEquals(1.0f, pushedIdentity.get(0), EPS);
        assertEquals(0.0f, pushedIdentity.get(12), EPS);

        state.onPopMatrix();
        assertFalse(state.getFloat(GL11.GL_MODELVIEW_MATRIX, directFloatBuffer(16)),
                "pop 退回未重写的底层槽位时必须维持失效，防止返回 glCallList 前的陈旧矩阵");

        // 直接在底层槽位 glLoadIdentity 后恢复有效
        state.onLoadIdentity();
        final FloatBuffer baseIdentity = directFloatBuffer(16);
        assertTrue(state.getFloat(GL11.GL_MODELVIEW_MATRIX, baseIdentity));
        assertEquals(1.0f, baseIdentity.get(0), EPS);

        // 重新设定 activeTexture 与 bindTexture 后恢复纹理查询
        state.onActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0);
        assertEquals(org.lwjgl.opengl.GL13.GL_TEXTURE0, state.getInteger(org.lwjgl.opengl.GL13.GL_ACTIVE_TEXTURE));
        assertNull(state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        state.onBindTexture(GL11.GL_TEXTURE_2D, 9);
        assertEquals(9, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        assertEquals(128, state.getTexLevelParam(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH));
    }

    @Test
    void compiledDisplayListInvalidatesOnlyTouchedSideEffects() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onViewport(0, 0, 1280, 720);
        state.onActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 42);
        state.onMatrixMode(GL11.GL_MODELVIEW);
        state.onEnable(GL11.GL_BLEND);

        // 纯几何显示列表不包含状态修改，调用后所有已跟踪状态保持有效
        state.onNewList(10, GL11.GL_COMPILE);
        state.onEndList();
        state.onCallList(10);
        assertEquals(org.lwjgl.opengl.GL13.GL_TEXTURE0, state.getInteger(org.lwjgl.opengl.GL13.GL_ACTIVE_TEXTURE));
        assertEquals(42, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_BLEND));
        assertTrue(state.getFloat(GL11.GL_MODELVIEW_MATRIX, directFloatBuffer(16)));

        // 仅含矩阵修改的列表：GL_COMPILE 期间不污染当前状态，调用后仅使矩阵失效而不影响纹理绑定
        state.onNewList(11, GL11.GL_COMPILE);
        state.onTranslate(5.0, 0.0, 0.0);
        state.onEndList();
        assertTrue(state.getFloat(GL11.GL_MODELVIEW_MATRIX, directFloatBuffer(16)));
        state.onCallList(11);
        assertFalse(state.getFloat(GL11.GL_MODELVIEW_MATRIX, directFloatBuffer(16)));
        assertEquals(org.lwjgl.opengl.GL13.GL_TEXTURE0, state.getInteger(org.lwjgl.opengl.GL13.GL_ACTIVE_TEXTURE));
        assertEquals(42, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));

        // 列表内用配对 pushAttrib(GL_TEXTURE_BIT)/popAttrib 保护纹理绑定时，调用不污染外部纹理状态
        state.onNewList(12, GL11.GL_COMPILE);
        state.onPushAttrib(GL11.GL_TEXTURE_BIT);
        state.onActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE1);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 99);
        state.onPopAttrib();
        state.onEndList();
        state.onCallList(12);
        assertEquals(org.lwjgl.opengl.GL13.GL_TEXTURE0, state.getInteger(org.lwjgl.opengl.GL13.GL_ACTIVE_TEXTURE));
        assertEquals(42, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));

        // 删除或未记录的列表保守执行全失效
        state.onDeleteLists(10, 1);
        state.onCallList(10);
        assertNull(state.getInteger(org.lwjgl.opengl.GL13.GL_ACTIVE_TEXTURE));
        assertNull(state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
    }

    @Test
    void textureMatrixStacksAreIsolatedPerTextureUnit() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onMatrixMode(GL11.GL_TEXTURE);

        // 单元 0 平移并压栈，不应影响单元 1。
        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onTranslate(3.0, 4.0, 0.0);
        state.onPushMatrix();
        state.onScale(2.0, 2.0, 1.0);
        assertFalse(state.isTextureMatrixIdentity());
        assertEquals(2, state.getInteger(GL11.GL_TEXTURE_STACK_DEPTH));

        // 切至单元 1：仍为单位矩阵且栈深为 1。
        state.onActiveTexture(GL13.GL_TEXTURE1);
        assertTrue(state.isTextureMatrixIdentity());
        assertEquals(1, state.getInteger(GL11.GL_TEXTURE_STACK_DEPTH));
        assertIdentity(matrixOf(state, GL11.GL_TEXTURE_MATRIX));

        // 单元 1 独立修改后，切回单元 0 保持原值且弹栈仅恢复单元 0。
        state.onTranslate(10.0, 20.0, 0.0);
        assertFalse(state.isTextureMatrixIdentity());
        state.onActiveTexture(GL13.GL_TEXTURE0);
        final float[] unit0Top = matrixOf(state, GL11.GL_TEXTURE_MATRIX);
        assertEquals(2.0f, unit0Top[0], EPS);
        assertEquals(3.0f, unit0Top[12], EPS);
        state.onPopMatrix();
        assertEquals(1, state.getInteger(GL11.GL_TEXTURE_STACK_DEPTH));
        final float[] unit0Popped = matrixOf(state, GL11.GL_TEXTURE_MATRIX);
        assertEquals(1.0f, unit0Popped[0], EPS);
        assertEquals(3.0f, unit0Popped[12], EPS);

        // 单元 1 不受单元 0 弹栈或 glPushAttrib(GL_TRANSFORM_BIT) 影响。
        state.onPushAttrib(GL11.GL_TRANSFORM_BIT);
        state.onActiveTexture(GL13.GL_TEXTURE1);
        final float[] unit1 = matrixOf(state, GL11.GL_TEXTURE_MATRIX);
        assertEquals(10.0f, unit1[12], EPS);
        state.onPopAttrib();
        assertEquals(GL11.GL_TEXTURE, state.getInteger(GL11.GL_MATRIX_MODE));
        assertEquals(10.0f, matrixOf(state, GL11.GL_TEXTURE_MATRIX)[12], EPS);

        // 越界纹理单元不得覆写单元 0/1，且越界时查询返回未知。
        state.onActiveTexture(GL13.GL_TEXTURE0 + SimulatedGlState.MAX_TEXTURE_UNITS);
        state.onTranslate(99.0, 99.0, 0.0);
        assertFalse(state.isTextureMatrixIdentity());
        assertNull(state.getInteger(GL11.GL_TEXTURE_STACK_DEPTH));
        state.onActiveTexture(GL13.GL_TEXTURE1);
        assertEquals(10.0f, matrixOf(state, GL11.GL_TEXTURE_MATRIX)[12], EPS);
    }

    @Test
    void tracksPerUnitTexGenTexEnvClipPlanesPolygonModeAndNonDefaultFboAlphaMask() {
        final SimulatedGlState state = new SimulatedGlState();
        assertTrue(state.areClipPlanesDisabledFast());
        assertTrue(state.areTexGenDisabledFast());
        assertTrue(state.areNonZeroTexture2dDisabledFast());
        assertTrue(state.isTexEnvDefaultFast());
        assertTrue(state.isPolygonModeFillFast());
        assertFalse(state.isNonDefaultFramebufferWithAlphaMaskDisabledFast());

        // GL_CLIP_PLANE0..5 与 GL_TRANSFORM_BIT / GL_ENABLE_BIT 栈保护。
        state.onPushAttrib(GL11.GL_TRANSFORM_BIT);
        state.onEnable(GL11.GL_CLIP_PLANE2);
        assertFalse(state.areClipPlanesDisabledFast());
        state.onPopAttrib();
        assertTrue(state.areClipPlanesDisabledFast());

        // GL_TEXTURE_GEN_S/T/R/Q 按纹理单元独立追踪，并受 GL_TEXTURE_BIT / GL_ENABLE_BIT 保护。
        state.onActiveTexture(GL13.GL_TEXTURE2);
        state.onEnable(GL11.GL_TEXTURE_GEN_S);
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_TEXTURE_GEN_S));
        assertFalse(state.areTexGenDisabledFast());
        state.onActiveTexture(GL13.GL_TEXTURE0);
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_TEXTURE_GEN_S));
        assertFalse(state.areTexGenDisabledFast());

        state.onPushAttrib(GL11.GL_TEXTURE_BIT);
        state.onActiveTexture(GL13.GL_TEXTURE2);
        state.onDisable(GL11.GL_TEXTURE_GEN_S);
        assertTrue(state.areTexGenDisabledFast());
        state.onPopAttrib();
        assertFalse(state.areTexGenDisabledFast());

        state.onActiveTexture(GL13.GL_TEXTURE2);
        state.onDisable(GL11.GL_TEXTURE_GEN_S);
        assertTrue(state.areTexGenDisabledFast());

        // 非零单元 GL_TEXTURE_2D 启用阻断快速门禁，单元 0 启用不阻断非零检查。
        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onEnable(GL11.GL_TEXTURE_2D);
        assertTrue(state.areNonZeroTexture2dDisabledFast());
        state.onActiveTexture(GL13.GL_TEXTURE1);
        state.onEnable(GL11.GL_TEXTURE_2D);
        assertFalse(state.areNonZeroTexture2dDisabledFast());
        state.onDisable(GL11.GL_TEXTURE_2D);
        assertTrue(state.areNonZeroTexture2dDisabledFast());

        // GL_TEXTURE_ENV 按单元隔离，且受 GL_TEXTURE_BIT 保护。
        state.onPushAttrib(GL11.GL_TEXTURE_BIT);
        state.onActiveTexture(GL13.GL_TEXTURE1);
        state.onTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_REPLACE);
        assertFalse(state.isTexEnvDefaultFast());
        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
        assertFalse(state.isTexEnvDefaultFast());
        state.onPopAttrib();
        assertTrue(state.isTexEnvDefaultFast());

        // GL_POLYGON_MODE 检查前后两面均为 GL_FILL。
        state.onPolygonMode(GL11.GL_FRONT, GL11.GL_LINE);
        assertFalse(state.isPolygonModeFillFast());
        state.onPolygonMode(GL11.GL_FRONT_AND_BACK, GL11.GL_FILL);
        assertTrue(state.isPolygonModeFillFast());

        // 离屏 Draw Framebuffer 关闭或未知 Alpha 掩码判定。
        state.onColorMask(true, true, true, false);
        assertFalse(state.isNonDefaultFramebufferWithAlphaMaskDisabledFast());
        state.onBindFramebuffer(org.lwjgl.opengl.GL30.GL_DRAW_FRAMEBUFFER, 5);
        assertTrue(state.isNonDefaultFramebufferWithAlphaMaskDisabledFast());
        state.onColorMask(true, true, true, true);
        assertFalse(state.isNonDefaultFramebufferWithAlphaMaskDisabledFast());
        state.invalidateColorMask();
        assertTrue(state.isNonDefaultFramebufferWithAlphaMaskDisabledFast());
        state.onBindFramebuffer(org.lwjgl.opengl.GL30.GL_DRAW_FRAMEBUFFER, 0);
        assertFalse(state.isNonDefaultFramebufferWithAlphaMaskDisabledFast());
    }

    @Test
    void detectsPure2dModelViewTranslationAndStandardUiOrthoProjection() {
        final SimulatedGlState state = new SimulatedGlState();
        final float[] txTy = new float[2];

        assertTrue(state.readModelViewPureTranslation2d(txTy));
        assertEquals(0.0f, txTy[0], EPS);
        assertEquals(0.0f, txTy[1], EPS);

        state.onMatrixMode(GL11.GL_MODELVIEW);
        state.onTranslate(0.01, -42.5, 0.0);
        assertTrue(state.readModelViewPureTranslation2d(txTy));
        assertEquals(0.01f, txTy[0], EPS);
        assertEquals(-42.5f, txTy[1], EPS);

        state.onPushMatrix();
        state.onScale(1.5, 1.5, 1.0);
        assertFalse(state.readModelViewPureTranslation2d(txTy));
        state.onPopMatrix();
        assertTrue(state.readModelViewPureTranslation2d(txTy));

        state.onPushMatrix();
        state.onRotate(15.0, 0.0, 0.0, 1.0);
        assertFalse(state.readModelViewPureTranslation2d(txTy));
        state.onPopMatrix();

        state.onMatrixMode(GL11.GL_PROJECTION);
        state.onLoadIdentity();
        assertFalse(state.isStandardUiOrthoProjection(2560.0f, 1440.0f));
        state.onOrtho(0.0, 2560.0, 0.0, 1440.0, -4000.0, 4000.0);
        assertTrue(state.isStandardUiOrthoProjection(2560.0f, 1440.0f));
        assertFalse(state.isStandardUiOrthoProjection(1280.0f, 720.0f));

        state.onLoadIdentity();
        state.onOrtho(100.0, 2660.0, 0.0, 1440.0, -4000.0, 4000.0);
        assertFalse(state.isStandardUiOrthoProjection(2560.0f, 1440.0f));

        state.onCallList();
        assertFalse(state.readModelViewPureTranslation2d(txTy));
        assertFalse(state.isStandardUiOrthoProjection(2560.0f, 1440.0f));

        state.onMatrixMode(GL11.GL_PROJECTION);
        state.onPushMatrix();
        state.onLoadIdentity();
        state.onOrtho(0.0, 2560.0, 0.0, 1440.0, -1000.0, 1000.0);
        state.onMatrixMode(GL11.GL_MODELVIEW);
        state.onPushMatrix();
        state.onLoadIdentity();
        state.onTranslate(0.01, 0.01, 0.0);
        assertTrue(state.isStandardUiOrthoProjection(2560.0f, 1440.0f));
        assertTrue(state.readModelViewPureTranslation2d(txTy));
        assertEquals(0.01f, txTy[0], EPS);
        assertEquals(0.01f, txTy[1], EPS);

        state.onPopMatrix();
        assertFalse(state.readModelViewPureTranslation2d(txTy));
    }

}
