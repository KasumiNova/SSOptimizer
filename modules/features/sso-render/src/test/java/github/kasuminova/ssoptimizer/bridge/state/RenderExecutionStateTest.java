package github.kasuminova.ssoptimizer.bridge.state;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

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
}
