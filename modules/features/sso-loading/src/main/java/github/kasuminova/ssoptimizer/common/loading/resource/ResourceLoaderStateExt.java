package github.kasuminova.ssoptimizer.common.loading.resource;

import java.util.concurrent.locks.ReentrantLock;

public final class ResourceLoaderStateExt {

    private static final long PROGRESS_RENDER_INTERVAL_NANOS = 33_333_333L;

    private final ReentrantLock queueLock = new ReentrantLock();

    private long lastProgressRenderNanos;

    public void resetProgressRenderThrottle() {
        this.lastProgressRenderNanos = 0L;
    }

    public boolean shouldThrottleProgressRender(final float progress, final long nowNanos) {
        if (this.lastProgressRenderNanos != 0L
                && progress < 0.999f
                && (nowNanos - this.lastProgressRenderNanos) < PROGRESS_RENDER_INTERVAL_NANOS) {
            return true;
        }
        this.lastProgressRenderNanos = nowNanos;
        return false;
    }

    public void lockQueue() {
        this.queueLock.lock();
    }

    public void unlockQueueIfHeld() {
        if (this.queueLock.isHeldByCurrentThread()) {
            this.queueLock.unlock();
        }
    }

}
