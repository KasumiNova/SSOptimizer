package github.kasuminova.ssoptimizer.bridge.state;

import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.ssoptimizer.common.render.queue.DiscardableGlCommand;
import github.kasuminova.ssoptimizer.common.render.queue.GlCommand;
import github.kasuminova.ssoptimizer.common.render.queue.GlCommandChunk;
import github.kasuminova.ssoptimizer.common.render.queue.ProbeSiteCommand;
import github.kasuminova.ssoptimizer.common.render.queue.RenderFrame;
import org.apache.log4j.Logger;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 单船或单段次级命令切片，在工作线程独占写入；
 * 汇合后经 {@link #detachChunk()} 零拷贝移交底层数组给 {@link GlCommandChunk}，由渲染线程消费完成后异步归还数组池。
 */
public final class SecondarySliceRecorder {
    private static final Logger LOGGER = Logger.getLogger(SecondarySliceRecorder.class);
    private static final int INITIAL_CAPACITY = 16;
    private static final int MAX_POOLED_BUFFERS = 256;
    private static final int MAX_POOLED_ARRAY_LENGTH = 4096;

    private static final ConcurrentLinkedQueue<Object[]> BUFFER_POOL = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger POOL_COUNT = new AtomicInteger();
    private static final Consumer<Object[]> BUFFER_RECYCLER = SecondarySliceRecorder::recycleBuffer;

    private Object[] entries;
    private int size;
    private final RenderFrame dedupFrame = new RenderFrame();
    private final SimulatedGlState.SliceStateDelta stateDelta = new SimulatedGlState.SliceStateDelta();
    private boolean fallback;
    private String fallbackReason;

    public RenderFrame dedupFrame() {
        return dedupFrame;
    }

    public SimulatedGlState.SliceStateDelta stateDelta() {
        return stateDelta;
    }

    public int submitAndGetSeq(final GlCommand command) {
        Objects.requireNonNull(command, "command");
        ensureCapacity(size + 1);
        entries[size++] = command;
        return dedupFrame.nextSliceCommitSeq();
    }

    public int submitSegmentAndGetSeq(final CommandSegment segment) {
        Objects.requireNonNull(segment, "segment");
        ensureCapacity(size + 1);
        entries[size++] = segment;
        return dedupFrame.nextSliceCommitSeq();
    }

    public boolean isEmpty() {
        return size == 0;
    }

    public boolean isFallback() {
        return fallback;
    }

    public String fallbackReason() {
        return fallbackReason;
    }

    public void markFallback(final String reason) {
        this.fallback = true;
        this.fallbackReason = reason;
    }

    public void reset() {
        discardRecordedCommands();
        stateDelta.reset();
        fallback = false;
        fallbackReason = null;
    }

    /**
     * 零拷贝剥离当前已录制的只读命令切片；切片为空时返回 {@code null}。
     * 返回非空切片后，底层数组与内部条目的所有权完整转移给调用方，当前录制器不再持有该数组引用。
     */
    public GlCommandChunk detachChunk() {
        final int count = size;
        fallback = false;
        fallbackReason = null;
        if (count == 0) {
            return null;
        }
        final Object[] owned = entries;
        entries = null;
        size = 0;
        return GlCommandChunk.wrapOwned(owned, count, BUFFER_RECYCLER);
    }

    /** 切片未提交或中止回退时，安全释放所有一次性命令与 Flare2D 命令段持有的资源。 */
    public void discardRecordedCommands() {
        final int count = size;
        if (count == 0) {
            return;
        }
        final Object[] buf = entries;
        for (int i = 0; i < count; i++) {
            final Object entry = buf[i];
            buf[i] = null;
            if (entry instanceof CommandSegment segment) {
                try {
                    segment.release();
                } catch (Throwable failure) {
                    LOGGER.error("[SSOptimizer] 释放中止次级切片中的 Flare2D CommandSegment 失败", failure);
                }
            } else if (entry instanceof GlCommand command
                    && ProbeSiteCommand.unwrap(command) instanceof DiscardableGlCommand owned) {
                try {
                    owned.discard();
                } catch (Throwable failure) {
                    LOGGER.error("[SSOptimizer] 释放中止次级切片中的 GL 命令资源失败", failure);
                }
            }
        }
        size = 0;
    }

    private void ensureCapacity(final int required) {
        if (entries == null) {
            entries = acquireBuffer(required);
            return;
        }
        if (required <= entries.length) {
            return;
        }
        int next = entries.length << 1;
        while (next < required) {
            next <<= 1;
        }
        entries = Arrays.copyOf(entries, next);
    }

    private static Object[] acquireBuffer(final int required) {
        if (required <= MAX_POOLED_ARRAY_LENGTH) {
            final Object[] pooled = BUFFER_POOL.poll();
            if (pooled != null) {
                POOL_COUNT.decrementAndGet();
                if (pooled.length >= required) {
                    return pooled;
                }
                return new Object[Math.max(INITIAL_CAPACITY, required)];
            }
        }
        return new Object[Math.max(INITIAL_CAPACITY, required)];
    }

    private static void recycleBuffer(final Object[] buffer) {
        if (buffer == null || buffer.length > MAX_POOLED_ARRAY_LENGTH) {
            return;
        }
        if (POOL_COUNT.incrementAndGet() <= MAX_POOLED_BUFFERS) {
            BUFFER_POOL.offer(buffer);
        } else {
            POOL_COUNT.decrementAndGet();
        }
    }
}
