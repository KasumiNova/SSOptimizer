package github.kasuminova.ssoptimizer.common.render.queue;

import github.kasuminova.flare2d.command.CommandSegment;

import java.util.List;
import java.util.concurrent.Callable;

/** 多录制线程提交命令，单渲染线程按序执行；swapFramesAndSync 只等待上一帧。 */
public interface RenderQueue {
    /** 仅限主录制线程；其他生产者必须调用 submit。 */
    RenderFrame currentFrame();

    /** 线程安全。正常返回后由队列持有命令；抛出异常时仍由调用方持有。跨线程顺序由 FrameFence 协调。 */
    void submit(GlCommand command);

    /** 线程安全。提交命令并返回本次入队时在目标帧内分配的精确提交序号。 */
    default int submitAndGetSeq(GlCommand command) {
        submit(command);
        return currentFrame().commitSeq();
    }

    /** 线程安全。按顺序一次性追加一批命令，正常返回后由队列持有全部命令。 */
    default void submitBatch(List<GlCommand> commands) {
        for (int i = 0; i < commands.size(); i++) {
            submit(commands.get(i));
        }
    }

    /**
     * 线程安全。按切片引用无展平提交只读命令切片；
     * 正常返回后由队列接管切片及其内部资源所有权，抛出异常时由调用方负责释放未移交的切片。
     */
    default void submitChunk(GlCommandChunk chunk) {
        if (chunk == null || chunk.isEmpty()) {
            if (chunk != null) {
                chunk.releaseConsumed();
            }
            return;
        }
        int index = 0;
        try {
            for (; index < chunk.size(); index++) {
                final Object entry = chunk.entryAt(index);
                if (entry instanceof CommandSegment segment) {
                    submitSegment(segment);
                } else {
                    submit((GlCommand) entry);
                }
            }
            chunk.releaseConsumed();
        } catch (Throwable failure) {
            chunk.discardRemaining(index, failure);
            throw failure;
        }
    }

    /** 线程安全。提交一条 Flare2D 只读命令段，在渲染线程经整帧共享的 ReplaySession 连续回放并跨段合批。 */
    default void submitSegment(CommandSegment segment) {
        submitSegmentAndGetSeq(segment);
    }

    /** 线程安全。提交一条 Flare2D 只读命令段并返回在目标帧内分配的精确提交序号。 */
    default int submitSegmentAndGetSeq(CommandSegment segment) {
        throw new UnsupportedOperationException("当前 RenderQueue 实现不支持直接提交 CommandSegment");
    }

    void swapFrames();

    /**
     * 将当前已录制命令立即派发给渲染线程执行，但不推进帧尾 swapFramesAndSync 等待的上一帧完成锚点。
     * 用于帧中跨上下文 fence 提前冲刷，避免破坏主线程与渲染线程的 1-frame-in-flight 并行流水线。
     */
    default void flushFrameSegment() {
        swapFrames();
    }

    /** 上一帧失败时向主线程抛出 IllegalStateException，cause 为原始异常。 */
    void swapFramesAndSync();

    /** 阻塞等待渲染线程结果；渲染线程内调用时直接执行以避免自死锁。 */
    <T> T get(Callable<T> getter);

    /** 语义同 get，但不计入 StallDetector。 */
    default <T> T getUncounted(Callable<T> getter) {
        return get(getter);
    }

    void wait(Runnable task);

    default void waitUncounted(Runnable task) {
        getUncounted(() -> {
            task.run();
            return null;
        });
    }

    boolean isRenderThread();
}
