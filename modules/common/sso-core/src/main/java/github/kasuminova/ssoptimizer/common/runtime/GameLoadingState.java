package github.kasuminova.ssoptimizer.common.runtime;

/**
 * 标记游戏资源加载阶段是否已经完成。
 * 加载期的阻塞式 GL 调用不参与稳态回读熔断，图集未命中结果也不缓存。
 */
public final class GameLoadingState {
    private static volatile boolean loadingFinished;

    private GameLoadingState() {
    }

    public static void markLoadingFinished() {
        loadingFinished = true;
    }

    public static boolean isLoadingFinished() {
        return loadingFinished;
    }

    public static void resetLoadingFinishedForTesting() {
        loadingFinished = false;
    }
}
