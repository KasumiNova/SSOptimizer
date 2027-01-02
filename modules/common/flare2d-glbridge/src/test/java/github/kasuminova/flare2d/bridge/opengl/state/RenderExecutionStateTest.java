package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlStateTracker;
import github.kasuminova.flare2d.state.StencilMode;
import org.jspecify.annotations.Nullable;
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
    void gatesInstancedShaderOnClipPlanesTexGenNonZeroTex2dPerUnitTexEnvAndPolygonMode() {
        final RenderExecutionState state = new RenderExecutionState();
        assertTrue(state.canUseInstancedShader());

        // GL_CLIP_PLANE0..5 启用后禁止走实例化着色器，GL_TRANSFORM_BIT 弹栈恢复。
        state.onPushAttrib(GL11.GL_TRANSFORM_BIT);
        state.onEnable(GL11.GL_CLIP_PLANE0);
        assertFalse(state.canUseInstancedShader());
        state.onPopAttrib();
        assertTrue(state.canUseInstancedShader());

        // GL_TEXTURE_GEN_S/T/R/Q 按纹理单元独立追踪，任意单元启用即阻断。
        state.onPushAttrib(GL11.GL_TEXTURE_BIT);
        state.onActiveTexture(GL13.GL_TEXTURE1);
        state.onEnable(GL11.GL_TEXTURE_GEN_T);
        state.onActiveTexture(GL13.GL_TEXTURE0);
        assertFalse(state.canUseInstancedShader());
        state.onPopAttrib();
        assertTrue(state.canUseInstancedShader());

        // 非零单元启用 GL_TEXTURE_2D 阻断实例化着色器，单元 0 启用不阻断。
        state.onEnable(GL11.GL_TEXTURE_2D);
        assertTrue(state.canUseInstancedShader());
        state.onActiveTexture(GL13.GL_TEXTURE1);
        state.onEnable(GL11.GL_TEXTURE_2D);
        state.onActiveTexture(GL13.GL_TEXTURE0);
        assertFalse(state.canUseInstancedShader());
        state.onActiveTexture(GL13.GL_TEXTURE1);
        state.onDisable(GL11.GL_TEXTURE_2D);
        state.onActiveTexture(GL13.GL_TEXTURE0);
        assertTrue(state.canUseInstancedShader());

        // 按纹理单元隔离 GL_TEXTURE_ENV：单元 1 改非默认后，单元 0 设回 GL_MODULATE 不得放行。
        state.onPushAttrib(GL11.GL_TEXTURE_BIT);
        state.onActiveTexture(GL13.GL_TEXTURE1);
        state.onTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_REPLACE);
        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
        assertFalse(state.canUseInstancedShader());
        state.onPopAttrib();
        assertTrue(state.canUseInstancedShader());

        // GL_POLYGON_MODE 非 GL_FILL 阻断实例化着色器，GL_POLYGON_BIT 弹栈恢复。
        state.onPushAttrib(GL11.GL_POLYGON_BIT);
        state.onPolygonMode(GL11.GL_FRONT_AND_BACK, GL11.GL_LINE);
        assertFalse(state.canUseInstancedShader());
        state.onPopAttrib();
        assertTrue(state.canUseInstancedShader());
    }

    @Test
    void isolatesTextureMatrixStackPerUnitAndInvalidatesStencilParamsOnPopAttrib() {
        final RenderExecutionState state = new RenderExecutionState();

        // 单元 1 修改纹理矩阵不影响单元 0，也不影响在单元 0 上走实例化着色器。
        state.onMatrixMode(GL11.GL_TEXTURE);
        state.onActiveTexture(GL13.GL_TEXTURE1);
        state.onPushMatrix();
        state.onMatrixModified();
        assertFalse(state.isTextureMatrixIdentity(1));
        assertTrue(state.isTextureMatrixIdentity(0));

        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onMatrixMode(GL11.GL_MODELVIEW);
        assertTrue(state.isTextureMatrixIdentity());
        assertTrue(state.canUseInstancedShader());

        // 切回单元 1 弹栈恢复单位矩阵，不影响单元 0。
        state.onActiveTexture(GL13.GL_TEXTURE1);
        state.onMatrixMode(GL11.GL_TEXTURE);
        state.onPopMatrix();
        assertTrue(state.isTextureMatrixIdentity(1));
        assertTrue(state.isTextureMatrixIdentity(0));

        // 验证 onPopAttrib 含 GL_STENCIL_BUFFER_BIT 时通知底层 GlStateTracker 作废模板参数。
        final boolean[] stencilInvalidated = {false};
        final int[] stencilNotifications = {0};
        final GlStateTracker base = GlStateTracker.create(GlBackend.lwjgl3());
        final GlStateTracker spyTracker = new GlStateTracker() {

            @Override
            public github.kasuminova.flare2d.state.GlExecutionDomain domain() {
                return base.domain();
            }

            @Override
            public int availableTextureSlots(int m) {
                return base.availableTextureSlots(m);
            }

            @Override
            public void enterModern(int p, int v,
                                    @Nullable BlendMode b,
                                    @Nullable StencilMode s,
                                    @Nullable AlphaTestMode a,
                                    int @Nullable [] t, int c) {
                base.enterModern(p, v, b, s, a, t, c);
            }

            @Override
            public void ensureLegacy() {
                base.ensureLegacy();
            }

            @Override
            public void onModernProgramBound(int p) {
                base.onModernProgramBound(p);
            }

            @Override
            public void onModernVaoBound(int v) {
                base.onModernVaoBound(v);
            }

            @Override
            public void onModernArrayBufferBound(int b) {
                base.onModernArrayBufferBound(b);
            }

            @Override
            public void onModernVao0ElementArrayBufferBound(int b) {
                base.onModernVao0ElementArrayBufferBound(b);
            }

            @Override
            public void setModernVao(int v) {
                base.setModernVao(v);
            }

            @Override
            public void setModernActiveTextureUnit(int u) {
                base.setModernActiveTextureUnit(u);
            }

            @Override
            public void setModernTexture2dEnabled(int u, boolean e) {
                base.setModernTexture2dEnabled(u, e);
            }

            @Override
            public void setModernBlend(github.kasuminova.flare2d.state.BlendMode b) {
                base.setModernBlend(b);
            }

            @Override
            public void onModernTexture2dBound(int u, int t) {
                base.onModernTexture2dBound(u, t);
            }

            @Override
            public void invalidateModernTexture2d(int u) {
                base.invalidateModernTexture2d(u);
            }

            @Override
            public void invalidateModernVao0Buffers() {
                base.invalidateModernVao0Buffers();
            }

            @Override
            public void invalidateModernBindings() {
                base.invalidateModernBindings();
            }

            @Override
            public void onModernColorMaskChanged(boolean r, boolean g, boolean b, boolean a) {
                base.onModernColorMaskChanged(r, g, b, a);
            }

            @Override
            public boolean hasDirtyModernState() {
                return base.hasDirtyModernState();
            }

            @Override
            public void onLegacyUseProgram(int p) {
                base.onLegacyUseProgram(p);
            }

            @Override
            public void onLegacyBindVao(int v) {
                base.onLegacyBindVao(v);
            }

            @Override
            public void onLegacyDeleteVao(int v) {
                base.onLegacyDeleteVao(v);
            }

            @Override
            public void onLegacyBindBuffer(int t, int b) {
                base.onLegacyBindBuffer(t, b);
            }

            @Override
            public void onLegacyDeleteBuffer(int b) {
                base.onLegacyDeleteBuffer(b);
            }

            @Override
            public void onLegacyActiveTexture(int u) {
                base.onLegacyActiveTexture(u);
            }

            @Override
            public void onLegacyBindTexture2d(int t) {
                base.onLegacyBindTexture2d(t);
            }

            @Override
            public void onLegacyBindTexture2dUnit(int u, int t) {
                base.onLegacyBindTexture2dUnit(u, t);
            }

            @Override
            public void onLegacyDeleteTexture2d(int t) {
                base.onLegacyDeleteTexture2d(t);
            }

            @Override
            public void onLegacyBlendFunc(int s, int d) {
                base.onLegacyBlendFunc(s, d);
            }

            @Override
            public void onLegacyBlendFuncSeparate(int sr, int dr, int sa, int da) {
                base.onLegacyBlendFuncSeparate(sr, dr, sa, da);
            }

            @Override
            public void onLegacyBlendEquation(int m) {
                base.onLegacyBlendEquation(m);
            }

            @Override
            public void onLegacyBlendEquationSeparate(int mr, int ma) {
                base.onLegacyBlendEquationSeparate(mr, ma);
            }

            @Override
            public void onLegacyEnable(int c) {
                base.onLegacyEnable(c);
            }

            @Override
            public void onLegacyDisable(int c) {
                base.onLegacyDisable(c);
            }

            @Override
            public void onLegacyTexture2dEnabled(int u, boolean e) {
                base.onLegacyTexture2dEnabled(u, e);
            }

            @Override
            public void invalidateLegacyTexture2dEnable(int u) {
                base.invalidateLegacyTexture2dEnable(u);
            }

            @Override
            public void onLegacyAlphaFunc(int f, float r) {
                base.onLegacyAlphaFunc(f, r);
            }

            @Override
            public void onLegacyStencilFunc(int func, int ref, int readMask) {
                stencilNotifications[0]++;
                base.onLegacyStencilFunc(func, ref, readMask);
            }

            @Override
            public void onLegacyStencilOp(int fail, int depthFail, int depthPass) {
                stencilNotifications[0]++;
                base.onLegacyStencilOp(fail, depthFail, depthPass);
            }

            @Override
            public void onLegacyStencilMask(int writeMask) {
                stencilNotifications[0]++;
                base.onLegacyStencilMask(writeMask);
            }

            @Override
            public void onLegacyStencilFuncSeparate(int face, int func, int ref, int readMask) {
                stencilNotifications[0]++;
                base.onLegacyStencilFuncSeparate(face, func, ref, readMask);
            }

            @Override
            public void onLegacyStencilOpSeparate(int face, int fail, int depthFail, int depthPass) {
                stencilNotifications[0]++;
                base.onLegacyStencilOpSeparate(face, fail, depthFail, depthPass);
            }

            @Override
            public void onLegacyStencilMaskSeparate(int face, int writeMask) {
                stencilNotifications[0]++;
                base.onLegacyStencilMaskSeparate(face, writeMask);
            }

            @Override
            public void onLegacyColorMask(boolean r, boolean g, boolean b, boolean a) {
                base.onLegacyColorMask(r, g, b, a);
            }

            @Override
            public void onLegacyTexEnv(int t, int p, int v) {
                base.onLegacyTexEnv(t, p, v);
            }

            @Override
            public void onLegacyMatrixMode(int m) {
                base.onLegacyMatrixMode(m);
            }

            @Override
            public void invalidateLegacyTexture2dUnit(int u) {
                base.invalidateLegacyTexture2dUnit(u);
            }

            @Override
            public void invalidateLegacyNonZeroTexture2dUnits() {
                base.invalidateLegacyNonZeroTexture2dUnits();
            }

            @Override
            public void invalidateLegacyProgram() {
                base.invalidateLegacyProgram();
            }

            @Override
            public void invalidateLegacyActiveTextureUnit() {
                base.invalidateLegacyActiveTextureUnit();
            }

            @Override
            public void invalidateLegacyBlendFunc() {
                base.invalidateLegacyBlendFunc();
            }

            @Override
            public void invalidateLegacyBlendEquation() {
                base.invalidateLegacyBlendEquation();
            }

            @Override
            public void invalidateLegacyColorMask() {
                base.invalidateLegacyColorMask();
            }

            @Override
            public void invalidateLegacyCapability(int c) {
                base.invalidateLegacyCapability(c);
            }

            @Override
            public void invalidateLegacyAlphaFunc() {
                base.invalidateLegacyAlphaFunc();
            }

            @Override
            public void invalidateLegacyStencilParams() {
                stencilInvalidated[0] = true;
                base.invalidateLegacyStencilParams();
            }

            @Override
            public void invalidateLegacyUnknown() {
                base.invalidateLegacyUnknown();
            }

            @Override
            public void onContextRecreated() {
                base.onContextRecreated();
            }

            @Override
            public int legacyProgram() {
                return base.legacyProgram();
            }

            @Override
            public int legacyVao() {
                return base.legacyVao();
            }

            @Override
            public int legacyVao0ArrayBuffer() {
                return base.legacyVao0ArrayBuffer();
            }

            @Override
            public int legacyVao0ElementArrayBuffer() {
                return base.legacyVao0ElementArrayBuffer();
            }

            @Override
            public int legacyActiveTextureUnit() {
                return base.legacyActiveTextureUnit();
            }

            @Override
            public int legacyBoundTexture2d(int u) {
                return base.legacyBoundTexture2d(u);
            }

            @Override
            public boolean isLegacyTexture2dKnown(int u) {
                return base.isLegacyTexture2dKnown(u);
            }

            @Override
            public boolean isLegacyTexture2dEnabled(int u) {
                return base.isLegacyTexture2dEnabled(u);
            }

            @Override
            public boolean isLegacyTexture2dEnableKnown(int u) {
                return base.isLegacyTexture2dEnableKnown(u);
            }

            @Override
            public github.kasuminova.flare2d.state.BlendMode legacyBlendMode() {
                return base.legacyBlendMode();
            }

            @Override
            public boolean isLegacyAlphaTestEnabled() {
                return base.isLegacyAlphaTestEnabled();
            }

            @Override
            public int legacyAlphaFunc() {
                return base.legacyAlphaFunc();
            }

            @Override
            public float legacyAlphaRef() {
                return base.legacyAlphaRef();
            }

            @Override
            public boolean isLegacyStencilEnabled() {
                return base.isLegacyStencilEnabled();
            }

            @Override
            public boolean isLegacyFogEnabled() {
                return base.isLegacyFogEnabled();
            }

            @Override
            public boolean isLegacyTexEnvDefault() {
                return base.isLegacyTexEnvDefault();
            }

            @Override
            public int legacyMatrixMode() {
                return base.legacyMatrixMode();
            }

        };
        final RenderExecutionState stencilState = new RenderExecutionState(spyTracker);
        stencilState.onPushAttrib(GL11.GL_COLOR_BUFFER_BIT);
        stencilState.onPopAttrib();
        assertFalse(stencilInvalidated[0]);

        stencilState.onPushAttrib(GL11.GL_STENCIL_BUFFER_BIT);
        stencilState.onPopAttrib();
        assertTrue(stencilInvalidated[0]);

        // 直接执行或通过显示列表重放 glStencilFunc/Op/Mask 均须触发模板基线失效。
        stencilInvalidated[0] = false;
        stencilState.onStencilParamsUnknown();
        assertTrue(stencilInvalidated[0]);

        stencilInvalidated[0] = false;
        stencilState.onNewList(42, GL11.GL_COMPILE);
        stencilState.onStencilParamsUnknown();
        stencilState.onEndList();
        assertFalse(stencilInvalidated[0]);
        stencilState.onCallList(42);
        assertTrue(stencilInvalidated[0]);

        // 显示列表 GL_COMPILE 期间不改当前状态，仅记录副作用；若由 GL_STENCIL_BUFFER_BIT 保护则不泄露副作用。
        final int before = stencilNotifications[0];
        stencilInvalidated[0] = false;
        stencilState.onNewList(43, GL11.GL_COMPILE);
        stencilState.onStencilFunc(GL11.GL_NEVER, 0, 0);
        stencilState.onStencilMask(0);
        stencilState.onEndList();
        assertEquals(before, stencilNotifications[0]);
        assertTrue((stencilState.displayListSideEffects(43) & RenderExecutionState.SIDE_STENCIL_PARAMS) != 0);
        stencilState.onCallList(43);
        assertTrue(stencilInvalidated[0]);

        stencilInvalidated[0] = false;
        stencilState.onNewList(44, GL11.GL_COMPILE);
        stencilState.onPushAttrib(GL11.GL_STENCIL_BUFFER_BIT);
        stencilState.onStencilFunc(GL11.GL_NEVER, 0, 0);
        stencilState.onStencilOp(GL11.GL_ZERO, GL11.GL_ZERO, GL11.GL_ZERO);
        stencilState.onPopAttrib();
        stencilState.onEndList();
        assertEquals(0, stencilState.displayListSideEffects(44) & RenderExecutionState.SIDE_STENCIL_PARAMS);
        stencilState.onCallList(44);
        assertFalse(stencilInvalidated[0]);

        // GL_COMPILE_AND_EXECUTE 既立即更新当前跟踪状态，又在列表内记录副作用供后续回放。
        final int beforeCompileExec = stencilNotifications[0];
        stencilInvalidated[0] = false;
        stencilState.onNewList(45, GL11.GL_COMPILE_AND_EXECUTE);
        stencilState.onStencilFunc(GL11.GL_EQUAL, 1, 0xFF);
        stencilState.onEndList();
        assertEquals(beforeCompileExec + 1, stencilNotifications[0]);
        assertTrue((stencilState.displayListSideEffects(45) & RenderExecutionState.SIDE_STENCIL_PARAMS) != 0);
        stencilState.onCallList(45);
        assertTrue(stencilInvalidated[0]);
    }

    @Test
    void tracksScissorEnableAndClearStencilAcrossEnableDisableAttribAndDisplayList() {
        final RenderExecutionState state = new RenderExecutionState();
        assertFalse(state.stateTracker().isLegacyScissorEnabledKnown());
        assertFalse(state.stateTracker().isLegacyClearStencilKnown());

        state.onContextRecreated();
        assertTrue(state.stateTracker().isLegacyScissorEnabledKnown());
        assertTrue(state.stateTracker().isLegacyClearStencilKnown());
        assertEquals(0, state.stateTracker().legacyClearStencil());
        assertFalse(state.stateTracker().isLegacyScissorEnabled());

        state.onEnable(GL11.GL_SCISSOR_TEST);
        assertTrue(state.stateTracker().isLegacyScissorEnabled());
        state.onDisable(GL11.GL_SCISSOR_TEST);
        assertFalse(state.stateTracker().isLegacyScissorEnabled());

        state.onClearStencil(7);
        assertEquals(7, state.stateTracker().legacyClearStencil());

        // GL_SCISSOR_BIT 与 GL_STENCIL_BUFFER_BIT 精确保存并还原 scissor 启用态与 clearStencil。
        state.onPushAttrib(GL11.GL_SCISSOR_BIT);
        state.onEnable(GL11.GL_SCISSOR_TEST);
        state.onPopAttrib();
        assertTrue(state.stateTracker().isLegacyScissorEnabledKnown());
        assertFalse(state.stateTracker().isLegacyScissorEnabled());
        state.onPushAttrib(GL11.GL_STENCIL_BUFFER_BIT);
        state.onClearStencil(11);
        state.onPopAttrib();
        assertTrue(state.stateTracker().isLegacyClearStencilKnown());
        assertEquals(7, state.stateTracker().legacyClearStencil());
        // 压栈前 clearStencil 未知时，出栈后仍应保持未知。
        state.stateTracker().invalidateLegacyClearStencil();
        state.onPushAttrib(GL11.GL_STENCIL_BUFFER_BIT);
        state.onClearStencil(9);
        state.onPopAttrib();
        assertFalse(state.stateTracker().isLegacyClearStencilKnown());

        // 显示列表编译只登记副作用，回放后使对应项失效，且 SIDE_CLEAR_STENCIL 不误伤模板参数 epoch。
        state.onNewList(50, GL11.GL_COMPILE);
        state.onEnable(GL11.GL_SCISSOR_TEST);
        state.onClearStencil(3);
        state.onEndList();
        assertTrue((state.displayListSideEffects(50) & RenderExecutionState.SIDE_SCISSOR_ENABLE) != 0);
        assertTrue((state.displayListSideEffects(50) & RenderExecutionState.SIDE_CLEAR_STENCIL) != 0);
        assertEquals(0, state.displayListSideEffects(50) & RenderExecutionState.SIDE_STENCIL_PARAMS);
        assertTrue(state.stateTracker().isLegacyScissorEnabledKnown());
        assertFalse(state.stateTracker().isLegacyScissorEnabled());
        assertFalse(state.stateTracker().isLegacyClearStencilKnown());
        state.onClearStencil(7);
        assertEquals(7, state.stateTracker().legacyClearStencil());
        assertFalse(state.stateTracker().isLegacyScissorEnabled());
        final long stencilEpochBeforeCall = state.stateTracker().legacyStencilTouchedEpoch();
        state.onCallList(50);
        assertFalse(state.stateTracker().isLegacyScissorEnabledKnown());
        assertFalse(state.stateTracker().isLegacyClearStencilKnown());
        assertEquals(stencilEpochBeforeCall, state.stateTracker().legacyStencilTouchedEpoch());

        // 未知外部状态与上下文重建。
        state.onUnknownExternalState();
        assertFalse(state.stateTracker().isLegacyScissorEnabledKnown());
        assertFalse(state.stateTracker().isLegacyClearStencilKnown());
        state.onContextRecreated();
        assertTrue(state.stateTracker().isLegacyScissorEnabledKnown());
        assertTrue(state.stateTracker().isLegacyClearStencilKnown());
        assertFalse(state.stateTracker().isLegacyScissorEnabled());
        assertEquals(0, state.stateTracker().legacyClearStencil());
    }

}
