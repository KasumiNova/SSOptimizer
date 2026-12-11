package github.kasuminova.ssoptimizer.common.render.queue;

import java.util.concurrent.atomic.AtomicBoolean;

/** 可由任意线程完成的一次性同步点；未完成时等待侧悬挂帧而不阻塞渲染线程。 */
public final class FrameFence {
    private final AtomicBoolean signaled = new AtomicBoolean();

    public void signal() {
        signaled.set(true);
    }

    public boolean isSignaled() {
        return signaled.get();
    }
}
