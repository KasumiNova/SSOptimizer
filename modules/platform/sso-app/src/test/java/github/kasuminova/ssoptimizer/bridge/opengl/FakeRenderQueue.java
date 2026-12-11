package github.kasuminova.ssoptimizer.bridge.opengl;

import github.kasuminova.ssoptimizer.common.render.queue.GlCommand;
import github.kasuminova.ssoptimizer.common.render.queue.RenderFrame;
import github.kasuminova.ssoptimizer.common.render.queue.RenderQueue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Function;

public final class FakeRenderQueue implements RenderQueue {
    public final List<GlCommand> recorded = new ArrayList<>();
    public final List<Runnable> blockingTasks = new ArrayList<>();
    public final List<Runnable> uncountedBlockingTasks = new ArrayList<>();
    public int swapCount;
    public int swapAndSyncCount;
    public int getCallCount;
    public int uncountedGetCallCount;
    public Function<Callable<?>, Object> getHandler = callable -> {
        throw new UnsupportedOperationException("fake queue 不支持 get");
    };
    public final RenderFrame frame = new RenderFrame();

    @Override
    public RenderFrame currentFrame() {
        return frame;
    }

    @Override
    public void submit(GlCommand command) {
        submitAndGetSeq(command);
    }

    @Override
    public int submitAndGetSeq(GlCommand command) {
        recorded.add(command);
        return frame.addAndGetSeq(command);
    }

    @Override
    public void swapFrames() {
        swapCount++;
    }

    @Override
    public void swapFramesAndSync() {
        swapAndSyncCount++;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T get(Callable<T> getter) {
        getCallCount++;
        return (T) getHandler.apply(getter);
    }

    @Override
    public void wait(Runnable task) {
        blockingTasks.add(task);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getUncounted(Callable<T> getter) {
        uncountedGetCallCount++;
        return (T) getHandler.apply(getter);
    }

    @Override
    public void waitUncounted(Runnable task) {
        uncountedBlockingTasks.add(task);
    }

    @Override
    public boolean isRenderThread() {
        return false;
    }
}
