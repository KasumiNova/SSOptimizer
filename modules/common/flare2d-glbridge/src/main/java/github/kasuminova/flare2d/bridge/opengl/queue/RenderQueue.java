package github.kasuminova.flare2d.bridge.opengl.queue;

import github.kasuminova.flare2d.command.CommandSegment;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.concurrent.Callable;

/**
 * 多录制线程提交命令，单渲染线程按序执行；swapFramesAndSync 只等待上一帧。
 */
public interface RenderQueue {

    /**
     * 仅限主录制线程；其他生产者必须调用 submit。
     */
    RenderFrame currentFrame();

    /**
     * 线程安全。正常返回后由队列持有命令；抛出异常时仍由调用方持有。跨线程顺序由 FrameFence 协调。
     */
    void submit(GlCommand command);

    /**
     * 线程安全。提交命令并返回本次入队时在目标帧内分配的精确提交序号。
     */
    default int submitAndGetSeq(GlCommand command) {
        submit(command);
        return currentFrame().commitSeq();
    }

    /**
     * 线程安全。按顺序一次性追加一批命令，正常返回后由队列持有全部命令。
     */
    default void submitBatch(List<GlCommand> commands) {
        for (int i = 0; i < commands.size(); i++) {
            submit(commands.get(i));
        }
    }

    /**
     * 线程安全。提交一条 Flare2D 只读命令段，在渲染线程经整帧共享的 ReplaySession 连续回放并跨段合批。
     */
    default void submitSegment(CommandSegment segment) {
        submitSegmentAndGetSeq(segment);
    }

    /**
     * 线程安全。提交一条 Flare2D 只读命令段并返回在目标帧内分配的精确提交序号。
     */
    default int submitSegmentAndGetSeq(CommandSegment segment) {
        if (segment == null) {
            throw new NullPointerException("segment");
        }
        if (segment.isEmpty()) {
            segment.releaseConsumed();
            return currentFrame().commitSeq();
        }
        if (!segment.hasExternalEntries()) {
            throw new UnsupportedOperationException("当前 RenderQueue 实现不支持直接提交 CommandSegment");
        }
        int index = 0;
        int lastSeq = currentFrame().commitSeq();
        try {
            final int count = segment.entryCount();
            for (; index < count; index++) {
                final Object entry = segment.externalEntryAt(index);
                if (entry instanceof CommandSegment child) {
                    lastSeq = submitSegmentAndGetSeq(child);
                } else if (entry instanceof GlCommand command) {
                    lastSeq = submitAndGetSeq(command);
                } else {
                    throw new UnsupportedOperationException("当前 RenderQueue 实现不支持混合现代 CommandSegment 条目");
                }
            }
            segment.releaseConsumed();
            return lastSeq;
        } catch (Throwable failure) {
            segment.discardFrom(index, failure);
            throw failure;
        }
    }

    void swapFrames();

    /**
     * 提交当前帧并返回切帧瞬间已进入提交队列的辅助线程提交纪元。
     * 用于将随后的状态快照与精确前缀纪元绑定，避免漏掉等待期间新入队的辅助线程写入。
     */
    default long swapFramesCapturingAuxEpoch() {
        swapFrames();
        return RenderQueueImpl.auxSubmissionEpoch();
    }

    /**
     * 将当前已录制命令立即派发给渲染线程执行，但不推进帧尾 swapFramesAndSync 等待的上一帧完成锚点。
     * 用于帧中跨上下文 fence 提前冲刷，避免破坏主线程与渲染线程的 1-frame-in-flight 并行流水线。
     */
    default void flushFrameSegment() {
        swapFrames();
    }

    /**
     * 上一帧失败时向主线程抛出 IllegalStateException，cause 为原始异常。
     */
    void swapFramesAndSync();

    /**
     * 阻塞等待渲染线程结果；渲染线程内调用时直接执行以避免自死锁。
     */
    <T extends @Nullable Object> T get(Callable<T> getter);

    /**
     * 语义同 get，但不计入 StallDetector。
     */
    default <T extends @Nullable Object> T getUncounted(Callable<T> getter) {
        return get(getter);
    }

    /**
     * 语义同 getUncounted，但由外层调用者统一记录等待事件，避免嵌套双重累加等待时长。
     */
    default <T extends @Nullable Object> T getUncountedUnrecorded(Callable<T> getter) {
        return getUncounted(getter);
    }

    /**
     * 窗口从最小化恢复期间等待刚提交的当前帧呈递完成，并将等待目标绑定到该提交 ID。
     */
    default void awaitWindowRestoreSync() {
        waitUncounted(() -> {});
    }

    void wait(Runnable task);

    default void waitUncounted(Runnable task) {
        getUncounted((Callable<@Nullable Void>) () -> {
            task.run();
            return null;
        });
    }

    boolean isRenderThread();

    /**
     * 将当前非渲染线程认领为主录制线程，供上下文跨线程重建后立即切换归属。
     */
    default void claimMainThread() {
    }

    /**
     * 采样渲染线程累计空闲等待纳秒数（包含此刻正在进行的等待区间），供 HUD 统计渲染空闲率。
     */
    default long sampleRenderIdleNanos() {
        return 0L;
    }

    /**
     * 返回主录制线程在 swapFramesAndSync 中等待渲染线程完成上一帧的累计背压纳秒数。
     */
    default long logicBackpressureWaitNanos() {
        return 0L;
    }

}
