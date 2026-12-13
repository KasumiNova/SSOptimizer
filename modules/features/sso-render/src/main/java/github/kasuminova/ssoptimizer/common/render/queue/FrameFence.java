package github.kasuminova.ssoptimizer.common.render.queue;

/** 可由任意线程完成的一次性同步点；未完成时等待侧悬挂帧而不阻塞渲染线程。 */
public final class FrameFence {
    private volatile boolean signaled;

    public void signal() {
        if (signaled) {
            return;
        }
        synchronized (this) {
            signaled = true;
            notifyAll();
        }
    }

    public boolean isSignaled() {
        return signaled;
    }

    /** 在非渲染线程上有界等待该同步点完成；被中断时恢复中断标记并返回当前状态。 */
    public boolean awaitSignaled(final long timeoutNanos) {
        if (signaled) {
            return true;
        }
        if (timeoutNanos <= 0L) {
            return signaled;
        }
        final long deadline = System.nanoTime() + timeoutNanos;
        synchronized (this) {
            while (!signaled) {
                final long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) {
                    return signaled;
                }
                final long millis = remaining / 1_000_000L;
                final int nanos = (int) (remaining % 1_000_000L);
                try {
                    wait(millis, nanos);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return signaled;
                }
            }
            return true;
        }
    }
}
