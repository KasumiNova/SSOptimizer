package github.kasuminova.flare2d.bridge.opengl.state;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL40;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL44;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class SimulatedGlStateBufferTest {

    @Test
    void getIntegerViewportPreservesPositionAndSentinels() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onViewport(10, 20, 1280, 720);

        final IntBuffer directZero = ByteBuffer.allocateDirect(6 * Integer.BYTES)
                .order(ByteOrder.nativeOrder()).asIntBuffer();
        fillIntSentinel(directZero, -999);
        directZero.position(0).limit(4);
        assertTrue(state.getInteger(GL11.GL_VIEWPORT, directZero));
        assertEquals(0, directZero.position());
        assertEquals(4, directZero.limit());
        directZero.limit(directZero.capacity());
        assertEquals(10, directZero.get(0));
        assertEquals(20, directZero.get(1));
        assertEquals(1280, directZero.get(2));
        assertEquals(720, directZero.get(3));
        assertEquals(-999, directZero.get(4));
        assertEquals(-999, directZero.get(5));

        final IntBuffer heapOffset = IntBuffer.allocate(8);
        fillIntSentinel(heapOffset, -777);
        heapOffset.position(2).limit(6);
        assertTrue(state.getInteger(GL11.GL_VIEWPORT, heapOffset));
        assertEquals(2, heapOffset.position());
        assertEquals(6, heapOffset.limit());
        heapOffset.limit(heapOffset.capacity());
        assertEquals(-777, heapOffset.get(0));
        assertEquals(-777, heapOffset.get(1));
        assertEquals(10, heapOffset.get(2));
        assertEquals(20, heapOffset.get(3));
        assertEquals(1280, heapOffset.get(4));
        assertEquals(720, heapOffset.get(5));
        assertEquals(-777, heapOffset.get(6));
        assertEquals(-777, heapOffset.get(7));

        heapOffset.position(5).limit(8);
        assertFalse(state.getInteger(GL11.GL_VIEWPORT, heapOffset));
        assertEquals(5, heapOffset.position());
        assertEquals(8, heapOffset.limit());
        assertEquals(-777, heapOffset.get(6));
    }

    @Test
    void getFloatAlphaRefPreservesPositionAndSentinels() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onAlphaFunc(GL11.GL_GREATER, 0.375f);

        final FloatBuffer zeroPos = FloatBuffer.allocate(3);
        fillFloatSentinel(zeroPos, -12.5f);
        zeroPos.position(0).limit(1);
        assertTrue(state.getFloat(GL11.GL_ALPHA_TEST_REF, zeroPos));
        assertEquals(0, zeroPos.position());
        assertEquals(1, zeroPos.limit());
        zeroPos.limit(zeroPos.capacity());
        assertEquals(0.375f, zeroPos.get(0));
        assertEquals(-12.5f, zeroPos.get(1));

        final FloatBuffer directOffset = ByteBuffer.allocateDirect(5 * Float.BYTES)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        fillFloatSentinel(directOffset, -33.25f);
        directOffset.position(2).limit(3);
        assertTrue(state.getFloat(GL11.GL_ALPHA_TEST_REF, directOffset));
        assertEquals(2, directOffset.position());
        assertEquals(3, directOffset.limit());
        directOffset.limit(directOffset.capacity());
        assertEquals(-33.25f, directOffset.get(0));
        assertEquals(-33.25f, directOffset.get(1));
        assertEquals(0.375f, directOffset.get(2));
        assertEquals(-33.25f, directOffset.get(3));
        assertEquals(-33.25f, directOffset.get(4));

        directOffset.position(3).limit(3);
        assertFalse(state.getFloat(GL11.GL_ALPHA_TEST_REF, directOffset));
        assertEquals(3, directOffset.position());
        assertEquals(3, directOffset.limit());
    }

    @Test
    void getFloatMatricesPreservePositionAndSentinels() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onMatrixMode(GL11.GL_MODELVIEW);
        state.onTranslate(3.0, 4.0, 5.0);
        state.onMatrixMode(GL11.GL_PROJECTION);
        state.onScale(2.0, 3.0, 4.0);
        state.onMatrixMode(GL11.GL_TEXTURE);
        state.onTranslate(0.5, 0.25, 0.0);

        final float[] expectedModelview = {
                1f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f,
                0f, 0f, 1f, 0f,
                3f, 4f, 5f, 1f
        };
        final float[] expectedProjection = {
                2f, 0f, 0f, 0f,
                0f, 3f, 0f, 0f,
                0f, 0f, 4f, 0f,
                0f, 0f, 0f, 1f
        };
        final float[] expectedTexture = {
                1f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f,
                0f, 0f, 1f, 0f,
                0.5f, 0.25f, 0f, 1f
        };

        assertMatrixRead(state, GL11.GL_MODELVIEW_MATRIX, expectedModelview, true, 0);
        assertMatrixRead(state, GL11.GL_MODELVIEW_MATRIX, expectedModelview, true, 3);
        assertMatrixRead(state, GL11.GL_PROJECTION_MATRIX, expectedProjection, false, 2);
        assertMatrixRead(state, GL11.GL_TEXTURE_MATRIX, expectedTexture, true, 4);

        final FloatBuffer tooSmall = FloatBuffer.allocate(18);
        fillFloatSentinel(tooSmall, -55.0f);
        tooSmall.position(3).limit(18);
        assertFalse(state.getFloat(GL11.GL_MODELVIEW_MATRIX, tooSmall));
        assertEquals(3, tooSmall.position());
        assertEquals(18, tooSmall.limit());
        for (int i = 0; i < tooSmall.capacity(); i++) {
            assertEquals(-55.0f, tooSmall.get(i));
        }
    }

    @Test
    void capabilityTrackingAndInvalidationMatchStateTransitions() {
        final SimulatedGlState state = new SimulatedGlState();
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_TEXTURE_2D));
        for (final GlCapRegistry.Entry entry : GlCapRegistry.ENTRIES) {
            assertEquals(entry.defaultEnabled, state.getBoolean(entry.glEnum));
        }
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_TEXTURE_GEN_S));
        assertNull(state.getBoolean(GL11.GL_AUTO_NORMAL));

        state.onEnable(GL11.GL_BLEND);
        state.onEnable(GL11.GL_SCISSOR_TEST);
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_BLEND));
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_SCISSOR_TEST));

        state.onPushAttrib(GL11.GL_COLOR_BUFFER_BIT);
        state.onDisable(GL11.GL_BLEND);
        state.onDisable(GL11.GL_SCISSOR_TEST);
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_BLEND));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_SCISSOR_TEST));

        state.onPopAttrib();
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_BLEND));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_SCISSOR_TEST));

        state.onCallList(999);
        assertNull(state.getBoolean(GL11.GL_BLEND));
        assertNull(state.getBoolean(GL11.GL_SCISSOR_TEST));

        state.adoptBoolean(GL11.GL_BLEND, true);
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_BLEND));
        assertNull(state.getBoolean(GL11.GL_SCISSOR_TEST));
    }

    @Test
    void pushPopAttribRestoresTextureUnitAndDrawBufferState() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 101);
        state.onEnable(GL11.GL_TEXTURE_2D);
        state.onActiveTexture(GL13.GL_TEXTURE1);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 202);
        state.onDisable(GL11.GL_TEXTURE_2D);
        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onDrawBuffer(GL11.GL_BACK);

        state.onPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        state.onActiveTexture(GL13.GL_TEXTURE1);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 303);
        state.onEnable(GL11.GL_TEXTURE_2D);
        state.onDrawBuffer(GL11.GL_FRONT);
        state.onPopAttrib();

        assertEquals(GL13.GL_TEXTURE0, state.getInteger(GL13.GL_ACTIVE_TEXTURE));
        assertEquals(101, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_TEXTURE_2D));
        assertEquals(GL11.GL_BACK, state.getInteger(GL11.GL_DRAW_BUFFER));

        state.onActiveTexture(GL13.GL_TEXTURE1);
        assertEquals(202, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_TEXTURE_2D));

        // glDeleteTextures(0) 按 GL 规范为空操作，不得破坏压栈快照中的未绑定单元
        state.onActiveTexture(GL13.GL_TEXTURE2);
        state.onPushAttrib(GL11.GL_TEXTURE_BIT);
        state.onDeleteTexture(0);
        state.onPopAttrib();
        assertEquals(0, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));

        // 栈中快照持有的纹理被删除后，pop 必须令该槽位失效而非返回已删除句柄
        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onPushAttrib(GL11.GL_TEXTURE_BIT);
        state.onDeleteTexture(101);
        state.onPopAttrib();
        assertNull(state.getInteger(GL11.GL_TEXTURE_BINDING_2D));

        state.onCallList();
        assertNull(state.getInteger(GL11.GL_DRAW_BUFFER));
        state.adoptInteger(GL11.GL_DRAW_BUFFER, GL11.GL_FRONT_LEFT);
        assertEquals(GL11.GL_FRONT_LEFT, state.getInteger(GL11.GL_DRAW_BUFFER));
    }

    @Test
    void texture2dEnableIsTrackedIndependentlyPerTextureUnit() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onEnable(GL11.GL_TEXTURE_2D);
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_TEXTURE_2D));

        state.onActiveTexture(GL13.GL_TEXTURE1);
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_TEXTURE_2D));
        state.onEnable(GL11.GL_TEXTURE_2D);
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_TEXTURE_2D));

        state.onPushAttrib(GL11.GL_ENABLE_BIT);
        state.onDisable(GL11.GL_TEXTURE_2D);
        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onDisable(GL11.GL_TEXTURE_2D);
        state.onPopAttrib();

        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_TEXTURE_2D));
        state.onActiveTexture(GL13.GL_TEXTURE1);
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_TEXTURE_2D));
    }

    @Test
    void textureNameBitArrayTracksAddRemoveClearAndOverflow() {
        final SimulatedGlState state = new SimulatedGlState();
        final int[] ids = {1, 63, 64, 1025, 65535, 65536, 131072};
        for (final int id : ids) {
            assertFalse(state.isTexture(id));
            state.onBindTexture(GL11.GL_TEXTURE_2D, id);
            assertTrue(state.isTexture(id));
        }
        assertFalse(state.isTexture(0));
        assertFalse(state.isTexture(-1));

        state.onDeleteTexture(64);
        state.onDeleteTexture(65535);
        state.onDeleteTexture(65536);
        assertFalse(state.isTexture(64));
        assertFalse(state.isTexture(65535));
        assertFalse(state.isTexture(65536));
        assertTrue(state.isTexture(63));
        assertTrue(state.isTexture(131072));

        state.onContextRecreated();
        for (final int id : ids) {
            assertFalse(state.isTexture(id));
        }
    }

    @Test
    void blendColorMaskScissorDepthStencilAndPolygonStateMachine() {
        final SimulatedGlState state = new SimulatedGlState();

        // 混合因子与混合方程（含独立有效位采入与 push/pop 恢复）
        assertEquals(GL11.GL_ONE, state.getInteger(GL11.GL_BLEND_SRC));
        assertEquals(GL11.GL_ZERO, state.getInteger(GL11.GL_BLEND_DST));
        assertEquals(GL14.GL_FUNC_ADD, state.getInteger(GL14.GL_BLEND_EQUATION));
        assertEquals(GL14.GL_FUNC_ADD, state.getInteger(GL20.GL_BLEND_EQUATION_ALPHA));

        state.onBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
        state.onBlendEquationSeparate(GL14.GL_FUNC_SUBTRACT, GL14.GL_MAX);
        state.onColorMask(true, false, true, false);
        state.onScissor(12, 34, 560, 780);
        state.onDepthMask(false);
        state.onDepthFunc(GL11.GL_LEQUAL);
        state.onStencilFunc(GL11.GL_EQUAL, 7, 0xFF);
        state.onStencilMask(0x0F);
        state.onStencilOp(GL11.GL_KEEP, GL11.GL_DECR, GL11.GL_INCR);
        state.onCullFace(GL11.GL_FRONT);
        state.onFrontFace(GL11.GL_CW);

        state.onPushAttrib(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_SCISSOR_BIT
                | GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_STENCIL_BUFFER_BIT | GL11.GL_POLYGON_BIT);
        state.onBlendFunc(GL11.GL_ONE, GL11.GL_ONE);
        state.onBlendEquation(GL14.GL_MIN);
        state.onColorMask(false, false, false, false);
        state.onScissor(0, 0, 10, 10);
        state.onDepthMask(true);
        state.onDepthFunc(GL11.GL_ALWAYS);
        state.onStencilFunc(GL11.GL_NEVER, 0, 0);
        state.onStencilMask(0);
        state.onStencilOp(GL11.GL_ZERO, GL11.GL_ZERO, GL11.GL_ZERO);
        state.onCullFace(GL11.GL_BACK);
        state.onFrontFace(GL11.GL_CCW);
        state.onPopAttrib();

        assertEquals(GL11.GL_SRC_ALPHA, state.getInteger(GL11.GL_BLEND_SRC));
        assertEquals(GL11.GL_ONE_MINUS_SRC_ALPHA, state.getInteger(GL14.GL_BLEND_DST_RGB));
        assertEquals(GL11.GL_ONE, state.getInteger(GL14.GL_BLEND_SRC_ALPHA));
        assertEquals(GL11.GL_ZERO, state.getInteger(GL14.GL_BLEND_DST_ALPHA));
        assertEquals(GL14.GL_FUNC_SUBTRACT, state.getInteger(GL20.GL_BLEND_EQUATION_RGB));
        assertEquals(GL14.GL_MAX, state.getInteger(GL20.GL_BLEND_EQUATION_ALPHA));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_DEPTH_WRITEMASK));
        assertEquals(0, state.getInteger(GL11.GL_DEPTH_WRITEMASK));
        assertEquals(GL11.GL_LEQUAL, state.getInteger(GL11.GL_DEPTH_FUNC));
        assertEquals(GL11.GL_EQUAL, state.getInteger(GL11.GL_STENCIL_FUNC));
        assertEquals(7, state.getInteger(GL11.GL_STENCIL_REF));
        assertEquals(0xFF, state.getInteger(GL11.GL_STENCIL_VALUE_MASK));
        assertEquals(0x0F, state.getInteger(GL11.GL_STENCIL_WRITEMASK));
        assertEquals(GL11.GL_KEEP, state.getInteger(GL11.GL_STENCIL_FAIL));
        assertEquals(GL11.GL_DECR, state.getInteger(GL11.GL_STENCIL_PASS_DEPTH_FAIL));
        assertEquals(GL11.GL_INCR, state.getInteger(GL11.GL_STENCIL_PASS_DEPTH_PASS));
        assertEquals(GL11.GL_FRONT, state.getInteger(GL11.GL_CULL_FACE_MODE));
        assertEquals(GL11.GL_CW, state.getInteger(GL11.GL_FRONT_FACE));

        // IntBuffer / ByteBuffer 重载：裁剪盒、颜色写掩码与单值查询均不得推进 position
        final IntBuffer intBuf = IntBuffer.allocate(8);
        fillIntSentinel(intBuf, -555);
        intBuf.position(2).limit(6);
        assertTrue(state.getInteger(GL11.GL_SCISSOR_BOX, intBuf));
        assertEquals(2, intBuf.position());
        assertEquals(6, intBuf.limit());
        intBuf.limit(intBuf.capacity());
        assertEquals(12, intBuf.get(2));
        assertEquals(34, intBuf.get(3));
        assertEquals(560, intBuf.get(4));
        assertEquals(780, intBuf.get(5));
        assertEquals(-555, intBuf.get(6));

        intBuf.position(2).limit(6);
        assertTrue(state.getInteger(GL14.GL_BLEND_SRC_RGB, intBuf));
        assertEquals(2, intBuf.position());
        assertEquals(GL11.GL_SRC_ALPHA, intBuf.get(2));

        final ByteBuffer byteBuf = ByteBuffer.allocate(6);
        byteBuf.position(1).limit(5);
        assertTrue(state.getBoolean(GL11.GL_COLOR_WRITEMASK, byteBuf));
        assertEquals(1, byteBuf.position());
        assertEquals(1, byteBuf.get(1));
        assertEquals(0, byteBuf.get(2));
        assertEquals(1, byteBuf.get(3));
        assertEquals(0, byteBuf.get(4));

        // 失效后单独采入 GL_BLEND_SRC_RGB 不得误标其余混合因子有效
        state.invalidateBlendFunc();
        assertNull(state.getInteger(GL11.GL_BLEND_SRC));
        state.adoptInteger(GL11.GL_BLEND_SRC, GL11.GL_DST_COLOR);
        assertEquals(GL11.GL_DST_COLOR, state.getInteger(GL14.GL_BLEND_SRC_RGB));
        assertNull(state.getInteger(GL14.GL_BLEND_DST_RGB));
        assertNull(state.getInteger(GL14.GL_BLEND_SRC_ALPHA));
    }

    @Test
    void vaoAndReadDrawFramebufferBindingsTrackDeleteAndReset() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onBindVertexArray(17);
        assertEquals(17, state.getInteger(GL30.GL_VERTEX_ARRAY_BINDING));
        assertNull(state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING));
        state.onBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 29);
        state.onBindBuffer(GL15.GL_ARRAY_BUFFER, 31);
        assertEquals(29, state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING));
        assertEquals(31, state.getInteger(GL15.GL_ARRAY_BUFFER_BINDING));
        state.onDeleteBuffer(29);
        state.onDeleteBuffer(31);
        assertEquals(0, state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING));
        assertEquals(0, state.getInteger(GL15.GL_ARRAY_BUFFER_BINDING));

        state.onBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 33);
        state.onDeleteVertexArray(17);
        assertEquals(0, state.getInteger(GL30.GL_VERTEX_ARRAY_BINDING));
        assertEquals(0, state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING));

        state.onDrawBuffer(GL11.GL_BACK);
        state.onBindFramebuffer(GL30.GL_FRAMEBUFFER, 5);
        assertEquals(5, state.getInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING));
        assertEquals(5, state.getInteger(GL30.GL_READ_FRAMEBUFFER_BINDING));
        assertNull(state.getInteger(GL11.GL_DRAW_BUFFER));

        state.onDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
        state.onBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 9);
        assertEquals(5, state.getInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING));
        assertEquals(9, state.getInteger(GL30.GL_READ_FRAMEBUFFER_BINDING));
        assertEquals(GL30.GL_COLOR_ATTACHMENT0, state.getInteger(GL11.GL_DRAW_BUFFER));

        state.onBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 11);
        assertEquals(11, state.getInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING));
        assertEquals(9, state.getInteger(GL30.GL_READ_FRAMEBUFFER_BINDING));
        assertNull(state.getInteger(GL11.GL_DRAW_BUFFER));

        state.onDrawBuffer(GL30.GL_COLOR_ATTACHMENT1);
        state.onDeleteFramebuffer(11);
        assertEquals(0, state.getInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING));
        assertEquals(9, state.getInteger(GL30.GL_READ_FRAMEBUFFER_BINDING));
        assertNull(state.getInteger(GL11.GL_DRAW_BUFFER));
    }

    @Test
    void separateStencilPixelStoreStackDepthsAndCrossTypeQueriesWork() {
        final SimulatedGlState state = new SimulatedGlState();

        // 正背面模板独立设置与 GL_STENCIL_BUFFER_BIT push/pop 恢复
        state.onStencilFuncSeparate(GL11.GL_FRONT, GL11.GL_EQUAL, 2, 0x0F);
        state.onStencilFuncSeparate(GL11.GL_BACK, GL11.GL_NOTEQUAL, 5, 0xF0);
        state.onStencilOpSeparate(GL11.GL_BACK, GL11.GL_ZERO, GL11.GL_INVERT, GL11.GL_REPLACE);
        state.onStencilMaskSeparate(GL11.GL_BACK, 0x33);

        state.onPushAttrib(GL11.GL_STENCIL_BUFFER_BIT);
        state.onStencilFunc(GL11.GL_NEVER, 0, 0);
        state.onStencilOp(GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_KEEP);
        state.onStencilMask(0);
        state.onPopAttrib();

        assertEquals(GL11.GL_EQUAL, state.getInteger(GL11.GL_STENCIL_FUNC));
        assertEquals(2, state.getInteger(GL11.GL_STENCIL_REF));
        assertEquals(GL11.GL_NOTEQUAL, state.getInteger(GL20.GL_STENCIL_BACK_FUNC));
        assertEquals(5, state.getInteger(GL20.GL_STENCIL_BACK_REF));
        assertEquals(0xF0, state.getInteger(GL20.GL_STENCIL_BACK_VALUE_MASK));
        assertEquals(0x33, state.getInteger(GL20.GL_STENCIL_BACK_WRITEMASK));
        assertEquals(GL11.GL_ZERO, state.getInteger(GL20.GL_STENCIL_BACK_FAIL));
        assertEquals(GL11.GL_INVERT, state.getInteger(GL20.GL_STENCIL_BACK_PASS_DEPTH_FAIL));
        assertEquals(GL11.GL_REPLACE, state.getInteger(GL20.GL_STENCIL_BACK_PASS_DEPTH_PASS));

        // 客户端像素存储状态与 glPushClientAttrib(GL_CLIENT_PIXEL_STORE_BIT)
        assertEquals(4, state.getInteger(GL11.GL_UNPACK_ALIGNMENT));
        state.onPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT);
        state.onPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
        assertEquals(1, state.getInteger(GL11.GL_UNPACK_ALIGNMENT));
        assertEquals(1, state.getInteger(GL11.GL_CLIENT_ATTRIB_STACK_DEPTH));
        state.onPopClientAttrib();
        assertEquals(4, state.getInteger(GL11.GL_UNPACK_ALIGNMENT));
        assertEquals(0, state.getInteger(GL11.GL_CLIENT_ATTRIB_STACK_DEPTH));

        // 浮点/双精度/向量状态与跨类型查询
        state.onLineWidth(2.5f);
        state.onDepthRange(0.25, 0.75);
        state.onBlendColor(0.1f, 0.2f, 0.3f, 0.4f);
        state.onPolygonMode(GL11.GL_FRONT_AND_BACK, GL11.GL_LINE);
        final Float lineWidthF = state.getFloat(GL11.GL_LINE_WIDTH);
        final Double lineWidthD = state.getDouble(GL11.GL_LINE_WIDTH);
        assertNotNull(lineWidthF);
        assertNotNull(lineWidthD);
        assertEquals(2.5f, lineWidthF, 1e-6f);
        assertEquals(2.5, lineWidthD, 1e-6);
        assertEquals(Boolean.TRUE, state.getBooleanConverted(GL11.GL_DITHER));
        assertEquals(1, state.getInteger(GL11.GL_DITHER));

        final DoubleBuffer depthBuf = DoubleBuffer.allocate(4);
        depthBuf.position(1).limit(3);
        assertTrue(state.getDouble(GL11.GL_DEPTH_RANGE, depthBuf));
        assertEquals(1, depthBuf.position());
        assertEquals(0.25, depthBuf.get(1), 1e-9);
        assertEquals(0.75, depthBuf.get(2), 1e-9);

        final IntBuffer polyBuf = IntBuffer.allocate(4);
        assertTrue(state.getInteger(GL11.GL_POLYGON_MODE, polyBuf));
        assertEquals(GL11.GL_LINE, polyBuf.get(0));
        assertEquals(GL11.GL_LINE, polyBuf.get(1));

        // 按 FBO 区分的帧缓冲位深常量缓存与删除/附件变更失效
        state.onBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        state.adoptInteger(GL11.GL_STENCIL_BITS, 8);
        assertEquals(8, state.getInteger(GL11.GL_STENCIL_BITS));
        state.onBindFramebuffer(GL30.GL_FRAMEBUFFER, 42);
        assertNull(state.getInteger(GL11.GL_STENCIL_BITS));
        state.adoptInteger(GL11.GL_STENCIL_BITS, 0);
        assertEquals(0, state.getInteger(GL11.GL_STENCIL_BITS));
        state.onFramebufferAttachmentChanged(GL30.GL_FRAMEBUFFER);
        assertNull(state.getInteger(GL11.GL_STENCIL_BITS));
        state.onBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        assertEquals(8, state.getInteger(GL11.GL_STENCIL_BITS));

        // 矩阵栈深度直接查询
        state.onMatrixMode(GL11.GL_MODELVIEW);
        state.onPushMatrix();
        state.onPushMatrix();
        assertEquals(3, state.getInteger(GL11.GL_MODELVIEW_STACK_DEPTH));

        // 归一化浮点状态不可由 getInteger 直接四舍五入，必须返回 null 走权威查询
        state.onAlphaFunc(GL11.GL_GREATER, 0.5f);
        state.onClearDepth(0.5);
        assertNull(state.getInteger(GL11.GL_ALPHA_TEST_REF));
        assertNull(state.getInteger(GL11.GL_DEPTH_CLEAR_VALUE));
        assertNull(state.getInteger(GL11.GL_DEPTH_RANGE));
    }

    @Test
    void retainedListReplayWithoutTexturesPreservesTextureBindingsAndGl42ConstantsCache() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 33);
        state.onEnable(GL11.GL_BLEND);

        state.invalidateAfterRetainedListReplay(true, false, false);
        assertEquals(GL13.GL_TEXTURE0, state.getInteger(GL13.GL_ACTIVE_TEXTURE));
        assertEquals(33, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        assertNull(state.getBoolean(GL11.GL_BLEND));

        state.invalidateAfterRetainedListReplay(true, false, true);
        assertNull(state.getInteger(GL13.GL_ACTIVE_TEXTURE));
        assertNull(state.getInteger(GL11.GL_TEXTURE_BINDING_2D));

        assertNull(state.getInteger(GL42.GL_MAX_IMAGE_UNITS));
        assertNull(state.getInteger(GL43.GL_MAX_VERTEX_SHADER_STORAGE_BLOCKS));
        state.adoptInteger(GL42.GL_MAX_IMAGE_UNITS, 8);
        state.adoptInteger(GL43.GL_MAX_VERTEX_SHADER_STORAGE_BLOCKS, 16);
        assertEquals(8, state.getInteger(GL42.GL_MAX_IMAGE_UNITS));
        assertEquals(16, state.getInteger(GL43.GL_MAX_VERTEX_SHADER_STORAGE_BLOCKS));
    }

    @Test
    void retainedSideEffectsInvalidateOnlyActiveTextureUnitWhenKnown() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 42);
        state.onEnable(GL11.GL_TEXTURE_2D);

        final github.kasuminova.flare2d.bridge.opengl.batch.VertexStream.RetainedSideEffects fx = new github.kasuminova.flare2d.bridge.opengl.batch.VertexStream.RetainedSideEffects();
        fx.mutatesTex2dBinding = true;
        fx.mutatesTex2dEnable = true;

        state.invalidateAfterRetainedListReplay(fx);
        assertNull(state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        assertNull(state.getBoolean(GL11.GL_TEXTURE_2D));
        assertTrue(state.areNonZeroTexture2dDisabledFast());

        state.onActiveTexture(GL13.GL_TEXTURE1);
        assertEquals(0, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_TEXTURE_2D));

        // 活跃纹理单元未知时必须保守失效全部纹理单元。
        state.invalidateAfterRetainedListReplay(false, false, true);
        state.invalidateAfterRetainedListReplay(fx);
        assertFalse(state.areNonZeroTexture2dDisabledFast());
    }

    @Test
    void bindTexturesAndBindTextureUnitTrackKnownTargetsAndZeroUnbinds() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onCreateTexture(GL11.GL_TEXTURE_2D, 101);
        state.onCreateTexture(GL13.GL_TEXTURE_CUBE_MAP, 202);
        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 50);

        // 批量绑定：unit 0 -> 已知 2D 纹理 101，unit 1 -> 已知非 2D 纹理 202（不破坏 unit 1 的 2D 绑定），unit 2 -> 0 解绑
        state.onActiveTexture(GL13.GL_TEXTURE1);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 60);
        state.onActiveTexture(GL13.GL_TEXTURE2);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 70);

        final IntBuffer buf = IntBuffer.allocate(5);
        buf.put(1, 101);
        buf.put(2, 202);
        buf.put(3, 0);
        buf.position(1).limit(4);
        state.onBindTextures(0, 3, buf);
        assertEquals(1, buf.position());
        assertEquals(4, buf.limit());

        state.onActiveTexture(GL13.GL_TEXTURE0);
        assertEquals(101, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        state.onActiveTexture(GL13.GL_TEXTURE1);
        assertEquals(60, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        assertEquals(202, state.getInteger(GL13.GL_TEXTURE_BINDING_CUBE_MAP));
        state.onActiveTexture(GL13.GL_TEXTURE2);
        assertEquals(0, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));

        // 传入 null 缓冲区按 GL44 规范将 [first, first + count) 全部解绑为 0，且保持缓存有效
        state.onBindTextures(0, 2, null);
        state.onActiveTexture(GL13.GL_TEXTURE0);
        assertEquals(0, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        state.onActiveTexture(GL13.GL_TEXTURE1);
        assertEquals(0, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        assertEquals(0, state.getInteger(GL13.GL_TEXTURE_BINDING_CUBE_MAP));

        // 删除纹理后再次按未知目标绑定该句柄仅使对应单元失效
        state.onDeleteTexture(101);
        state.onBindTextureUnit(0, 101);
        state.onActiveTexture(GL13.GL_TEXTURE0);
        assertNull(state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        state.onActiveTexture(GL13.GL_TEXTURE1);
        assertEquals(0, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
    }

    @Test
    void indexedBufferBindingsTrackBaseRangeMultiBindDeleteAndHighSlots() {
        final SimulatedGlState state = new SimulatedGlState();

        // 初始默认全槽位为 (0, 0, 0)
        assertEquals(0, state.getIntegerIndexed(GL43.GL_SHADER_STORAGE_BUFFER_BINDING, 0));
        assertEquals(0L, state.getInteger64Indexed(GL43.GL_SHADER_STORAGE_BUFFER_START, 0));
        assertEquals(0L, state.getInteger64Indexed(GL43.GL_SHADER_STORAGE_BUFFER_SIZE, 0));
        assertNull(state.getIntegerIndexed(GL43.GL_SHADER_STORAGE_BUFFER_BINDING, -1));
        assertNull(state.getIntegerIndexed(GL43.GL_SHADER_STORAGE_BUFFER_BINDING, 128));

        // glBindBufferRange 同时更新 generic binding 与 indexed (buffer, start, size)
        state.onBindBufferRange(GL43.GL_SHADER_STORAGE_BUFFER, 3, 42, 256L, 4096L);
        assertEquals(42, state.getInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING));
        assertEquals(42, state.getIntegerIndexed(GL43.GL_SHADER_STORAGE_BUFFER_BINDING, 3));
        assertEquals(256L, state.getInteger64Indexed(GL43.GL_SHADER_STORAGE_BUFFER_START, 3));
        assertEquals(4096L, state.getInteger64Indexed(GL43.GL_SHADER_STORAGE_BUFFER_SIZE, 3));

        // glBindBufferBase 同时更新 generic binding，且按规范将 start/size 归零（测试高位槽 >= 64）
        state.onBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 95, 77);
        assertEquals(77, state.getInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING));
        assertEquals(77, state.getIntegerIndexed(GL43.GL_SHADER_STORAGE_BUFFER_BINDING, 95));
        assertEquals(0L, state.getInteger64Indexed(GL43.GL_SHADER_STORAGE_BUFFER_START, 95));
        assertEquals(0L, state.getInteger64Indexed(GL43.GL_SHADER_STORAGE_BUFFER_SIZE, 95));

        // glBindBufferRange 传入非正 size 或负 offset 仅使该槽位失效，不伪造合法状态
        state.onBindBufferRange(GL31.GL_UNIFORM_BUFFER, 2, 88, 0L, 0L);
        assertEquals(88, state.getInteger(GL31.GL_UNIFORM_BUFFER_BINDING));
        assertNull(state.getIntegerIndexed(GL31.GL_UNIFORM_BUFFER_BINDING, 2));
        assertNull(state.getInteger64Indexed(GL31.GL_UNIFORM_BUFFER_SIZE, 2));
        // 传入 buffer=0 按规范清零并恢复有效
        state.onBindBufferRange(GL31.GL_UNIFORM_BUFFER, 2, 0, -1L, -1L);
        assertEquals(0, state.getIntegerIndexed(GL31.GL_UNIFORM_BUFFER_BINDING, 2));
        assertEquals(0L, state.getInteger64Indexed(GL31.GL_UNIFORM_BUFFER_START, 2));
        assertEquals(0L, state.getInteger64Indexed(GL31.GL_UNIFORM_BUFFER_SIZE, 2));

        // glBindBuffersBase / glBindBuffersRange 仅改索引槽位，不改 generic binding
        state.onBindBuffer(GL31.GL_UNIFORM_BUFFER, 100);
        final IntBuffer uboIds = IntBuffer.wrap(new int[] {101, 102});
        state.onBindBuffersBase(GL31.GL_UNIFORM_BUFFER, 4, 2, uboIds);
        assertEquals(100, state.getInteger(GL31.GL_UNIFORM_BUFFER_BINDING));
        assertEquals(101, state.getIntegerIndexed(GL31.GL_UNIFORM_BUFFER_BINDING, 4));
        assertEquals(102, state.getIntegerIndexed(GL31.GL_UNIFORM_BUFFER_BINDING, 5));

        state.onBindBuffersRange(GL43.GL_SHADER_STORAGE_BUFFER, 64, 2,
                new int[] {201, 202}, new long[] {64L, 128L}, new long[] {512L, 1024L});
        assertEquals(77, state.getInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING));
        assertEquals(201, state.getIntegerIndexed(GL43.GL_SHADER_STORAGE_BUFFER_BINDING, 64));
        assertEquals(64L, state.getInteger64Indexed(GL43.GL_SHADER_STORAGE_BUFFER_START, 64));
        assertEquals(512L, state.getInteger64Indexed(GL43.GL_SHADER_STORAGE_BUFFER_SIZE, 64));
        assertEquals(202, state.getIntegerIndexed(GL43.GL_SHADER_STORAGE_BUFFER_BINDING, 65));
        assertEquals(128L, state.getInteger64Indexed(GL43.GL_SHADER_STORAGE_BUFFER_START, 65));
        assertEquals(1024L, state.getInteger64Indexed(GL43.GL_SHADER_STORAGE_BUFFER_SIZE, 65));

        // LongBuffer 重载不推进 position
        final LongBuffer longBuf = LongBuffer.allocate(4);
        longBuf.position(1).limit(2);
        assertTrue(state.getInteger64Indexed(GL43.GL_SHADER_STORAGE_BUFFER_SIZE, 65, longBuf));
        assertEquals(1, longBuf.position());
        assertEquals(1024L, longBuf.get(1));

        // 删除 buffer 时自动解绑 generic 与所有 indexed 槽位（含低位与高位）
        state.onDeleteBuffer(42);
        state.onDeleteBuffer(77);
        state.onDeleteBuffer(202);
        assertEquals(0, state.getInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING));
        assertEquals(0, state.getIntegerIndexed(GL43.GL_SHADER_STORAGE_BUFFER_BINDING, 3));
        assertEquals(0L, state.getInteger64Indexed(GL43.GL_SHADER_STORAGE_BUFFER_START, 3));
        assertEquals(0L, state.getInteger64Indexed(GL43.GL_SHADER_STORAGE_BUFFER_SIZE, 3));
        assertEquals(0, state.getIntegerIndexed(GL43.GL_SHADER_STORAGE_BUFFER_BINDING, 95));
        assertEquals(0, state.getIntegerIndexed(GL43.GL_SHADER_STORAGE_BUFFER_BINDING, 65));
        assertEquals(0L, state.getInteger64Indexed(GL43.GL_SHADER_STORAGE_BUFFER_SIZE, 65));
        assertEquals(201, state.getIntegerIndexed(GL43.GL_SHADER_STORAGE_BUFFER_BINDING, 64));

        // 新增 generic buffer bindings (transform feedback / atomic counter / indirect / query)
        state.onBindBuffer(GL30.GL_TRANSFORM_FEEDBACK_BUFFER, 301);
        state.onBindBuffer(GL42.GL_ATOMIC_COUNTER_BUFFER, 302);
        state.onBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 303);
        state.onBindBuffer(GL43.GL_DISPATCH_INDIRECT_BUFFER, 304);
        state.onBindBuffer(GL44.GL_QUERY_BUFFER, 305);
        assertEquals(301, state.getInteger(GL30.GL_TRANSFORM_FEEDBACK_BUFFER_BINDING));
        assertEquals(302, state.getInteger(GL42.GL_ATOMIC_COUNTER_BUFFER_BINDING));
        assertEquals(303, state.getInteger(GL40.GL_DRAW_INDIRECT_BUFFER_BINDING));
        assertEquals(304, state.getInteger(GL43.GL_DISPATCH_INDIRECT_BUFFER_BINDING));
        assertEquals(305, state.getInteger(GL44.GL_QUERY_BUFFER_BINDING));
    }

    @Test
    void indexedDrawBufferViewportImageUnitAnd64BitConstantsTrackAccurately() {
        final SimulatedGlState state = new SimulatedGlState();

        // 非 0 槽位修改不得污染或失效槽 0
        state.onEnable(GL11.GL_BLEND);
        state.onColorMask(true, true, true, true);
        state.onBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
        state.onBlendEquationSeparate(GL14.GL_FUNC_ADD, GL14.GL_MAX);

        state.onDisablei(GL11.GL_BLEND, 2);
        state.onColorMaski(2, true, false, false, true);
        state.onBlendFunci(2, GL11.GL_ONE, GL11.GL_ONE);
        state.onBlendEquationi(2, GL14.GL_FUNC_SUBTRACT);

        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_BLEND));
        assertEquals(Boolean.TRUE, state.isEnabledIndexed(GL11.GL_BLEND, 0));
        assertEquals(Boolean.FALSE, state.isEnabledIndexed(GL11.GL_BLEND, 2));
        assertEquals(GL11.GL_SRC_ALPHA, state.getInteger(GL14.GL_BLEND_SRC_RGB));
        assertEquals(GL11.GL_ONE, state.getIntegerIndexed(GL14.GL_BLEND_SRC_RGB, 2));
        assertEquals(GL14.GL_FUNC_ADD, state.getInteger(GL14.GL_BLEND_EQUATION));
        assertEquals(GL14.GL_FUNC_SUBTRACT, state.getIntegerIndexed(GL14.GL_BLEND_EQUATION, 2));

        // Push/Pop Attrib 完整保存与恢复多槽位索引状态
        state.onPushAttrib(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_ENABLE_BIT | GL11.GL_VIEWPORT_BIT | GL11.GL_SCISSOR_BIT);
        state.onEnablei(GL11.GL_BLEND, 2);
        state.onColorMaski(2, false, false, false, false);
        state.onViewportIndexed(1, 10.5f, 20.5f, 640.0f, 360.0f);
        state.onScissorIndexed(1, 1, 2, 300, 200);
        state.onDepthRangeIndexed(1, 0.2, 0.8);
        final Float viewportX1 = state.getFloatIndexed(GL11.GL_VIEWPORT, 1);
        final Double depthNear1 = state.getDoubleIndexed(GL11.GL_DEPTH_RANGE, 1);
        assertNotNull(viewportX1);
        assertNotNull(depthNear1);
        assertEquals(10.5f, viewportX1, 1e-6f);
        assertEquals(0.2, depthNear1, 1e-9);
        state.onPopAttrib();

        assertEquals(Boolean.FALSE, state.isEnabledIndexed(GL11.GL_BLEND, 2));
        final ByteBuffer maskBuf = ByteBuffer.allocate(4);
        assertTrue(state.getBooleanIndexed(GL11.GL_COLOR_WRITEMASK, 2, maskBuf));
        assertEquals(1, maskBuf.get(0));
        assertEquals(0, maskBuf.get(1));
        assertEquals(0, maskBuf.get(2));
        assertEquals(1, maskBuf.get(3));
        assertNull(state.getFloatIndexed(GL11.GL_VIEWPORT, 1));
        final Double restoredDepthNear1 = state.getDoubleIndexed(GL11.GL_DEPTH_RANGE, 1);
        assertNotNull(restoredDepthNear1);
        assertEquals(0.0, restoredDepthNear1, 1e-9);

        // Image units、multi-bind samplers 与 glTexStorage2D
        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 500);
        state.onTexStorage2D(GL11.GL_TEXTURE_2D, GL30.GL_RGBA16F, 512, 256);
        assertEquals(512, state.getTexLevelParam(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH));
        assertEquals(256, state.getTexLevelParam(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT));
        assertEquals(GL30.GL_RGBA16F, state.getTexLevelParam(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT));

        state.onBindImageTexture(1, 500, 0, true, 0, GL15.GL_READ_WRITE, GL30.GL_RGBA16F);
        assertEquals(500, state.getIntegerIndexed(GL42.GL_IMAGE_BINDING_NAME, 1));
        assertEquals(Boolean.TRUE, state.getBooleanIndexed(GL42.GL_IMAGE_BINDING_LAYERED, 1));
        assertEquals(GL30.GL_RGBA16F, state.getIntegerIndexed(GL42.GL_IMAGE_BINDING_FORMAT, 1));
        state.onDeleteTexture(500);
        assertEquals(0, state.getIntegerIndexed(GL42.GL_IMAGE_BINDING_NAME, 1));
        assertEquals(Boolean.FALSE, state.getBooleanIndexed(GL42.GL_IMAGE_BINDING_LAYERED, 1));

        // glBindImageTextures 对普通 2D 纹理应为 layered=false，3D 纹理应为 layered=true，未知目标纹理回退查询
        state.onCreateTexture(GL11.GL_TEXTURE_2D, 501);
        state.onCreateTexture(org.lwjgl.opengl.GL12.GL_TEXTURE_3D, 502);
        state.onBindImageTextures(0, 3, IntBuffer.wrap(new int[] {501, 502, 503}));
        assertEquals(501, state.getIntegerIndexed(GL42.GL_IMAGE_BINDING_NAME, 0));
        assertEquals(Boolean.FALSE, state.getBooleanIndexed(GL42.GL_IMAGE_BINDING_LAYERED, 0));
        assertEquals(502, state.getIntegerIndexed(GL42.GL_IMAGE_BINDING_NAME, 1));
        assertEquals(Boolean.TRUE, state.getBooleanIndexed(GL42.GL_IMAGE_BINDING_LAYERED, 1));
        assertEquals(503, state.getIntegerIndexed(GL42.GL_IMAGE_BINDING_NAME, 2));
        assertNull(state.getBooleanIndexed(GL42.GL_IMAGE_BINDING_LAYERED, 2));
        state.adoptBooleanIndexed(GL42.GL_IMAGE_BINDING_LAYERED, 2, false);
        assertEquals(Boolean.FALSE, state.getBooleanIndexed(GL42.GL_IMAGE_BINDING_LAYERED, 2));

        state.onBindSamplers(1, 2, IntBuffer.wrap(new int[] {71, 72}));
        state.onActiveTexture(GL13.GL_TEXTURE1);
        assertEquals(71, state.getInteger(GL33.GL_SAMPLER_BINDING));
        state.onActiveTexture(GL13.GL_TEXTURE2);
        assertEquals(72, state.getInteger(GL33.GL_SAMPLER_BINDING));
        state.onBindSamplers(1, 2, null);
        assertEquals(0, state.getInteger(GL33.GL_SAMPLER_BINDING));

        // 64 位只读常量、索引常量、stringi 缓存与上下文重建清理
        final long bigTimeout = 0x7FFF_FFFF_FFFF_FFFFL;
        state.adoptInteger64(GL32.GL_MAX_SERVER_WAIT_TIMEOUT, bigTimeout);
        assertEquals(bigTimeout, state.getInteger64(GL32.GL_MAX_SERVER_WAIT_TIMEOUT));
        assertEquals(Integer.MAX_VALUE, state.getInteger(GL32.GL_MAX_SERVER_WAIT_TIMEOUT));

        state.adoptIntegerIndexed(GL43.GL_MAX_COMPUTE_WORK_GROUP_SIZE, 0, 1024);
        assertEquals(1024, state.getIntegerIndexed(GL43.GL_MAX_COMPUTE_WORK_GROUP_SIZE, 0));
        assertEquals(1024L, state.getInteger64Indexed(GL43.GL_MAX_COMPUTE_WORK_GROUP_SIZE, 0));

        state.adoptStringIndexed(GL11.GL_EXTENSIONS, 0, "GL_ARB_shader_storage_buffer_object");
        assertEquals("GL_ARB_shader_storage_buffer_object", state.cachedStringIndexed(GL11.GL_EXTENSIONS, 0));

        state.onContextRecreated();
        assertNull(state.getInteger64(GL32.GL_MAX_SERVER_WAIT_TIMEOUT));
        assertNull(state.getIntegerIndexed(GL43.GL_MAX_COMPUTE_WORK_GROUP_SIZE, 0));
        assertNull(state.cachedStringIndexed(GL11.GL_EXTENSIONS, 0));
    }

    @Test
    void perVaoElementArrayBufferAndNonZeroTextureUnitsSurviveSwitchesAndDisplayLists() {
        final SimulatedGlState state = new SimulatedGlState();

        // VAO 0 绑定 EBO=10，新建 VAO 5 默认 EBO=0，切到 VAO 5 绑 EBO=20，再切回 VAO 0 与 VAO 5 均不得失效
        state.onBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 10);
        state.onGenVertexArray(5);
        state.onBindVertexArray(5);
        assertEquals(0, state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING));
        state.onBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 20);
        state.onBindVertexArray(0);
        assertEquals(10, state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING));
        state.onBindVertexArray(5);
        assertEquals(20, state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING));

        // DSA glVertexArrayElementBuffer 同步更新目标 VAO 与当前 VAO
        state.onVertexArrayElementBuffer(5, 25);
        assertEquals(25, state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING));
        state.onVertexArrayElementBuffer(0, 15);
        state.onBindVertexArray(0);
        assertEquals(15, state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING));

        // 删除非当前 VAO 5 上绑定的 EBO=25 后，切到 VAO 5 保守失效等待权威回填
        state.onDeleteBuffer(25);
        assertEquals(15, state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING));
        state.onBindVertexArray(5);
        assertNull(state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING));
        state.adoptInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING, 0);
        state.onBindVertexArray(0);
        state.onBindVertexArray(5);
        assertEquals(0, state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING));

        // onDirectTextureUploaded 标记 2D 目标后，glBindTextureUnit 绑定到非 0 单元保持有效
        state.onDirectTextureUploaded(888, GL11.GL_RGBA, 128, 128);
        state.onBindTextureUnit(1, 888);
        state.onActiveTexture(GL13.GL_TEXTURE1);
        assertEquals(888, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));

        // glBindMultiTextureEXT 同步更新指定纹理单元
        state.onBindMultiTexture(GL13.GL_TEXTURE2, GL11.GL_TEXTURE_2D, 889);
        state.onActiveTexture(GL13.GL_TEXTURE2);
        assertEquals(889, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));

        // 不含 glActiveTexture 的显示列表仅使当前活跃纹理单元失效，不破坏 unit 1 / unit 2
        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onNewList(40, GL11.GL_COMPILE);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 901);
        state.onEndList();
        state.onCallList(40);
        assertNull(state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        state.onActiveTexture(GL13.GL_TEXTURE1);
        assertEquals(888, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        state.onActiveTexture(GL13.GL_TEXTURE2);
        assertEquals(889, state.getInteger(GL11.GL_TEXTURE_BINDING_2D));

        // GL_CONTEXT_PROFILE_MASK 作为上下文只读常量缓存
        assertNull(state.getInteger(GL32.GL_CONTEXT_PROFILE_MASK));
        state.adoptInteger(GL32.GL_CONTEXT_PROFILE_MASK, GL32.GL_CONTEXT_COMPATIBILITY_PROFILE_BIT);
        assertEquals(GL32.GL_CONTEXT_COMPATIBILITY_PROFILE_BIT, state.getInteger(GL32.GL_CONTEXT_PROFILE_MASK));
        state.onContextRecreated();
        assertNull(state.getInteger(GL32.GL_CONTEXT_PROFILE_MASK));
    }

    @Test
    void repeatedUniformBlendFuncBroadcastKeepsAllIndexedSlotsAccurate() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        for (int i = 0; i < 32; i++) {
            state.onBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        }
        for (int i = 0; i < 16; i++) {
            assertEquals(GL11.GL_SRC_ALPHA, state.getIntegerIndexed(GL14.GL_BLEND_SRC_RGB, i));
            assertEquals(GL11.GL_ONE_MINUS_SRC_ALPHA, state.getIntegerIndexed(GL14.GL_BLEND_DST_RGB, i));
        }
        // 广播后单槽索引修改不得被后续相同广播覆盖
        state.onBlendFunci(3, GL11.GL_ONE, GL11.GL_ONE);
        assertEquals(GL11.GL_ONE, state.getIntegerIndexed(GL14.GL_BLEND_SRC_RGB, 3));
        state.onBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        assertEquals(GL11.GL_SRC_ALPHA, state.getIntegerIndexed(GL14.GL_BLEND_SRC_RGB, 3));
        // 仅部分槽有效的快照路径不得误走统一缓存
        state.onContextRecreated();
        assertEquals(GL11.GL_ONE, state.getIntegerIndexed(GL14.GL_BLEND_SRC_RGB, 0));
        // onContextRecreated 后 IndexedGlState 恢复全槽默认值，仍可继续广播与索引查询
        assertEquals(GL11.GL_ONE, state.getIntegerIndexed(GL14.GL_BLEND_SRC_RGB, 1));
        state.onBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        assertEquals(GL11.GL_SRC_ALPHA, state.getIntegerIndexed(GL14.GL_BLEND_SRC_RGB, 1));
    }

    private static void assertMatrixRead(final SimulatedGlState state, final int pname,
                                         final float[] expected, final boolean direct, final int offset) {
        final int total = offset + 16 + 2;
        final FloatBuffer buf = direct
                ? ByteBuffer.allocateDirect(total * Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
                : FloatBuffer.allocate(total);
        fillFloatSentinel(buf, -88.5f);
        buf.position(offset).limit(offset + 16);

        assertTrue(state.getFloat(pname, buf));
        assertEquals(offset, buf.position());
        assertEquals(offset + 16, buf.limit());
        buf.limit(total);

        for (int i = 0; i < offset; i++) {
            assertEquals(-88.5f, buf.get(i));
        }
        for (int i = 0; i < 16; i++) {
            assertEquals(expected[i], buf.get(offset + i), 1e-6f);
        }
        for (int i = offset + 16; i < total; i++) {
            assertEquals(-88.5f, buf.get(i));
        }
    }

    private static void fillIntSentinel(final IntBuffer buf, final int sentinel) {
        for (int i = 0; i < buf.capacity(); i++) {
            buf.put(i, sentinel);
        }
    }

    private static void fillFloatSentinel(final FloatBuffer buf, final float sentinel) {
        for (int i = 0; i < buf.capacity(); i++) {
            buf.put(i, sentinel);
        }
    }

}
