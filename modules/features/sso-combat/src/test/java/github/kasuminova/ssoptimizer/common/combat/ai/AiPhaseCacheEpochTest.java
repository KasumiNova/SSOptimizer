package github.kasuminova.ssoptimizer.common.combat.ai;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiPhaseCacheEpochTest {

    @AfterEach
    void ensureWindowClosed() {
        if (AiPhaseCacheEpoch.isReadOnlyWindowActive()) {
            AiPhaseCacheEpoch.endReadOnlyWindow();
        }
    }

    @Test
    void inactiveWindowReturnsZeroAndIgnoresStatMutations() {
        assertFalse(AiPhaseCacheEpoch.isReadOnlyWindowActive());
        assertEquals(0L, AiPhaseCacheEpoch.currentEpochIfActive());

        final long before = AiPhaseCacheEpoch.beginReadOnlyWindow();
        AiPhaseCacheEpoch.endReadOnlyWindow();
        assertEquals(0L, AiPhaseCacheEpoch.currentEpochIfActive());

        // 窗口关闭后调用 onStatMutated 不得破坏下一次开启时的单调推进。
        AiPhaseCacheEpoch.onStatMutated();
        AiPhaseCacheEpoch.onStatMutated();
        final long next = AiPhaseCacheEpoch.beginReadOnlyWindow();
        assertTrue(next > before, "新只读窗口 epoch 必须严格大于历史窗口");
    }

    @Test
    void statMutationAndExplicitInvalidateAdvanceEpochImmediatelyInsideActiveWindow() {
        final long e1 = AiPhaseCacheEpoch.beginReadOnlyWindow();
        assertTrue(AiPhaseCacheEpoch.isReadOnlyWindowActive());
        assertEquals(e1, AiPhaseCacheEpoch.currentEpochIfActive());

        AiPhaseCacheEpoch.onStatMutated();
        final long e2 = AiPhaseCacheEpoch.currentEpochIfActive();
        assertTrue(e2 > e1, "只读窗口内统计变更必须立刻递增 epoch");

        AiPhaseCacheEpoch.invalidate();
        final long e3 = AiPhaseCacheEpoch.currentEpochIfActive();
        assertTrue(e3 > e2, "显式 invalidate 必须递增 epoch");

        AiPhaseCacheEpoch.endReadOnlyWindow();
        assertFalse(AiPhaseCacheEpoch.isReadOnlyWindowActive());
        assertEquals(0L, AiPhaseCacheEpoch.currentEpochIfActive());
    }

}
