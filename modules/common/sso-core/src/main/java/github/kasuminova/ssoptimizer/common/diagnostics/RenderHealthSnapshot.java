package github.kasuminova.ssoptimizer.common.diagnostics;

import org.jspecify.annotations.Nullable;

/**
 * 渲染线程与提交队列的健康状态只读快照，由宿主装配层从 {@code flare2d-glbridge} 桥接注入。
 */
public record RenderHealthSnapshot(
        @Nullable Thread renderThread,
        boolean renderThreadAlive,
        boolean running,
        boolean shutdownRequested,
        boolean taskActive,
        @Nullable String activeTaskKind,
        long activeTaskStartedNanos,
        long lastTaskFinishedNanos,
        int queuedTasks,
        long lastSubmittedSequence,
        int recentWindowStalls,
        long totalBlockingCalls,
        @Nullable String recentBlockingSite,
        @Nullable String recentBlockingPname
) {
}
