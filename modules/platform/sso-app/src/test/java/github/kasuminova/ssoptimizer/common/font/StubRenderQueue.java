package github.kasuminova.ssoptimizer.common.font;

import github.kasuminova.ssoptimizer.common.render.queue.GlCommand;
import github.kasuminova.ssoptimizer.common.render.queue.RenderFrame;
import github.kasuminova.ssoptimizer.common.render.queue.RenderQueue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;

public final class StubRenderQueue implements RenderQueue {
    public final List<GlCommand> submitted = new ArrayList<>();
    public final AtomicInteger nextTextureId = new AtomicInteger(100);
    public final AtomicInteger allocateCalls = new AtomicInteger();
    private final RenderFrame frame = new RenderFrame();

    @Override
    public RenderFrame currentFrame() {
        return frame;
    }

    @Override
    public void submit(final GlCommand command) {
        submitted.add(command);
        frame.add(command);
    }

    @Override
    public void swapFrames() {
    }

    @Override
    public void swapFramesAndSync() {
    }

    @Override
    public <T> T get(final Callable<T> getter) {
        throw new UnsupportedOperationException("桩队列不支持 get");
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getUncounted(final Callable<T> getter) {
        allocateCalls.incrementAndGet();
        return (T) Integer.valueOf(nextTextureId.getAndIncrement());
    }

    @Override
    public void wait(final Runnable task) {
    }

    @Override
    public boolean isRenderThread() {
        return false;
    }
}
