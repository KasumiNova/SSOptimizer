package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.bridge.opengl.queue.RenderFrame;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import static org.junit.jupiter.api.Assertions.*;

class StateDedupTest {

    @Test
    void identicalAdjacentStateCommandIsSkipped() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();

        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, 0, 1, 0, 0),
                "首次状态命令必须入队");
        dedup.record(frame, StateDedup.TYPE_BIND_TEXTURE, 0, 1, 0, 0);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, 0, 1, 0, 0),
                "紧邻的相同状态命令应被跳过");
    }

    @Test
    void differentTypeOrArgumentsAreNotSkipped() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();
        dedup.record(frame, StateDedup.TYPE_BIND_TEXTURE, 0, 1, 0, 0);

        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, 0, 2, 0, 0), "texture 参数不同");
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, 1, 1, 0, 0), "target 参数不同");
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, 0, 1, 0, 0), "命令类型不同");
    }

    @Test
    void externalCommandInsertionBreaksShadowAndAdjacency() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();
        dedup.record(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 1, 0, 0);

        frame.add(() -> {
        });
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 1, 0, 0),
                "外部/aux 向帧列表直接插入命令必须使 shadow 与相邻缓存同时失效");
    }

    @Test
    void recordAfterInterleavedCommandThenAdjacentSameIsSkipped() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();

        dedup.record(frame, StateDedup.TYPE_BIND_TEXTURE, 0, 1, 0, 0);
        frame.add(() -> {
        });
        dedup.record(frame, StateDedup.TYPE_BIND_TEXTURE, 0, 2, 0, 0);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, 0, 2, 0, 0),
                "B 后紧邻相同的 B 应跳过");
        dedup.record(frame, StateDedup.TYPE_BIND_TEXTURE, 0, 1, 0, 0);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, 0, 1, 0, 0));
    }

    @Test
    void invalidateDisablesSkipping() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();
        dedup.record(frame, StateDedup.TYPE_ENABLE, GL11.GL_BLEND, 0, 0, 0);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_BLEND, 0, 0, 0));

        dedup.invalidate();
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_BLEND, 0, 0, 0),
                "失效后（帧边界）任何状态命令都必须入队");
    }

    @Test
    void shadowStateDeduplicatesCapabilitiesAcrossNonConflictingCommands() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();

        // 未知状态不可跳过。
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_BLEND, 0, 0, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_DISABLE, GL11.GL_BLEND, 0, 0, 0, true));

        submitAndRecord(dedup, frame, StateDedup.TYPE_ENABLE, GL11.GL_BLEND, 0, 0, 0);
        submitAndRecord(dedup, frame, StateDedup.TYPE_DISABLE, GL11.GL_DEPTH_TEST, 0, 0, 0);
        submitMainNonState(dedup, frame);

        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_BLEND, 0, 0, 0, true));
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_DISABLE, GL11.GL_DEPTH_TEST, 0, 0, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_DISABLE, GL11.GL_BLEND, 0, 0, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_TEXTURE_2D, 0, 0, 0, true));

        // 切换能力状态后影子位图同步反转。
        submitAndRecord(dedup, frame, StateDedup.TYPE_DISABLE, GL11.GL_BLEND, 0, 0, 0);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_DISABLE, GL11.GL_BLEND, 0, 0, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_BLEND, 0, 0, 0, true));
    }

    @Test
    void shadowStateTracksBlendFuncAndBlendFuncSeparateEquivalence() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();

        submitAndRecord(dedup, frame, StateDedup.TYPE_BLEND_FUNC,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, 0, 0);
        submitMainNonState(dedup, frame);

        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_BLEND_FUNC,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, 0, 0, true));
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_BLEND_FUNC_SEPARATE,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, true));

        submitAndRecord(dedup, frame, StateDedup.TYPE_BLEND_FUNC_SEPARATE,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE);
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BLEND_FUNC,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, 0, 0, true),
                "separate alpha 不同时不得跳过 glBlendFunc");
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_BLEND_FUNC_SEPARATE,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE, true));
    }

    @Test
    void shadowStateTracksMultiUnitTexturesAndDeleteInvalidation() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();

        // 未调用 glActiveTexture 前，绑定在同一未知单元内仍可跨绘制去重。
        submitAndRecord(dedup, frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 11, 0, 0);
        submitMainNonState(dedup, frame);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 11, 0, 0, true));

        // 显式切换到 TEXTURE0 与 TEXTURE1 后按单元独立追踪。
        dedup.onActiveTexture(GL13.GL_TEXTURE0);
        submitMainNonState(dedup, frame);
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 11, 0, 0, true),
                "首次切换显式单元不得假设原未知单元即 TEXTURE0");
        submitAndRecord(dedup, frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 11, 0, 0);

        dedup.onActiveTexture(GL13.GL_TEXTURE1);
        submitMainNonState(dedup, frame);
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 11, 0, 0, true));
        submitAndRecord(dedup, frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 22, 0, 0);

        // 切回 TEXTURE0，原绑定 11 仍命中；切回 TEXTURE1，22 仍命中。
        dedup.onActiveTexture(GL13.GL_TEXTURE0);
        submitMainNonState(dedup, frame);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 11, 0, 0, true));

        dedup.onActiveTexture(GL13.GL_TEXTURE1);
        submitMainNonState(dedup, frame);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 22, 0, 0, true));

        // 删除纹理 22 仅失效匹配单元，不影响 TEXTURE0 的 11。
        dedup.onDeleteTexture(22);
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 22, 0, 0, true));
        dedup.onActiveTexture(GL13.GL_TEXTURE0);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 11, 0, 0, true));

        // 超出追踪上限的纹理单元（TEXTURE8）不命中多状态缓存。
        dedup.onActiveTexture(GL13.GL_TEXTURE0 + 8);
        submitAndRecord(dedup, frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 33, 0, 0);
        submitMainNonState(dedup, frame);
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 33, 0, 0, true));
    }

    @Test
    void shadowStateTracksColorDepthMaskAndMatrixModeAndFallsBackWhenDisabled() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();

        submitAndRecord(dedup, frame, StateDedup.TYPE_COLOR_MASK, 1, 1, 1, 0);
        submitAndRecord(dedup, frame, StateDedup.TYPE_DEPTH_MASK, 0, 0, 0, 0);
        submitAndRecord(dedup, frame, StateDedup.TYPE_MATRIX_MODE, GL11.GL_MODELVIEW, 0, 0, 0);
        submitMainNonState(dedup, frame);

        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_COLOR_MASK, 1, 1, 1, 0, true));
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_DEPTH_MASK, 0, 0, 0, 0, true));
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_MATRIX_MODE, GL11.GL_MODELVIEW, 0, 0, 0, true));

        // shadowEnabled=false 时回退 1 槽相邻去重，跨绘制命令不得跳过。
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_COLOR_MASK, 1, 1, 1, 0, false));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_DEPTH_MASK, 0, 0, 0, 0, false));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_MATRIX_MODE, GL11.GL_MODELVIEW, 0, 0, 0, false));
    }

    @Test
    void newFrameInvalidatesShadowState() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame1 = new RenderFrame();
        RenderFrame frame2 = new RenderFrame();

        submitAndRecord(dedup, frame1, StateDedup.TYPE_ENABLE, GL11.GL_BLEND, 0, 0, 0);
        assertTrue(dedup.shouldSkip(frame1, StateDedup.TYPE_ENABLE, GL11.GL_BLEND, 0, 0, 0, true));
        assertFalse(dedup.shouldSkip(frame2, StateDedup.TYPE_ENABLE, GL11.GL_BLEND, 0, 0, 0, true),
                "新帧对象不得复用上一帧 shadow 状态");
    }

    @Test
    void concurrentAuxCommitAfterMainSubmitIsNotSwallowedByRecord() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();

        // 模拟主线程在锁内拿到 committedSeq=1，释放锁后、record 之前 aux 线程并发插入命令使 commitSeq 变为 2。
        int committedSeq = frame.addAndGetSeq(() -> {
        });
        frame.add(() -> {
        });
        dedup.record(frame, committedSeq, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 42, 0, 0);

        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 42, 0, 0, true),
                "精确 committedSeq 记录后，并发 aux 命令增量不得被吞掉");
    }

    @Test
    void activeTextureAtFrameStartIsPreservedAcrossFirstStateRecord() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();

        // 帧首在任何 enqueueState 之前先切换活动纹理单元为 TEXTURE1。
        int seq1 = frame.addAndGetSeq(() -> {
        });
        dedup.onActiveTexture(frame, seq1, GL13.GL_TEXTURE1);

        // 首次绑定 2D 纹理应写入 TEXTURE1 而非被首条 record 重置回未知单元。
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 99, 0, 0, true));
        int seq2 = frame.addAndGetSeq(() -> {
        });
        dedup.onMainCommandSubmitted(frame, seq1, seq2);
        dedup.record(frame, seq2, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 99, 0, 0);

        // 切到 TEXTURE0 再切回 TEXTURE1，原绑定 99 必须命中跳过。
        int seq3 = frame.addAndGetSeq(() -> {
        });
        dedup.onMainCommandSubmitted(frame, seq2, seq3);
        dedup.onActiveTexture(frame, seq3, GL13.GL_TEXTURE0);
        int seq4 = frame.addAndGetSeq(() -> {
        });
        dedup.onMainCommandSubmitted(frame, seq3, seq4);
        dedup.onActiveTexture(frame, seq4, GL13.GL_TEXTURE1);

        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 99, 0, 0, true));
    }

    @Test
    void streamSpriteUpdatesShadowStateWithoutClearingUnrelatedSlots() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();

        submitAndRecord(dedup, frame, StateDedup.TYPE_COLOR_MASK, 1, 0, 1, 1);
        submitAndRecord(dedup, frame, StateDedup.TYPE_DEPTH_MASK, 0, 0, 0, 0);
        submitAndRecord(dedup, frame, StateDedup.TYPE_MATRIX_MODE, GL11.GL_MODELVIEW, 0, 0, 0);
        dedup.onActiveTexture(GL13.GL_TEXTURE1);
        submitAndRecord(dedup, frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 88, 0, 0);
        dedup.onActiveTexture(GL13.GL_TEXTURE0);

        dedup.recordStreamSpriteState(frame, true, 55, GL11.GL_SRC_ALPHA, GL11.GL_ONE);

        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_TEXTURE_2D, 0, 0, 0, true));
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_DISABLE, GL11.GL_BLEND, 0, 0, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_BLEND, 0, 0, 0, true));
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_BLEND_FUNC, GL11.GL_SRC_ALPHA, GL11.GL_ONE, 0, 0, true));
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 55, 0, 0, true));
        // 非 0 纹理单元已知标记必须被清除，避免多纹理合批后误跳过外部绑定
        dedup.onActiveTexture(GL13.GL_TEXTURE1);
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 88, 0, 0, true));
        dedup.onActiveTexture(GL13.GL_TEXTURE0);
        // 无关 shadow-state 槽位保持有效
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_COLOR_MASK, 1, 0, 1, 1, true));
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_DEPTH_MASK, 0, 0, 0, 0, true));
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_MATRIX_MODE, GL11.GL_MODELVIEW, 0, 0, 0, true));

        // 精确状态影响只失效指定槽位
        dedup.applyStateImpact(GlDispatch.STATE_IMPACT_BLEND_FUNC);
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BLEND_FUNC, GL11.GL_SRC_ALPHA, GL11.GL_ONE, 0, 0, true));
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 55, 0, 0, true));
    }

    @Test
    void streamedStateOpsKeepShadowDedupConsistentForTrackedAndUntrackedCaps() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();

        // 流内写入 4 类受跟踪状态：重复调用应命中 shadow 去重，不同值则放行并更新 shadow
        dedup.recordStreamEnable(frame, GL11.GL_BLEND);
        dedup.recordStreamBlendFunc(frame, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        dedup.recordStreamBindTexture(frame, 42);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_BLEND, 0, 0, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_DISABLE, GL11.GL_BLEND, 0, 0, 0, true));
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_BLEND_FUNC, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, 0, 0, true));
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 42, 0, 0, true));

        dedup.recordStreamDisable(frame, GL11.GL_BLEND);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_DISABLE, GL11.GL_BLEND, 0, 0, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_BLEND, 0, 0, 0, true));

        // 未纳入 shadow 位图的 cap（如 GL_FOG）：流内写入必须打断单槽相邻去重，不得误跳过后续同类调用
        submitAndRecord(dedup, frame, StateDedup.TYPE_ENABLE, GL11.GL_FOG, 0, 0, 0);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_FOG, 0, 0, 0, true));
        dedup.recordStreamDisable(frame, GL11.GL_FOG);
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_FOG, 0, 0, 0, true),
                "流内修改未纳入 shadow 的 cap 后，不得误跳过后续相同的 enqueueState");
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_DISABLE, GL11.GL_FOG, 0, 0, 0, true));
    }

    @Test
    void shadowStateTracksTexture2dEnablePerTextureUnit() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();

        int seq0 = frame.addAndGetSeq(() -> {
        });
        dedup.onActiveTexture(frame, seq0, GL13.GL_TEXTURE0);
        submitAndRecord(dedup, frame, StateDedup.TYPE_ENABLE, GL11.GL_TEXTURE_2D, 0, 0, 0);
        submitMainNonState(dedup, frame);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_TEXTURE_2D, 0, 0, 0, true));

        // 切到 TEXTURE1 后不得沿用 TEXTURE0 的 GL_TEXTURE_2D 状态
        dedup.onActiveTexture(GL13.GL_TEXTURE1);
        submitMainNonState(dedup, frame);
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_TEXTURE_2D, 0, 0, 0, true));
        submitAndRecord(dedup, frame, StateDedup.TYPE_DISABLE, GL11.GL_TEXTURE_2D, 0, 0, 0);
        submitMainNonState(dedup, frame);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_DISABLE, GL11.GL_TEXTURE_2D, 0, 0, 0, true));

        // 切回 TEXTURE0，原启用状态仍有效
        dedup.onActiveTexture(GL13.GL_TEXTURE0);
        submitMainNonState(dedup, frame);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_TEXTURE_2D, 0, 0, 0, true));

        // 流式 sprite 绘制后清除非 0 单元的 GL_TEXTURE_2D 缓存
        dedup.recordStreamSpriteState(frame, true, 77, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_TEXTURE_2D, 0, 0, 0, true));
        dedup.onActiveTexture(GL13.GL_TEXTURE1);
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_DISABLE, GL11.GL_TEXTURE_2D, 0, 0, 0, true));
    }

    @Test
    void onActiveTextureInvalidatesStaleShadowStateWhenCommitSeqJumps() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();

        int seq0 = frame.addAndGetSeq(() -> {
        });
        dedup.onActiveTexture(frame, seq0, GL13.GL_TEXTURE0);
        submitAndRecord(dedup, frame, StateDedup.TYPE_ENABLE, GL11.GL_BLEND, 0, 0, 0);
        submitAndRecord(dedup, frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 11, 0, 0);

        // 模拟外部并发插入命令造成 commitSeq 跳变后再调用 onActiveTexture
        frame.add(() -> {
        });
        int seqAfterActiveTex = frame.addAndGetSeq(() -> {
        });
        dedup.onActiveTexture(frame, seqAfterActiveTex, GL13.GL_TEXTURE1);

        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_BLEND, 0, 0, 0, true),
                "commitSeq 跳变后必须失效旧的 GL_BLEND 缓存");
        int seqBackTo0 = frame.addAndGetSeq(() -> {
        });
        dedup.onActiveTexture(frame, seqBackTo0, GL13.GL_TEXTURE0);
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 11, 0, 0, true),
                "commitSeq 跳变后必须失效旧的纹理绑定缓存");
    }

    @Test
    void recordStreamSpriteStateUnderUnknownActiveUnitDoesNotCacheUnknownUnitBinding() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();

        submitAndRecord(dedup, frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 11, 0, 0);
        submitAndRecord(dedup, frame, StateDedup.TYPE_ENABLE, GL11.GL_TEXTURE_2D, 0, 0, 0);
        dedup.recordStreamSpriteState(frame, true, 55, GL11.GL_SRC_ALPHA, GL11.GL_ONE);

        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 55, 0, 0, true),
                "未知活跃纹理单元下不得将 TEXTURE0 的绑定错记为未知单元绑定");
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 11, 0, 0, true));
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_ENABLE, GL11.GL_TEXTURE_2D, 0, 0, 0, true));

        submitAndRecord(dedup, frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 33, 0, 0);
        dedup.recordStreamSpriteState(frame, false, 0, GL11.GL_SRC_ALPHA, GL11.GL_ONE);
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 33, 0, 0, true));
    }

    @Test
    void recordStreamSpriteStateOnUnitZeroPreservesUnitZeroBindingWhenBindTextureIsFalse() {
        StateDedup dedup = new StateDedup();
        RenderFrame frame = new RenderFrame();

        int seq0 = frame.addAndGetSeq(() -> {
        });
        dedup.onActiveTexture(frame, seq0, GL13.GL_TEXTURE1);
        submitAndRecord(dedup, frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 88, 0, 0);
        int seq1 = frame.addAndGetSeq(() -> {
        });
        dedup.onActiveTexture(frame, seq1, GL13.GL_TEXTURE0);
        submitAndRecord(dedup, frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 42, 0, 0);

        dedup.recordStreamSpriteState(frame, false, 0, GL11.GL_SRC_ALPHA, GL11.GL_ONE);

        assertTrue(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 42, 0, 0, true));
        int seq2 = frame.addAndGetSeq(() -> {
        });
        dedup.onActiveTexture(frame, seq2, GL13.GL_TEXTURE1);
        assertFalse(dedup.shouldSkip(frame, StateDedup.TYPE_BIND_TEXTURE, GL11.GL_TEXTURE_2D, 88, 0, 0, true));
    }

    private static void submitAndRecord(StateDedup dedup, RenderFrame frame, int type, int a, int b, int c, int d) {
        int before = frame.commitSeq();
        frame.add(() -> {
        });
        dedup.onMainCommandSubmitted(frame, before, frame.commitSeq());
        dedup.record(frame, type, a, b, c, d);
    }

    private static void submitMainNonState(StateDedup dedup, RenderFrame frame) {
        int before = frame.commitSeq();
        frame.add(() -> {
        });
        dedup.onMainCommandSubmitted(frame, before, frame.commitSeq());
    }
}
