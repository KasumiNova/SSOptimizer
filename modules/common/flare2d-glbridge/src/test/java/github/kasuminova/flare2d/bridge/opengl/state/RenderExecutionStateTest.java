package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.state.GlStateTracker;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL43;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RenderExecutionStateTest {

    @Test
    void tracksPerUnitTexture2dEnableAcrossPushPopAttribAndCalibration() {
        final RenderExecutionState state = new RenderExecutionState();

        assertTrue(state.isTex2dEnableKnown(0));
        assertFalse(state.isTex2dEnabled(0));

        state.onEnable(GL11.GL_TEXTURE_2D);
        assertTrue(state.isTex2dEnabled(0));
        assertFalse(state.isTex2dEnabled(1));

        state.onActiveTexture(GL13.GL_TEXTURE1);
        state.onEnable(GL11.GL_TEXTURE_2D);
        assertTrue(state.isTex2dEnabled(1));

        // GL_ENABLE_BIT 与 GL_TEXTURE_BIT 均须保存和还原各纹理单元的 GL_TEXTURE_2D 启用态。
        state.onPushAttrib(GL11.GL_ENABLE_BIT);
        state.onDisable(GL11.GL_TEXTURE_2D);
        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onDisable(GL11.GL_TEXTURE_2D);
        assertFalse(state.isTex2dEnabled(0));
        assertFalse(state.isTex2dEnabled(1));

        state.onPopAttrib();
        assertTrue(state.isTex2dEnabled(0));
        assertTrue(state.isTex2dEnabled(1));

        state.onPushAttrib(GL11.GL_TEXTURE_BIT);
        state.onDisable(GL11.GL_TEXTURE_2D);
        assertFalse(state.isTex2dEnabled(0));
        state.onPopAttrib();
        assertTrue(state.isTex2dEnabled(0));

        // 未知态下通过单单元校准恢复已知位与绑定。
        state.onUnknownExternalState();
        assertFalse(state.isTex2dEnableKnown(0));
        assertFalse(state.isTex2dEnableKnown(1));
        state.onTexture2dEnabledUnit(0, true);
        state.onTexture2dBoundUnit(0, 77);
        assertTrue(state.isTex2dEnableKnown(0));
        assertTrue(state.isTex2dEnabled(0));
        assertFalse(state.isTex2dEnableKnown(1));
        assertTrue(state.isTex2dKnown(0));
        assertEquals(77, state.boundTex2d(0));
    }

    @Test
    void propagatesTexture2dEnableDisplayListSideEffectOnlyWhenUncovered() {
        final RenderExecutionState state = new RenderExecutionState();

        // 受 GL_TEXTURE_BIT 覆盖的 GL_TEXTURE_2D 切换不向外泄露副作用。
        state.onNewList(1, GL11.GL_COMPILE);
        state.onPushAttrib(GL11.GL_TEXTURE_BIT);
        state.onEnable(GL11.GL_TEXTURE_2D);
        state.onPopAttrib();
        state.onEndList();
        assertEquals(0, state.displayListSideEffects(1) & RenderExecutionState.SIDE_TEX2D_ENABLE);

        // 未被覆盖的 GL_TEXTURE_2D 切换在调用列表后必须使启用态失效。
        state.onNewList(2, GL11.GL_COMPILE);
        state.onEnable(GL11.GL_TEXTURE_2D);
        state.onEndList();
        assertTrue((state.displayListSideEffects(2) & RenderExecutionState.SIDE_TEX2D_ENABLE) != 0);

        state.onCallList(2);
        assertFalse(state.isTex2dEnableKnown(0));
        assertFalse(state.isTex2dEnableKnown(1));
    }

    @Test
    void tracksFramebufferAndGenericBufferBindingsAcrossDeleteInvalidateAndContextReset() {
        final RenderExecutionState state = new RenderExecutionState();

        assertTrue(state.isDrawFramebufferKnown());
        assertTrue(state.isReadFramebufferKnown());
        assertTrue(state.isUniformBufferKnown());
        assertTrue(state.isShaderStorageBufferKnown());

        state.onBindFramebuffer(GL30.GL_FRAMEBUFFER, 10);
        assertEquals(10, state.drawFramebufferBinding());
        assertEquals(10, state.readFramebufferBinding());

        state.onBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 11);
        assertEquals(11, state.drawFramebufferBinding());
        assertEquals(10, state.readFramebufferBinding());

        state.onBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 12);
        assertEquals(11, state.drawFramebufferBinding());
        assertEquals(12, state.readFramebufferBinding());

        state.onDeleteFramebuffer(11);
        assertEquals(0, state.drawFramebufferBinding());
        assertEquals(12, state.readFramebufferBinding());

        state.onBindGenericBuffer(GL31.GL_UNIFORM_BUFFER, 21);
        state.onBindGenericBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 22);
        assertEquals(21, state.uniformBufferBinding());
        assertEquals(22, state.shaderStorageBufferBinding());

        state.onDeleteBuffer(21);
        assertEquals(0, state.uniformBufferBinding());
        assertEquals(22, state.shaderStorageBufferBinding());

        state.onUnknownExternalState();
        assertFalse(state.isDrawFramebufferKnown());
        assertFalse(state.isReadFramebufferKnown());
        assertFalse(state.isUniformBufferKnown());
        assertFalse(state.isShaderStorageBufferKnown());

        state.onBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 30);
        state.onBindGenericBuffer(GL31.GL_UNIFORM_BUFFER, 31);
        assertTrue(state.isDrawFramebufferKnown());
        assertFalse(state.isReadFramebufferKnown());
        assertTrue(state.isUniformBufferKnown());
        assertFalse(state.isShaderStorageBufferKnown());

        state.onContextRecreated();
        assertTrue(state.isDrawFramebufferKnown());
        assertTrue(state.isReadFramebufferKnown());
        assertTrue(state.isUniformBufferKnown());
        assertTrue(state.isShaderStorageBufferKnown());
        assertEquals(0, state.drawFramebufferBinding());
        assertEquals(0, state.readFramebufferBinding());
        assertEquals(0, state.uniformBufferBinding());
        assertEquals(0, state.shaderStorageBufferBinding());
    }

    @Test
    void delegatesGeneralGlStateDirectlyToSingleSourceGlStateTracker() {
        final GlStateTracker tracker = GlStateTracker.create(GlBackend.lwjgl3());
        final RenderExecutionState state = new RenderExecutionState(tracker);

        // 直接更新底层 GlStateTracker 后，RenderExecutionState 必须立即观察到同一状态，无镜像分叉。
        tracker.onLegacyUseProgram(12);
        assertEquals(12, state.activeProgram());
        assertTrue(state.isProgramBlocking());
        assertFalse(state.canFold2dMatrix());

        tracker.onLegacyUseProgram(0);
        tracker.onLegacyMatrixMode(GL11.GL_PROJECTION);
        assertEquals(GL11.GL_PROJECTION, state.matrixMode());
        assertFalse(state.canFold2dMatrix());

        tracker.onLegacyMatrixMode(GL11.GL_MODELVIEW);
        assertTrue(state.canFold2dMatrix());

        tracker.onLegacyBindTexture2dUnit(3, 88);
        assertTrue(state.isTex2dKnown(3));
        assertEquals(88, state.boundTex2d(3));

        tracker.invalidateLegacyMatrixMode();
        assertTrue(state.isMatrixModeUnknown());
        assertFalse(state.canFold2dMatrix());
    }
}
