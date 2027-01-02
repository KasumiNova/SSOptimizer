package github.kasuminova.ssoptimizer.util.collection;

import org.jspecify.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * 固定槽位数量的弱引用租约池，槽位在归属对象被回收或超过租约时长未续期后自动回收复用。
 * 非线程安全，需由单线程或外部同步使用。
 */
public final class CellPool {

    public static final long STALE_NANOS = 1_000_000_000L;

    private final int          cellCount;
    private final LongSupplier clock;
    private final long         staleNanos;

    private final @Nullable WeakReference<Object>[] owners;

    private final long[] lastTouch;
    private boolean      exhaustionPending;

    public CellPool(final int cellCount, final LongSupplier clock) {
        this(cellCount, clock, STALE_NANOS);
    }

    @SuppressWarnings("unchecked")
    public CellPool(final int cellCount, final LongSupplier clock, final long staleNanos) {
        if (cellCount <= 0) {
            throw new IllegalArgumentException("cellCount 必须为正整数: " + cellCount);
        }
        if (staleNanos < 0) {
            throw new IllegalArgumentException("staleNanos 不能为负数: " + staleNanos);
        }
        this.cellCount = cellCount;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.staleNanos = staleNanos;
        this.owners = (@Nullable WeakReference<Object>[]) new @Nullable WeakReference<?>[cellCount];
        this.lastTouch = new long[cellCount];
    }

    public int cellCount() {
        return cellCount;
    }

    /**
     * 为归属对象申请一个空闲槽位；无可用槽位时返回 {@code -1} 并标记耗尽事件。
     */
    public int acquire(final Object owner) {
        Objects.requireNonNull(owner, "owner");
        final long now = clock.getAsLong();
        for (int cell = 0; cell < cellCount; cell++) {
            final WeakReference<Object> ref = owners[cell];
            if (ref != null && (ref.get() == null || now - lastTouch[cell] > staleNanos)) {
                owners[cell] = null;
                exhaustionPending = false;
            }
        }
        for (int cell = 0; cell < cellCount; cell++) {
            if (owners[cell] == null) {
                owners[cell] = new WeakReference<>(owner);
                lastTouch[cell] = now;
                return cell;
            }
        }
        exhaustionPending = true;
        return -1;
    }

    /**
     * 校验槽位仍归属指定对象并刷新最近访问时间；归属不匹配或下标越界时返回 {@code false}。
     */
    public boolean touch(final int cell, final @Nullable Object owner) {
        if (cell < 0 || cell >= cellCount || owner == null) {
            return false;
        }
        final WeakReference<Object> ref = owners[cell];
        if (ref == null || ref.get() != owner) {
            return false;
        }
        lastTouch[cell] = clock.getAsLong();
        return true;
    }

    /**
     * 读取并清除最近一次槽位耗尽标记。
     */
    public boolean pollExhaustionEvent() {
        final boolean event = exhaustionPending;
        exhaustionPending = false;
        return event;
    }

}
