package github.kasuminova.flare2d.bridge.opengl.queue;

/**
 * 渲染线程与提交队列的只读运行状态快照，供外部无响应监测器按需读取。
 */
public record RenderQueueHealthSnapshot(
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
