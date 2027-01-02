package github.kasuminova.flare2d.bridge.opengl.sprite;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.bridge.opengl.state.RenderExecutionState;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlStateTracker;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpriteBatchPlannerTest {

    @Test
    void instancedPlannerReusesSlotsAndFlushesWhenFull() {
        SpriteBatchPlanner planner = new SpriteBatchPlanner(16, 1000, 1000);
        SpriteBatchPlanner.PlanResult res = new SpriteBatchPlanner.PlanResult();

        for (int tex = 1; tex <= 16; tex++) {
            planner.plan(SpriteBatchPlanner.Mode.INSTANCED, true, false, tex,
                    GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, res);
            assertFalse(res.flushBefore);
            int slot = planner.accept(SpriteBatchPlanner.Mode.INSTANCED, true, tex,
                    GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            assertEquals(tex - 1, slot);
        }
        assertEquals(16, planner.slotCount());

        planner.plan(SpriteBatchPlanner.Mode.INSTANCED, true, false, 7,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, res);
        assertFalse(res.flushBefore);
        assertEquals(6, res.textureSlot);
        assertEquals(6, planner.accept(SpriteBatchPlanner.Mode.INSTANCED, true, 7,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA));
        assertEquals(7, planner.lastBoundTexture());

        planner.plan(SpriteBatchPlanner.Mode.INSTANCED, true, false, 17,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, res);
        assertTrue(res.flushBefore);
    }

    @Test
    void blendBindTextureModeClampAndSlotTighteningTriggerFlush() {
        SpriteBatchPlanner planner = new SpriteBatchPlanner(16, 1000, 1000);
        SpriteBatchPlanner.PlanResult res = new SpriteBatchPlanner.PlanResult();

        planner.accept(SpriteBatchPlanner.Mode.INSTANCED, true, 10, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

        planner.plan(SpriteBatchPlanner.Mode.INSTANCED, true, false, 10, GL11.GL_SRC_ALPHA, GL11.GL_ONE, res);
        assertTrue(res.flushBefore);

        planner.plan(SpriteBatchPlanner.Mode.INSTANCED, false, false, 0,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, res);
        assertTrue(res.flushBefore);

        planner.plan(SpriteBatchPlanner.Mode.INSTANCED, true, true, 10,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, res);
        assertTrue(res.flushBefore);
        assertTrue(res.isolatedClamp);

        // 动态收紧允许槽位上限为 1 时，第 2 种纹理立即触发 flush。
        planner.plan(SpriteBatchPlanner.Mode.INSTANCED, 1, true, false, 11,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, res);
        assertTrue(res.flushBefore);

        planner.plan(SpriteBatchPlanner.Mode.VBO, true, false, 10,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, res);
        assertTrue(res.flushBefore);

        planner.resetBatch();
        planner.accept(SpriteBatchPlanner.Mode.VBO, true, 10, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        planner.plan(SpriteBatchPlanner.Mode.VBO, true, false, 11,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, res);
        assertTrue(res.flushBefore);
    }

    @Test
    void executionStateTracksMultiUnitTexturesPerVaoEboAndAttribStack() {
        RenderExecutionState state = new RenderExecutionState();
        assertTrue(state.canFold2dMatrix());
        assertTrue(state.canUseInstancedShader());
        assertEquals(16, state.availableTextureSlots(16));

        // 追踪多个纹理单元的 2D 绑定
        state.onActiveTexture(GL13.GL_TEXTURE1);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 101);
        state.onActiveTexture(GL13.GL_TEXTURE2);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 202);
        state.onActiveTexture(GL13.GL_TEXTURE0);
        assertEquals(101, state.boundTex2d(1));
        assertEquals(202, state.boundTex2d(2));
        assertEquals(16, state.availableTextureSlots(16));

        // glBindTextureUnit 绑定非 0 纹理到单元 2 时收紧可用槽位至 2，解绑回 0 后恢复 16
        state.onBindTextureUnit(2, 303);
        assertEquals(2, state.availableTextureSlots(16));
        state.onBindTextures(2, 1, IntBuffer.wrap(new int[] {0}));
        assertEquals(16, state.availableTextureSlots(16));

        // 仅在 VAO 0 上追踪 EBO 绑定，具名 VAO 绑定 EBO 不污染 VAO 0 簿记
        state.onBindElementArrayBuffer(77);
        assertEquals(77, state.vao0ElementArrayBufferBinding());
        state.onBindVertexArray(9);
        state.onBindElementArrayBuffer(88);
        assertEquals(77, state.vao0ElementArrayBufferBinding());
        state.onBindVertexArray(0);
        assertEquals(77, state.vao0ElementArrayBufferBinding());

        // 自定义 Shader 禁止矩阵折叠与实例化着色器
        state.onUseProgram(5);
        assertFalse(state.canFold2dMatrix());
        assertFalse(state.canUseInstancedShader());
        state.onUseProgram(0);
        assertTrue(state.canFold2dMatrix());
        assertTrue(state.canUseInstancedShader());

        // pushAttrib / popAttrib 恢复 alphaTest、fog、texEnv、activeTexture 以及多纹理单元绑定与已知标记
        state.onPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT | GL11.GL_TRANSFORM_BIT);
        state.onEnable(GL11.GL_ALPHA_TEST);
        state.onEnable(GL11.GL_FOG);
        state.onTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_REPLACE);
        state.onActiveTexture(GL13.GL_TEXTURE1);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 999);
        state.onMatrixMode(GL11.GL_PROJECTION);
        assertFalse(state.canFold2dMatrix());
        assertFalse(state.canUseInstancedShader());

        state.onPopAttrib();
        assertTrue(state.canFold2dMatrix());
        assertTrue(state.canUseInstancedShader());
        assertEquals(101, state.boundTex2d(1));
        assertEquals(16, state.availableTextureSlots(16));

        // 纹理矩阵压栈修改后弹栈恢复单位矩阵
        state.onMatrixMode(GL11.GL_TEXTURE);
        state.onPushMatrix();
        state.onMatrixModified();
        assertFalse(state.canUseInstancedShader());
        state.onPopMatrix();
        state.onMatrixMode(GL11.GL_MODELVIEW);
        assertTrue(state.canUseInstancedShader());

        // 外部未知状态隔离矩阵折叠与实例化着色器，仅恢复基础状态只恢复矩阵折叠，补齐全部门禁后重新允许实例化着色器
        state.onUnknownExternalState();
        assertFalse(state.canUseInstancedShader());
        assertFalse(state.canFold2dMatrix());
        state.onUseProgram(0);
        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
        state.onMatrixMode(GL11.GL_TEXTURE);
        state.onMatrixLoadIdentity();
        state.onMatrixMode(GL11.GL_MODELVIEW);
        assertTrue(state.canFold2dMatrix());
        assertFalse(state.canUseInstancedShader());

        for (int i = 0; i < 6; i++) {
            state.onDisable(GL11.GL_CLIP_PLANE0 + i);
        }
        state.onPolygonMode(GL11.GL_FRONT_AND_BACK, GL11.GL_FILL);
        for (int unit = 0; unit < RenderExecutionState.MAX_TRACKED_TEX_UNITS; unit++) {
            state.onActiveTexture(GL13.GL_TEXTURE0 + unit);
            state.onTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
            state.onDisable(GL11.GL_TEXTURE_GEN_S);
            state.onDisable(GL11.GL_TEXTURE_GEN_T);
            state.onDisable(GL11.GL_TEXTURE_GEN_R);
            state.onDisable(GL11.GL_TEXTURE_GEN_Q);
            if (unit > 0) {
                state.onDisable(GL11.GL_TEXTURE_2D);
            }
        }
        state.onActiveTexture(GL13.GL_TEXTURE0);
        assertTrue(state.canUseInstancedShader());
    }

    @Test
    void displayListSideEffectTrackingPreservesCleanListsAndIsolatesCompileMode() {
        RenderExecutionState state = new RenderExecutionState();

        // 1. 纯几何与对称 pushAttrib/popAttrib 列表（GL_COMPILE）：零副作用，且编译期不污染当前态
        state.onNewList(10, GL11.GL_COMPILE);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 50);
        state.onPushAttrib(GL11.GL_TEXTURE_BIT | GL11.GL_ENABLE_BIT);
        state.onTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_REPLACE);
        state.onActiveTexture(GL13.GL_TEXTURE1);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 51);
        state.onEnable(GL11.GL_ALPHA_TEST);
        state.onPopAttrib();
        state.onEndList();
        assertEquals(0, state.displayListSideEffects(10));
        assertTrue(state.canUseInstancedShader());
        assertEquals(16, state.availableTextureSlots(16));

        state.onCallList(10);
        assertTrue(state.canUseInstancedShader());
        assertEquals(16, state.availableTextureSlots(16));

        // 1b. 顶层显式开启后又关闭 ALPHA_TEST / 修改后恢复 GL_MODULATE 的列表：净副作用为 0
        state.onNewList(15, GL11.GL_COMPILE);
        state.onEnable(GL11.GL_ALPHA_TEST);
        state.onTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_REPLACE);
        state.onDisable(GL11.GL_ALPHA_TEST);
        state.onTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
        state.onEndList();
        assertEquals(0, state.displayListSideEffects(15));
        state.onCallList(15);
        assertTrue(state.canUseInstancedShader());

        // 2. 含未包裹 glTexEnv 修改的列表（GL_COMPILE）：编译期不污染实时状态，调用时仅失效 texEnvDefault
        state.onNewList(11, GL11.GL_COMPILE);
        state.onTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_REPLACE);
        state.onEndList();
        assertEquals(RenderExecutionState.SIDE_TEX_ENV, state.displayListSideEffects(11));
        assertTrue(state.isTexEnvDefault());
        assertTrue(state.canUseInstancedShader());

        state.onCallList(11);
        assertFalse(state.isTexEnvDefault());
        assertTrue(state.isTextureMatrixIdentity());
        assertEquals(16, state.availableTextureSlots(16));
        assertFalse(state.canUseInstancedShader());
        state.onTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
        assertTrue(state.canUseInstancedShader());

        // 3. 含 GL_TEXTURE 矩阵修改的列表（GL_COMPILE）：编译期不影响实时 matrixMode/textureMatrixIdentity，调用时仅失效纹理矩阵
        state.onNewList(12, GL11.GL_COMPILE);
        state.onMatrixMode(GL11.GL_TEXTURE);
        state.onMatrixModified();
        state.onMatrixMode(GL11.GL_MODELVIEW);
        state.onEndList();
        assertEquals(RenderExecutionState.SIDE_TEX_MATRIX, state.displayListSideEffects(12));
        assertTrue(state.isTextureMatrixIdentity());
        assertEquals(GL11.GL_MODELVIEW, state.matrixMode());

        state.onCallList(12);
        assertFalse(state.isTextureMatrixIdentity());
        assertTrue(state.isTexEnvDefault());
        assertTrue(state.canFold2dMatrix());
        assertFalse(state.canUseInstancedShader());
        state.onMatrixMode(GL11.GL_TEXTURE);
        state.onMatrixLoadIdentity();
        state.onMatrixMode(GL11.GL_MODELVIEW);
        assertTrue(state.canUseInstancedShader());

        // 4. 嵌套调用子列表 11 合并副作用；glListBase + glCallLists 正确定位列表 ID
        state.onNewList(13, GL11.GL_COMPILE);
        state.onCallList(11);
        state.onEndList();
        assertEquals(RenderExecutionState.SIDE_TEX_ENV, state.displayListSideEffects(13));

        state.onListBase(10);
        state.onCallLists(ByteBuffer.wrap(new byte[] {0})); // 10 + 0 = 10（洁净列表）
        assertTrue(state.canUseInstancedShader());
        state.onCallLists(ByteBuffer.wrap(new byte[] {3})); // 10 + 3 = 13（含 SIDE_TEX_ENV）
        assertFalse(state.isTexEnvDefault());
        state.onTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
        assertTrue(state.canUseInstancedShader());

        // 5. GL_COMPILE_AND_EXECUTE 同步更新实时态并记录副作用
        state.onNewList(14, GL11.GL_COMPILE_AND_EXECUTE);
        state.onEnable(GL11.GL_FOG);
        state.onEndList();
        assertTrue(state.isFogEnabled());
        assertEquals(RenderExecutionState.SIDE_FOG, state.displayListSideEffects(14));
        state.onDisable(GL11.GL_FOG);
        assertTrue(state.canUseInstancedShader());
        state.onCallList(14);
        assertTrue(state.isFogEnabled());
        state.onDisable(GL11.GL_FOG);
        assertTrue(state.canUseInstancedShader());

        // 6. OpenGL 规范：list == 0、已删除列表与未定义列表调用均为 no-op，不得毒化状态
        state.onDeleteLists(10, 2);
        assertEquals(0, state.displayListSideEffects(10));
        assertEquals(0, state.displayListSideEffects(0));
        state.onCallList(0);
        state.onCallList(10);
        state.onCallList(999);
        assertTrue(state.canUseInstancedShader());
        assertEquals(16, state.availableTextureSlots(16));

        // 7. 列表仅遗留 matrixMode 变更：只标记 SIDE_MATRIX_MODE，不牵连 texEnvDefault / textureMatrixIdentity
        state.onNewList(20, GL11.GL_COMPILE);
        state.onMatrixMode(GL11.GL_PROJECTION);
        state.onEndList();
        assertEquals(RenderExecutionState.SIDE_MATRIX_MODE, state.displayListSideEffects(20));
        state.onCallList(20);
        assertTrue(state.isMatrixModeUnknown());
        assertTrue(state.isTexEnvDefault());
        assertTrue(state.isTextureMatrixIdentity());
        assertFalse(state.canFold2dMatrix());
        assertFalse(state.canUseInstancedShader());
        state.onMatrixMode(GL11.GL_MODELVIEW);
        assertTrue(state.canFold2dMatrix());
        assertTrue(state.canUseInstancedShader());

        // 8. 列表仅遗留 activeTextureUnit 变更：只标记 SIDE_ACTIVE_TEX_UNIT + SIDE_NON_ZERO_TEX_UNIT，不牵连 texEnv / texMatrix
        state.onNewList(21, GL11.GL_COMPILE);
        state.onActiveTexture(GL13.GL_TEXTURE2);
        state.onEndList();
        assertEquals(RenderExecutionState.SIDE_NON_ZERO_TEX_UNIT | RenderExecutionState.SIDE_ACTIVE_TEX_UNIT,
                state.displayListSideEffects(21));
        state.onCallList(21);
        assertTrue(state.isTexEnvDefault());
        assertTrue(state.isTextureMatrixIdentity());
        assertTrue(state.canFold2dMatrix());
        assertFalse(state.canUseInstancedShader());
        state.onActiveTexture(GL13.GL_TEXTURE0);
        assertTrue(state.canUseInstancedShader());
    }

    @Test
    void stackOverflowAndUnderflowFollowOpenGlNoOpSemantics() {
        RenderExecutionState state = new RenderExecutionState();
        state.configureStackLimits(10, 16);

        // 纹理矩阵栈超过上限（10 层即 9 次有效 push）后继续 push 为 no-op，正常 pop 与额外下溢 pop 保持单位矩阵
        state.onMatrixMode(GL11.GL_TEXTURE);
        for (int i = 0; i < 40; i++) {
            state.onPushMatrix();
        }
        state.onMatrixModified();
        assertFalse(state.isTextureMatrixIdentity());
        for (int i = 0; i < 12; i++) {
            state.onPopMatrix();
        }
        state.onMatrixMode(GL11.GL_MODELVIEW);
        assertTrue(state.isTextureMatrixIdentity());
        assertTrue(state.isTexEnvDefault());
        assertTrue(state.canUseInstancedShader());

        // 属性栈超过上限（16 层）后继续 push 为 no-op，弹出及下溢 pop 均不毒化 texEnv / textureMatrix
        for (int i = 0; i < 25; i++) {
            state.onPushAttrib(GL11.GL_TEXTURE_BIT | GL11.GL_ENABLE_BIT);
        }
        state.onEnable(GL11.GL_ALPHA_TEST);
        state.onTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_REPLACE);
        assertFalse(state.canUseInstancedShader());
        for (int i = 0; i < 20; i++) {
            state.onPopAttrib();
        }
        assertFalse(state.isAlphaTestEnabled());
        assertTrue(state.isTexEnvDefault());
        assertTrue(state.isTextureMatrixIdentity());
        assertTrue(state.canUseInstancedShader());
        assertEquals(16, state.availableTextureSlots(16));
    }

    @Test
    void knownTextureTypesPreserveMultiUnitSlotsAcrossBindTexturesAndBindTextureUnit() {
        RenderExecutionState state = new RenderExecutionState();

        // 预先登记 2D 纹理（glBindTexture 与 glCreateTextures）及非 2D 纹理（GL_TEXTURE_BUFFER）
        state.onBindTexture(GL11.GL_TEXTURE_2D, 101);
        state.onCreateTexture(GL11.GL_TEXTURE_2D, 102);
        final int glTextureBuffer = 0x8C2A;
        state.onBindTexture(glTextureBuffer, 201);
        state.onCreateTexture(glTextureBuffer, 202);

        // unit 1 绑定已知 2D 纹理 101，unit 2 绑定已知 2D 纹理 102：更新绑定且保持全部 16 槽位可用
        state.onBindTextures(1, 2, IntBuffer.wrap(new int[] {101, 102}));
        assertEquals(101, state.boundTex2d(1));
        assertEquals(102, state.boundTex2d(2));
        assertEquals(16, state.availableTextureSlots(16));

        // unit 1/2 经 glBindTextureUnit / glBindTextures 绑定已知非 2D 纹理：不影响该单元 2D 绑定且保持 16 槽位
        state.onBindTextureUnit(1, 201);
        state.onBindTextures(2, 1, IntBuffer.wrap(new int[] {202}));
        assertEquals(101, state.boundTex2d(1));
        assertEquals(102, state.boundTex2d(2));
        assertEquals(16, state.availableTextureSlots(16));

        // 删除 102 后其 ID 复用为未登记纹理：绑定到 unit 2 时保守标为未知，收紧槽位到 2
        state.onDeleteTexture(102);
        assertEquals(0, state.boundTex2d(2));
        state.onBindTextureUnit(2, 102);
        assertEquals(2, state.availableTextureSlots(16));

        // 重新登记为 2D 纹理或解绑 0 后恢复全部 16 槽位
        state.onBindTextureUnit(2, 0);
        assertEquals(16, state.availableTextureSlots(16));
    }

    @Test
    void deferredSmallBatchSelectionAndFlushReasonClassification() {
        // 未进入 Instanced 会话且单纹理小批（count < 3）时降级小批 VBO；已在 Instanced 会话或多纹理时不降级
        assertTrue(ModernSpriteBackend.shouldDowngradeToSmallBatchVbo(
                SpriteBatchPlanner.Mode.INSTANCED, false, 1, 1, 3, true));
        assertTrue(ModernSpriteBackend.shouldDowngradeToSmallBatchVbo(
                SpriteBatchPlanner.Mode.INSTANCED, false, 1, 2, 3, true));
        assertFalse(ModernSpriteBackend.shouldDowngradeToSmallBatchVbo(
                SpriteBatchPlanner.Mode.INSTANCED, false, 1, 3, 3, true));
        assertFalse(ModernSpriteBackend.shouldDowngradeToSmallBatchVbo(
                SpriteBatchPlanner.Mode.INSTANCED, true, 1, 1, 3, true));
        assertFalse(ModernSpriteBackend.shouldDowngradeToSmallBatchVbo(
                SpriteBatchPlanner.Mode.INSTANCED, false, 2, 2, 3, true));
        assertFalse(ModernSpriteBackend.shouldDowngradeToSmallBatchVbo(
                SpriteBatchPlanner.Mode.INSTANCED, false, 1, 1, 1, true));
        assertFalse(ModernSpriteBackend.shouldDowngradeToSmallBatchVbo(
                SpriteBatchPlanner.Mode.INSTANCED, false, 1, 1, 3, false));
        assertFalse(ModernSpriteBackend.shouldDowngradeToSmallBatchVbo(
                SpriteBatchPlanner.Mode.VBO, false, 1, 1, 3, true));

        // 验证 SpriteBatchPlanner 各类拆批原因精确归类
        SpriteBatchPlanner planner = new SpriteBatchPlanner(2, 2, 2);
        SpriteBatchPlanner.PlanResult res = new SpriteBatchPlanner.PlanResult();

        planner.accept(SpriteBatchPlanner.Mode.INSTANCED, true, 10, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        planner.plan(SpriteBatchPlanner.Mode.INSTANCED, true, false, 10, GL11.GL_SRC_ALPHA, GL11.GL_ONE, res);
        assertEquals(SpriteBatchPlanner.FlushReason.BLEND_CHANGE, res.flushReason);

        planner.plan(SpriteBatchPlanner.Mode.INSTANCED, false, false, 0, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, res);
        assertEquals(SpriteBatchPlanner.FlushReason.BIND_TEX_CHANGE, res.flushReason);

        planner.plan(SpriteBatchPlanner.Mode.INSTANCED, true, true, 10, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, res);
        assertEquals(SpriteBatchPlanner.FlushReason.CLAMP, res.flushReason);

        planner.plan(SpriteBatchPlanner.Mode.VBO, true, false, 10, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, res);
        assertEquals(SpriteBatchPlanner.FlushReason.MODE_SWITCH, res.flushReason);

        planner.accept(SpriteBatchPlanner.Mode.INSTANCED, true, 11, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        planner.plan(SpriteBatchPlanner.Mode.INSTANCED, true, false, 10, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, res);
        assertEquals(SpriteBatchPlanner.FlushReason.BATCH_FULL, res.flushReason);

        SpriteBatchPlanner slotPlanner = new SpriteBatchPlanner(2, 100, 100);
        slotPlanner.accept(SpriteBatchPlanner.Mode.INSTANCED, true, 10, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        slotPlanner.accept(SpriteBatchPlanner.Mode.INSTANCED, true, 11, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        slotPlanner.plan(SpriteBatchPlanner.Mode.INSTANCED, true, false, 12, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, res);
        assertEquals(SpriteBatchPlanner.FlushReason.SLOT_FULL, res.flushReason);
    }

    @Test
    void executionStateSynchronizesBlendAttribStackAndDisplayListsToFlareStateTracker() {
        final GlStateTracker tracker = GlStateTracker.create(GlBackend.lwjgl3());
        final RenderExecutionState state = new RenderExecutionState(tracker);

        state.onUseProgram(7);
        state.onBindVertexArray(3);
        state.onBindElementArrayBuffer(99);
        assertEquals(7, tracker.legacyProgram());
        assertEquals(3, tracker.legacyVao());
        assertEquals(0, tracker.legacyVao0ElementArrayBuffer());

        state.onBindVertexArray(0);
        state.onBindElementArrayBuffer(44);
        assertEquals(44, tracker.legacyVao0ElementArrayBuffer());

        state.onEnable(GL11.GL_BLEND);
        state.onBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ZERO);
        state.onBlendEquationSeparate(GL14.GL_FUNC_REVERSE_SUBTRACT, GL14.GL_FUNC_ADD);
        state.onEnable(GL11.GL_STENCIL_TEST);
        final BlendMode expectedBlend = new BlendMode(
                true,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ZERO,
                GL14.GL_FUNC_REVERSE_SUBTRACT, GL14.GL_FUNC_ADD);
        assertEquals(expectedBlend, tracker.legacyBlendMode());
        assertTrue(tracker.isLegacyStencilEnabled());

        // 显示列表 GL_COMPILE 期间不得污染实时跟踪器，执行 glCallList 后才按副作用更新。
        state.onNewList(5, GL11.GL_COMPILE);
        state.onActiveTexture(GL13.GL_TEXTURE2);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 502);
        state.onBlendFunc(GL11.GL_ONE, GL11.GL_ONE);
        state.onEndList();
        assertEquals(GL13.GL_TEXTURE0, tracker.legacyActiveTextureUnit());
        assertEquals(16, tracker.availableTextureSlots(16));
        assertEquals(expectedBlend, tracker.legacyBlendMode());

        // pushAttrib / popAttrib 精确还原混合、模板与多纹理单元绑定到跟踪器。
        state.onPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_TEXTURE_BIT | GL11.GL_STENCIL_BUFFER_BIT);
        state.onDisable(GL11.GL_BLEND);
        state.onBlendFunc(GL11.GL_ONE, GL11.GL_ZERO);
        state.onBlendEquation(GL14.GL_FUNC_ADD);
        state.onDisable(GL11.GL_STENCIL_TEST);
        state.onActiveTexture(GL13.GL_TEXTURE1);
        state.onBindTexture(GL11.GL_TEXTURE_2D, 801);
        assertEquals(801, tracker.legacyBoundTexture2d(1));
        assertFalse(tracker.legacyBlendMode().enabled());

        state.onPopAttrib();
        assertEquals(expectedBlend, tracker.legacyBlendMode());
        assertTrue(tracker.isLegacyStencilEnabled());
        assertEquals(GL13.GL_TEXTURE0, tracker.legacyActiveTextureUnit());
        assertEquals(0, tracker.legacyBoundTexture2d(1));

        // 未登记的 DSA 纹理绑定仅收紧对应槽位，不误伤更低槽位。
        state.onBindTextureUnit(3, 999);
        assertEquals(3, tracker.availableTextureSlots(16));
        state.onBindTextureUnit(3, 0);
        assertEquals(16, tracker.availableTextureSlots(16));

        // 删除已绑定纹理、VAO、缓冲时同步归零。
        state.onBindTexture(GL11.GL_TEXTURE_2D, 333);
        assertEquals(333, tracker.legacyBoundTexture2d(0));
        state.onDeleteTexture(333);
        assertEquals(0, tracker.legacyBoundTexture2d(0));
        state.onDeleteBuffer(44);
        assertEquals(0, tracker.legacyVao0ElementArrayBuffer());
    }

    @Test
    void quadMultiPlannerMergesFourTexturesAndAlphaAdditiveBlends() {
        SpriteBatchPlanner planner = new SpriteBatchPlanner(4, 1000, 1000);
        SpriteBatchPlanner.PlanResult res = new SpriteBatchPlanner.PlanResult();

        // ALPHA 与 ADD 在 4 个不同纹理下无缝合入同一批
        int[] texIds = {10, 20, 30, 40};
        for (int i = 0; i < 4; i++) {
            int dst = (i & 1) == 0 ? GL11.GL_ONE_MINUS_SRC_ALPHA : GL11.GL_ONE;
            planner.plan(SpriteBatchPlanner.Mode.QUAD_MULTI, true, false, texIds[i], GL11.GL_SRC_ALPHA, dst, res);
            assertFalse(res.flushBefore);
            int slot = planner.accept(SpriteBatchPlanner.Mode.QUAD_MULTI, true, texIds[i], GL11.GL_SRC_ALPHA, dst);
            assertEquals(i, slot);
        }
        assertEquals(4, planner.slotCount());
        assertTrue(planner.activeMergedAlphaAdd());
        assertEquals(GL11.GL_SRC_ALPHA, planner.lastBlendSrc());
        assertEquals(GL11.GL_ONE, planner.lastBlendDest());

        // 第 5 张纹理触发 SLOT_FULL 拆批
        planner.plan(SpriteBatchPlanner.Mode.QUAD_MULTI, true, false, 50,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, res);
        assertTrue(res.flushBefore);
        assertEquals(SpriteBatchPlanner.FlushReason.SLOT_FULL, res.flushReason);

        // 非 ALPHA/ADD 的自定义混合仍触发 BLEND_CHANGE 拆批
        planner.plan(SpriteBatchPlanner.Mode.QUAD_MULTI, true, false, 10,
                GL11.GL_ONE, GL11.GL_ONE, res);
        assertTrue(res.flushBefore);
        assertEquals(SpriteBatchPlanner.FlushReason.BLEND_CHANGE, res.flushReason);

        assertEquals(2, ModernSpriteBackend.encodeQuadMultiSlot(2, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA));
        assertEquals(18, ModernSpriteBackend.encodeQuadMultiSlot(2, GL11.GL_SRC_ALPHA, GL11.GL_ONE));
        assertEquals(34, ModernSpriteBackend.encodeQuadMultiSlot(2, GL11.GL_ONE, GL11.GL_ONE));
    }

}
