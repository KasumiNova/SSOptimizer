package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.queue.FrameFence;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.atomic.AtomicBoolean;

public final class GLSync {

    private final FrameFence    fence;
    private final AtomicBoolean deleted = new AtomicBoolean();

    private volatile @Nullable Object real;

    GLSync(FrameFence fence) {
        this.fence = fence;
    }

    GLSync(FrameFence fence, @Nullable Object real) {
        this.fence = fence;
        this.real = real;
    }

    FrameFence fence() {
        return fence;
    }

    @Nullable
    Object realSync() {
        return real;
    }

    /**
     * 必须在 fence.signal() 之前调用。
     */
    void attachReal(Object real) {
        this.real = real;
    }

    void markDeleted() {
        deleted.set(true);
    }

    public boolean isDeleted() {
        return deleted.get();
    }

}
