package github.kasuminova.ssoptimizer.common.combat.ai;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 战斗只读 AI 与 Autofire 并行窗口的缓存失效状态机。
 * 仅在窗口激活时返回非零 epoch，供武器射程与舰船战斗属性短时缓存校验；
 * 窗口内若发生任意 {@code MutableStat} 变更或离开窗口，立即递增 epoch 使缓存失效。
 */
public final class AiPhaseCacheEpoch {

    private static final AtomicLong EPOCH = new AtomicLong(1L);
    private static volatile boolean readOnlyWindowActive;

    private AiPhaseCacheEpoch() {
    }

    public static long beginReadOnlyWindow() {
        final long next = EPOCH.incrementAndGet();
        readOnlyWindowActive = true;
        return next;
    }

    public static void endReadOnlyWindow() {
        readOnlyWindowActive = false;
        EPOCH.incrementAndGet();
    }

    /**
     * 仅在只读窗口激活期间响应统计变更，避免主线程推进阶段产生不必要的原子写争用。
     */
    public static void onStatMutated() {
        if (readOnlyWindowActive) {
            EPOCH.incrementAndGet();
        }
    }

    public static void invalidate() {
        EPOCH.incrementAndGet();
    }

    public static boolean isReadOnlyWindowActive() {
        return readOnlyWindowActive;
    }

    public static long currentEpochIfActive() {
        return readOnlyWindowActive ? EPOCH.get() : 0L;
    }

}
