package github.kasuminova.flare2d.bridge.opengl.queue;

/**
 * 可由任意线程完成的一次性同步点；未完成时等待侧悬挂帧而不阻塞渲染线程。
 */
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

    /**
     * 在非渲染线程上有界等待该同步点完成；被中断时恢复中断标记并返回当前状态。
     */
    public boolean awaitSignaled(final long timeoutNanos) {
        if (signaled) {
            return true;
        }
        if (timeoutNanos <= 0L) {
            return signaled;
        }
        final long startNanos = System.nanoTime();
        synchronized (this) {
            while (!signaled) {
                final long elapsed = System.nanoTime() - startNanos;
                final long remaining = timeoutNanos - elapsed;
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

    /**
     * 在非渲染线程上无超时等待该同步点完成；被中断时恢复中断标记并返回当前状态。
     */
    public boolean awaitSignaled() {
        if (signaled) {
            return true;
        }
        synchronized (this) {
            while (!signaled) {
                try {
                    wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return signaled;
                }
            }
            return true;
        }
    }

}
