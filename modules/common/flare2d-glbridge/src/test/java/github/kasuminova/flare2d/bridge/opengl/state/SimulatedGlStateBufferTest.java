package github.kasuminova.flare2d.bridge.opengl.state;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        assertNull(state.getBoolean(GL11.GL_TEXTURE_GEN_S));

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
        assertNull(state.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING));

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
    void secondarySliceDeltaMergesPreciselyWithoutInvalidatingUntouchedStates() {
        final SimulatedGlState main = new SimulatedGlState();
        main.onActiveTexture(GL13.GL_TEXTURE0);
        main.onBindTexture(GL11.GL_TEXTURE_2D, 10);
        main.onBlendEquationSeparate(GL14.GL_FUNC_ADD, GL14.GL_MAX);
        main.onStencilFunc(GL11.GL_EQUAL, 3, 0xFF);
        main.onScissor(1, 2, 300, 400);

        // 常规切片：仅在入口纹理单元换绑纹理、改混合因子、关混合，不碰模板/裁剪/混合方程
        final SimulatedGlState slice1 = new SimulatedGlState();
        slice1.resetForSecondarySlice();
        slice1.onBindTexture(GL11.GL_TEXTURE_2D, 77);
        slice1.onEnable(GL11.GL_TEXTURE_2D);
        slice1.onBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
        slice1.onDisable(GL11.GL_BLEND);

        final SimulatedGlState.SliceStateDelta delta1 = new SimulatedGlState.SliceStateDelta();
        slice1.exportSecondarySliceDelta(delta1);
        main.applySecondarySliceDelta(delta1);

        assertEquals(GL13.GL_TEXTURE0, main.getInteger(GL13.GL_ACTIVE_TEXTURE));
        assertEquals(77, main.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        assertEquals(Boolean.TRUE, main.getBoolean(GL11.GL_TEXTURE_2D));
        assertEquals(Boolean.FALSE, main.getBoolean(GL11.GL_BLEND));
        assertEquals(GL11.GL_SRC_ALPHA, main.getInteger(GL11.GL_BLEND_SRC));
        assertEquals(GL11.GL_ONE, main.getInteger(GL11.GL_BLEND_DST));
        // 未触碰的状态保持原样且仍然有效
        assertEquals(GL14.GL_MAX, main.getInteger(GL20.GL_BLEND_EQUATION_ALPHA));
        assertEquals(GL11.GL_EQUAL, main.getInteger(GL11.GL_STENCIL_FUNC));
        assertEquals(3, main.getInteger(GL11.GL_STENCIL_REF));
        assertEquals(1, main.getInteger(GL11.GL_SCISSOR_BOX));

        // 切换多纹理单元的切片：入口单元先绑 88，再切 TEXTURE1 绑 99，再切回 TEXTURE0
        final SimulatedGlState slice2 = new SimulatedGlState();
        slice2.resetForSecondarySlice();
        slice2.onBindTexture(GL11.GL_TEXTURE_2D, 88);
        slice2.onActiveTexture(GL13.GL_TEXTURE1);
        slice2.onBindTexture(GL11.GL_TEXTURE_2D, 99);
        slice2.onActiveTexture(GL13.GL_TEXTURE0);
        final SimulatedGlState.SliceStateDelta delta2 = new SimulatedGlState.SliceStateDelta();
        slice2.exportSecondarySliceDelta(delta2);
        main.applySecondarySliceDelta(delta2);

        assertEquals(88, main.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        main.onActiveTexture(GL13.GL_TEXTURE1);
        assertEquals(99, main.getInteger(GL11.GL_TEXTURE_BINDING_2D));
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
        assertEquals(2.5f, state.getFloat(GL11.GL_LINE_WIDTH), 1e-6f);
        assertEquals(2.5, state.getDouble(GL11.GL_LINE_WIDTH), 1e-6);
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

        // 独立子状态切片合并：只改 glLineWidth 与正面模板不得覆盖主线程的 pointSize 与背面模板
        state.onPointSize(4.0f);
        state.onStencilFuncSeparate(GL11.GL_BACK, GL11.GL_NOTEQUAL, 5, 0xF0);
        final SimulatedGlState slice = new SimulatedGlState();
        slice.resetForSecondarySlice();
        slice.onLineWidth(3.0f);
        slice.onStencilFuncSeparate(GL11.GL_FRONT, GL11.GL_ALWAYS, 1, 0x0F);
        final SimulatedGlState.SliceStateDelta delta = new SimulatedGlState.SliceStateDelta();
        slice.exportSecondarySliceDelta(delta);
        state.applySecondarySliceDelta(delta);
        assertEquals(3.0f, state.getFloat(GL11.GL_LINE_WIDTH), 1e-6f);
        assertEquals(4.0f, state.getFloat(GL11.GL_POINT_SIZE), 1e-6f);
        assertEquals(GL11.GL_ALWAYS, state.getInteger(GL11.GL_STENCIL_FUNC));
        assertEquals(GL11.GL_NOTEQUAL, state.getInteger(GL20.GL_STENCIL_BACK_FUNC));
    }

    @Test
    void secondarySliceBalancedPushPopAttribPreservesMainStateAndTextureBindings() {
        final SimulatedGlState main = new SimulatedGlState();
        main.onActiveTexture(GL13.GL_TEXTURE0);
        main.onBindTexture(GL11.GL_TEXTURE_2D, 42);
        main.onEnable(GL11.GL_TEXTURE_2D);
        main.onEnable(GL11.GL_BLEND);
        main.onBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        main.onBindBuffer(GL15.GL_ARRAY_BUFFER, 15);
        main.onPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 2);

        final SimulatedGlState slice = new SimulatedGlState();
        slice.resetForSecondarySlice();
        slice.onPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT | GL11.GL_COLOR_BUFFER_BIT);
        slice.onActiveTexture(GL13.GL_TEXTURE2);
        slice.onBindTexture(GL11.GL_TEXTURE_2D, 999);
        slice.onDisable(GL11.GL_TEXTURE_2D);
        slice.onDisable(GL11.GL_BLEND);
        slice.onBlendFunc(GL11.GL_ONE, GL11.GL_ONE);
        slice.onPopAttrib();

        slice.onPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT | GL11.GL_CLIENT_PIXEL_STORE_BIT);
        slice.onBindBuffer(GL15.GL_ARRAY_BUFFER, 888);
        slice.onPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
        slice.onPopClientAttrib();

        final SimulatedGlState.SliceStateDelta delta = new SimulatedGlState.SliceStateDelta();
        slice.exportSecondarySliceDelta(delta);
        assertFalse(delta.complexAttrib);
        main.applySecondarySliceDelta(delta);

        assertEquals(GL13.GL_TEXTURE0, main.getInteger(GL13.GL_ACTIVE_TEXTURE));
        assertEquals(42, main.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        assertEquals(Boolean.TRUE, main.getBoolean(GL11.GL_TEXTURE_2D));
        assertEquals(Boolean.TRUE, main.getBoolean(GL11.GL_BLEND));
        assertEquals(GL11.GL_SRC_ALPHA, main.getInteger(GL11.GL_BLEND_SRC));
        assertEquals(15, main.getInteger(GL15.GL_ARRAY_BUFFER_BINDING));
        assertEquals(2, main.getInteger(GL11.GL_UNPACK_ALIGNMENT));
    }

    @Test
    void secondarySlicePartialPushAttribMaskKeepsUnprotectedTextureChanges() {
        final SimulatedGlState main = new SimulatedGlState();
        main.onActiveTexture(GL13.GL_TEXTURE0);
        main.onBindTexture(GL11.GL_TEXTURE_2D, 10);
        main.onDisable(GL11.GL_TEXTURE_2D);
        main.onEnable(GL11.GL_BLEND);

        final SimulatedGlState slice = new SimulatedGlState();
        slice.resetForSecondarySlice();
        slice.onBindTexture(GL11.GL_TEXTURE_2D, 50);
        // 仅保存 ENABLE_BIT，不含 TEXTURE_BIT：GL_TEXTURE_2D 启用位与 GL_BLEND 会恢复，
        // 但 activeTexture 与 unit 1 的纹理绑定变更必须保留给主线程。
        slice.onPushAttrib(GL11.GL_ENABLE_BIT);
        slice.onEnable(GL11.GL_TEXTURE_2D);
        slice.onDisable(GL11.GL_BLEND);
        slice.onActiveTexture(GL13.GL_TEXTURE1);
        slice.onBindTexture(GL11.GL_TEXTURE_2D, 99);
        slice.onEnable(GL11.GL_TEXTURE_2D);
        slice.onPopAttrib();

        final SimulatedGlState.SliceStateDelta delta = new SimulatedGlState.SliceStateDelta();
        slice.exportSecondarySliceDelta(delta);
        assertFalse(delta.complexAttrib);
        main.applySecondarySliceDelta(delta);

        assertEquals(GL13.GL_TEXTURE1, main.getInteger(GL13.GL_ACTIVE_TEXTURE));
        assertEquals(99, main.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        assertEquals(Boolean.TRUE, main.getBoolean(GL11.GL_BLEND));
        main.onActiveTexture(GL13.GL_TEXTURE0);
        assertEquals(50, main.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        assertEquals(Boolean.FALSE, main.getBoolean(GL11.GL_TEXTURE_2D));
    }

    @Test
    void secondarySliceUnbalancedPushOrPopAttribStillFallsBackConservatively() {
        final SimulatedGlState main = new SimulatedGlState();
        main.onActiveTexture(GL13.GL_TEXTURE0);
        main.onBindTexture(GL11.GL_TEXTURE_2D, 77);

        final SimulatedGlState unclosed = new SimulatedGlState();
        unclosed.resetForSecondarySlice();
        unclosed.onPushAttrib(GL11.GL_ENABLE_BIT);
        final SimulatedGlState.SliceStateDelta delta1 = new SimulatedGlState.SliceStateDelta();
        unclosed.exportSecondarySliceDelta(delta1);
        assertTrue(delta1.complexAttrib);
        main.applySecondarySliceDelta(delta1);
        assertNull(main.getInteger(GL11.GL_TEXTURE_BINDING_2D));

        main.onActiveTexture(GL13.GL_TEXTURE0);
        main.onBindTexture(GL11.GL_TEXTURE_2D, 88);
        final SimulatedGlState underflow = new SimulatedGlState();
        underflow.resetForSecondarySlice();
        underflow.onPopAttrib();
        final SimulatedGlState.SliceStateDelta delta2 = new SimulatedGlState.SliceStateDelta();
        underflow.exportSecondarySliceDelta(delta2);
        assertTrue(delta2.complexAttrib);
        main.applySecondarySliceDelta(delta2);
        assertNull(main.getInteger(GL11.GL_TEXTURE_BINDING_2D));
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

        // 复用工作线程切片时 resetForSecondarySlice 必须清空上一切片的纹理目标缓存，避免句柄复用污染
        final SimulatedGlState slice = new SimulatedGlState();
        slice.resetForSecondarySlice();
        slice.onBindTexture(GL11.GL_TEXTURE_2D, 303);
        slice.resetForSecondarySlice();
        slice.onBindTextureUnit(0, 303);
        final SimulatedGlState.SliceStateDelta reusedDelta = new SimulatedGlState.SliceStateDelta();
        slice.exportSecondarySliceDelta(reusedDelta);
        assertTrue(reusedDelta.unknownTex2dBinding);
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
