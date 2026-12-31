package github.kasuminova.ssoptimizer.common.diagnostics;

/**
 * 渲染线程与提交队列的健康状态只读快照，由宿主装配层从 {@code flare2d-glbridge} 桥接注入。
 */
public record RenderHealthSnapshot(
        Thread renderThread,
        boolean renderThreadAlive,
        boolean running,
        boolean shutdownRequested,
        boolean taskActive,
        String activeTaskKind,
        long activeTaskStartedNanos,
        long lastTaskFinishedNanos,
        int queuedTasks,
        long lastSubmittedSequence,
        int recentWindowStalls,
        long totalBlockingCalls,
        String recentBlockingSite,
        String recentBlockingPname
) {
}
