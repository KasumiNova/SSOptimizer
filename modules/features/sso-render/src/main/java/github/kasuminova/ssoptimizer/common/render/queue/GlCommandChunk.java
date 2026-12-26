package github.kasuminova.ssoptimizer.common.render.queue;

import github.kasuminova.flare2d.command.CommandSegment;
import org.apache.log4j.Logger;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 按引用交接的只读命令切片，可有序承载 {@link GlCommand} 与 Flare2D {@link CommandSegment}。
 *
 * <p>切片移交 {@link RenderQueue} 后不再做数组展平拷贝，由渲染线程按内部游标消费；
 * 消费完毕、异常中止、提交被拒或队列关闭时，经幂等释放逻辑归还内部条目资源并回收底层数组。
 */
public final class GlCommandChunk {
    private static final Logger LOGGER = Logger.getLogger(GlCommandChunk.class);

    private final Object[] entries;
    private final int size;
    private final Consumer<Object[]> arrayRecycler;
    private final AtomicBoolean released = new AtomicBoolean();

    private GlCommandChunk(final Object[] entries,
                           final int size,
                           final Consumer<Object[]> arrayRecycler) {
        Objects.requireNonNull(entries, "entries");
        if (size < 0 || size > entries.length) {
            throw new IllegalArgumentException("切片长度越界: size=" + size + ", capacity=" + entries.length);
        }
        this.entries = entries;
        this.size = size;
        this.arrayRecycler = arrayRecycler;
    }

    /**
     * 直接接管调用方独占写入完成的底层数组，不做任何元素拷贝。
     * 调用后调用方不得再读写该数组，直到 {@code arrayRecycler} 收到归还回调。
     */
    public static GlCommandChunk wrapOwned(final Object[] entries,
                                           final int size,
                                           final Consumer<Object[]> arrayRecycler) {
        return new GlCommandChunk(entries, size, arrayRecycler);
    }

    /** 从外部命令列表创建独立只读切片，供 {@link RenderQueue#submitBatch(List)} 兼容路径使用。 */
    public static GlCommandChunk copyOf(final List<? extends GlCommand> commands) {
        Objects.requireNonNull(commands, "commands");
        final int count = commands.size();
        final Object[] copy = new Object[count];
        for (int i = 0; i < count; i++) {
            copy[i] = Objects.requireNonNull(commands.get(i), "command");
        }
        return new GlCommandChunk(copy, count, null);
    }

    public int size() {
        return size;
    }

    public boolean isEmpty() {
        return size == 0;
    }

    public Object entryAt(final int index) {
        if (released.get()) {
            throw new IllegalStateException("[SSOptimizer] GlCommandChunk 已释放，禁止继续读取条目");
        }
        if (index < 0 || index >= size) {
            throw new IndexOutOfBoundsException("index=" + index + ", size=" + size);
        }
        return entries[index];
    }

    public boolean isReleased() {
        return released.get();
    }

    /** 仅在 {@code GlErrorProbe.COMMAND} 诊断模式下于提交阶段调用，原地包装一次性命令录制点。 */
    void wrapForCommandProbe() {
        if (released.get()) {
            return;
        }
        for (int i = 0; i < size; i++) {
            final Object entry = entries[i];
            if (entry instanceof GlCommand command
                    && command instanceof DiscardableGlCommand
                    && !(command instanceof MergedBatchCommand)) {
                entries[i] = new ProbeSiteCommand(command);
            }
        }
    }

    /** 切片内全部条目正常消费完毕后调用：清空引用并归还底层数组，幂等。 */
    public void releaseConsumed() {
        if (released.compareAndSet(false, true)) {
            clearAndRecycleArray(null);
        }
    }

    /** 提交失败或切片中止时释放切片内全部未消费条目，幂等。 */
    public void discardAll() {
        discardRemaining(0, null);
    }

    /** 提交失败或切片中止时释放切片内全部未消费条目，并将清理异常附加到主异常，幂等。 */
    public void discardAll(final Throwable primaryFailure) {
        discardRemaining(0, primaryFailure);
    }

    /**
     * 释放切片从 {@code startIndex} 起的全部未消费条目并清空归还底层数组，幂等。
     * 已消费的 {@code [0, startIndex)} 条目不会被重复释放。
     */
    public void discardRemaining(final int startIndex, final Throwable primaryFailure) {
        if (!released.compareAndSet(false, true)) {
            return;
        }
        try {
            final int from = Math.max(0, startIndex);
            for (int i = from; i < size; i++) {
                discardEntry(entries[i], primaryFailure);
            }
        } finally {
            clearAndRecycleArray(primaryFailure);
        }
    }

    private void clearAndRecycleArray(final Throwable primaryFailure) {
        if (size > 0) {
            Arrays.fill(entries, 0, size, null);
        }
        if (arrayRecycler != null) {
            try {
                arrayRecycler.accept(entries);
            } catch (Throwable recycleFailure) {
                if (primaryFailure != null && recycleFailure != primaryFailure) {
                    primaryFailure.addSuppressed(recycleFailure);
                }
                LOGGER.error("[SSOptimizer] 归还 GlCommandChunk 底层数组失败", recycleFailure);
            }
        }
    }

    private static void discardEntry(final Object entry, final Throwable primaryFailure) {
        if (entry instanceof CommandSegment segment) {
            try {
                segment.release();
            } catch (Throwable releaseFailure) {
                if (primaryFailure != null && releaseFailure != primaryFailure) {
                    primaryFailure.addSuppressed(releaseFailure);
                }
                LOGGER.error("[SSOptimizer] 释放未执行的 Flare2D CommandSegment 失败", releaseFailure);
            }
            return;
        }
        if (entry instanceof GlCommand command
                && ProbeSiteCommand.unwrap(command) instanceof DiscardableGlCommand owned) {
            try {
                owned.discard();
            } catch (Throwable discardFailure) {
                if (primaryFailure != null && discardFailure != primaryFailure) {
                    primaryFailure.addSuppressed(discardFailure);
                }
                LOGGER.error("[SSOptimizer] 归还未执行的 GL 命令资源失败", discardFailure);
            }
        }
    }
}
