package github.kasuminova.flare2d.memory;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 多段环形缓冲偏移与 Fence 生命周期分配状态机。
 *
 * <p>将总缓冲等分为 {@code segmentCount} 个连续段：段内按指定字节对齐顺序递增分配；
 * 剩余空间不足时封存当前段并插入 Fence，随后切入下一段并在覆写前等待并消费该段遗留的 Fence。
 * 单次请求超过单段容量或对齐后无法容纳时返回 {@link #OVERFLOW}；
 * 目标段 Fence 等待超时且未确认完成时返回 {@link #WAIT_TIMED_OUT}，不推进目标段写游标。
 *
 * @param <F> 每段绑定的同步 Fence 句柄类型
 */
@ExperimentalFlareApi
public final class RingOffsetAllocator<F> {

    /**
     * 请求长度超过单段可用空间时的返回标记。
     */
    public static final int OVERFLOW = -1;

    /**
     * 目标段 Fence 等待超时时的返回标记；调用方必须阻止覆写该持久缓冲区间。
     */
    public static final int WAIT_TIMED_OUT = -2;

    private final int segmentSizeBytes;
    private final int segmentCount;
    private final int totalSizeBytes;

    private final @Nullable Object[] segmentFences;

    private int currentSegment;
    private int cursorInSegment;

    public RingOffsetAllocator(final int segmentSizeBytes, final int segmentCount) {
        if (segmentSizeBytes <= 0) {
            throw new IllegalArgumentException("segmentSizeBytes 必须大于 0: " + segmentSizeBytes);
        }
        if (segmentCount < 1) {
            throw new IllegalArgumentException("segmentCount 必须大于等于 1: " + segmentCount);
        }
        final long total = (long) segmentSizeBytes * segmentCount;
        if (total > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("环形缓冲总字节数超过 int 上限: " + total);
        }
        this.segmentSizeBytes = segmentSizeBytes;
        this.segmentCount = segmentCount;
        this.totalSizeBytes = (int) total;
        this.segmentFences = new @Nullable Object[segmentCount];
    }

    public int segmentSizeBytes() {
        return segmentSizeBytes;
    }

    public int segmentCount() {
        return segmentCount;
    }

    public int totalSizeBytes() {
        return totalSizeBytes;
    }

    public int currentSegment() {
        return currentSegment;
    }

    public int cursorInSegment() {
        return cursorInSegment;
    }

    public boolean hasFence(final int segmentIndex) {
        if (segmentIndex < 0 || segmentIndex >= segmentCount) {
            throw new IndexOutOfBoundsException("segmentIndex 越界: " + segmentIndex);
        }
        return segmentFences[segmentIndex] != null;
    }

    /**
     * 按给定字节长度与对齐要求分配一段环形缓冲偏移（假定等待回调总能完成）。
     */
    public int allocate(final int byteLength,
                        final int alignment,
                        final Supplier<F> fenceCreator,
                        final Consumer<F> fenceWaiter) {
        Objects.requireNonNull(fenceWaiter, "fenceWaiter");
        return tryAllocate(byteLength, alignment, fenceCreator, fence -> {
            fenceWaiter.accept(fence);
            return true;
        });
    }

    /**
     * 按给定字节长度与对齐要求尝试分配一段环形缓冲偏移。
     *
     * @param  byteLength   请求分配的字节数，必须大于 0
     * @param  alignment    返回偏移的字节对齐要求，必须大于等于 1
     * @param  fenceCreator 切出已用段时生成 Fence 的工厂
     * @param  fenceWaiter  等待并释放目标段遗留 Fence 的回调，返回 {@code true} 表示 GPU 已完成，
     *                      返回 {@code false} 表示超时未确认完成，此时立即中止并返回 {@link #WAIT_TIMED_OUT}
     * @return              对齐后的字节偏移、{@link #OVERFLOW} 或 {@link #WAIT_TIMED_OUT}
     */
    public int tryAllocate(final int byteLength,
                           final int alignment,
                           final Supplier<F> fenceCreator,
                           final Predicate<F> fenceWaiter) {
        if (byteLength <= 0) {
            throw new IllegalArgumentException("byteLength 必须大于 0: " + byteLength);
        }
        if (alignment < 1) {
            throw new IllegalArgumentException("alignment 必须大于等于 1: " + alignment);
        }
        Objects.requireNonNull(fenceCreator, "fenceCreator");
        Objects.requireNonNull(fenceWaiter, "fenceWaiter");

        if (byteLength > segmentSizeBytes) {
            return OVERFLOW;
        }

        final int currentStart = currentSegment * segmentSizeBytes;
        final int currentEnd = currentStart + segmentSizeBytes;
        final int alignedInCurrent = alignUp(currentStart + cursorInSegment, alignment);
        if (alignedInCurrent >= currentStart && alignedInCurrent <= currentEnd - byteLength) {
            if (!consumeFenceIfPresent(currentSegment, fenceWaiter)) {
                return WAIT_TIMED_OUT;
            }
            cursorInSegment = (alignedInCurrent - currentStart) + byteLength;
            return alignedInCurrent;
        }

        final int nextSegment = (currentSegment + 1) % segmentCount;
        final int nextStart = nextSegment * segmentSizeBytes;
        final int nextEnd = nextStart + segmentSizeBytes;
        final int alignedInNext = alignUp(nextStart, alignment);
        if (alignedInNext < nextStart || alignedInNext > nextEnd - byteLength) {
            return OVERFLOW;
        }

        if (cursorInSegment > 0) {
            if (segmentCount == 1 && !consumeFenceIfPresent(currentSegment, fenceWaiter)) {
                return WAIT_TIMED_OUT;
            }
            segmentFences[currentSegment] = fenceCreator.get();
        }

        currentSegment = nextSegment;
        cursorInSegment = 0;
        if (!consumeFenceIfPresent(currentSegment, fenceWaiter)) {
            return WAIT_TIMED_OUT;
        }
        cursorInSegment = (alignedInNext - nextStart) + byteLength;
        return alignedInNext;
    }

    /**
     * 主动封存当前已写入数据的段并切换至下一段，供帧尾提交显式 Fence 使用。
     * 若当前段尚未写入任何字节则为空操作。
     */
    public void sealCurrentSegment(final Supplier<F> fenceCreator, final Consumer<F> fenceWaiter) {
        Objects.requireNonNull(fenceWaiter, "fenceWaiter");
        trySealCurrentSegment(fenceCreator, fence -> {
            fenceWaiter.accept(fence);
            return true;
        });
    }

    /**
     * 主动封存当前已写入数据的段并切换至下一段。
     *
     * @return 单段模式下等待前一个 Fence 超时返回 {@code false}，其余情况返回 {@code true}
     */
    public boolean trySealCurrentSegment(final Supplier<F> fenceCreator, final Predicate<F> fenceWaiter) {
        Objects.requireNonNull(fenceCreator, "fenceCreator");
        Objects.requireNonNull(fenceWaiter, "fenceWaiter");
        if (cursorInSegment == 0) {
            return true;
        }
        if (segmentCount == 1 && !consumeFenceIfPresent(currentSegment, fenceWaiter)) {
            return false;
        }
        segmentFences[currentSegment] = fenceCreator.get();
        currentSegment = (currentSegment + 1) % segmentCount;
        cursorInSegment = 0;
        return true;
    }

    /**
     * 直接清空游标与全部 Fence 引用，不触发释放回调（用于上下文重建后丢弃失效句柄）。
     */
    public void reset() {
        Arrays.fill(segmentFences, null);
        currentSegment = 0;
        cursorInSegment = 0;
    }

    /**
     * 释放全部尚未消费的 Fence 并重置分配器状态（用于有效上下文关闭清理）。
     */
    public void reset(final Consumer<F> fenceDisposer) {
        Objects.requireNonNull(fenceDisposer, "fenceDisposer");
        for (int i = 0; i < segmentCount; i++) {
            @SuppressWarnings("unchecked") final F fence = (F) segmentFences[i];
            segmentFences[i] = null;
            if (fence != null) {
                fenceDisposer.accept(fence);
            }
        }
        currentSegment = 0;
        cursorInSegment = 0;
    }

    private boolean consumeFenceIfPresent(final int segmentIndex, final Predicate<F> fenceWaiter) {
        @SuppressWarnings("unchecked") final F pending = (F) segmentFences[segmentIndex];
        if (pending == null) {
            return true;
        }
        segmentFences[segmentIndex] = null;
        return fenceWaiter.test(pending);
    }

    static int alignUp(final int value, final int alignment) {
        if (alignment <= 1) {
            return value;
        }
        final int remainder = value % alignment;
        if (remainder == 0) {
            return value;
        }
        final long aligned = (long) value + (alignment - remainder);
        return aligned > Integer.MAX_VALUE ? OVERFLOW : (int) aligned;
    }

}
