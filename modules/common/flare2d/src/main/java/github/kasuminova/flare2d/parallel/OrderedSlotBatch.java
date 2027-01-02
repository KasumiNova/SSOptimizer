package github.kasuminova.flare2d.parallel;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 有序逻辑槽位状态机：支持工作线程按任意完成顺序向各自独占槽位写入编码产物，
 * 并由主线程严格按槽位序号 {@code 0..slotCount-1} 发布或统一释放未移交产物。
 *
 * <p>线程模型约束：
 * <ul>
 * <li>槽位预留（{@link #reserve(int)} / {@link #reserveSlot()}）、读取发布与重置仅限主线程调用；</li>
 * <li>在 Stride 并行窗口内，每个槽位下标仅允许由唯一一个工作线程调用一次状态完结方法
 * （{@link #completeReady}、{@link #completeEmpty} 或 {@link #fail}）；</li>
 * <li>并行屏障结束后由 Stride 建立 happens-before 可见性，主线程无需加锁即可按序读取全部槽位。</li>
 * </ul>
 */
@ExperimentalFlareApi
public final class OrderedSlotBatch<T> {

    private static final System.Logger LOGGER           = System.getLogger(OrderedSlotBatch.class.getName());
    private static final int           INITIAL_CAPACITY = 32;

    private @Nullable SlotState[] states   = new @Nullable SlotState[INITIAL_CAPACITY];
    private @Nullable Object[]    payloads = new @Nullable Object[INITIAL_CAPACITY];
    private @Nullable Throwable[] failures = new @Nullable Throwable[INITIAL_CAPACITY];

    private int slotCount;

    public OrderedSlotBatch() {
    }

    public OrderedSlotBatch(final int initialCapacity) {
        final int cap = Math.max(1, initialCapacity);
        this.states = new @Nullable SlotState[cap];
        this.payloads = new @Nullable Object[cap];
        this.failures = new @Nullable Throwable[cap];
    }

    /**
     * 预留 1 个新的 {@link SlotState#PENDING} 槽位并返回其逻辑下标。
     */
    public int reserveSlot() {
        final int idx = slotCount;
        ensureCapacity(idx + 1);
        states[idx] = SlotState.PENDING;
        payloads[idx] = null;
        failures[idx] = null;
        slotCount = idx + 1;
        return idx;
    }

    /**
     * 一次性预留 {@code count} 个连续的 {@link SlotState#PENDING} 槽位，返回起始逻辑下标。
     */
    public int reserve(final int count) {
        if (count < 0) {
            throw new IllegalArgumentException("预留槽位数不能为负数: " + count);
        }
        if (count == 0) {
            return slotCount;
        }
        final int start = slotCount;
        final int end = start + count;
        ensureCapacity(end);
        Arrays.fill(states, start, end, SlotState.PENDING);
        Arrays.fill(payloads, start, end, null);
        Arrays.fill(failures, start, end, null);
        slotCount = end;
        return start;
    }

    /**
     * 将指定槽位从 {@link SlotState#PENDING} 转为 {@link SlotState#READY} 并存入非空编码产物。
     */
    public void completeReady(final int slotIndex, final T payload) {
        Objects.requireNonNull(payload, "payload");
        ensurePending(slotIndex);
        payloads[slotIndex] = payload;
        states[slotIndex] = SlotState.READY;
    }

    /**
     * 将指定槽位从 {@link SlotState#PENDING} 转为 {@link SlotState#EMPTY}。
     */
    public void completeEmpty(final int slotIndex) {
        ensurePending(slotIndex);
        payloads[slotIndex] = null;
        states[slotIndex] = SlotState.EMPTY;
    }

    /**
     * 将指定槽位从 {@link SlotState#PENDING} 转为 {@link SlotState#FAILED} 并记录根因异常。
     */
    public void fail(final int slotIndex, final Throwable failure) {
        Objects.requireNonNull(failure, "failure");
        ensurePending(slotIndex);
        payloads[slotIndex] = null;
        failures[slotIndex] = failure;
        states[slotIndex] = SlotState.FAILED;
    }

    /**
     * 将所有仍处于 {@link SlotState#PENDING} 的槽位标记为 {@link SlotState#CANCELLED}。
     */
    public void cancelPending() {
        for (int i = 0; i < slotCount; i++) {
            if (states[i] == SlotState.PENDING) {
                states[i] = SlotState.CANCELLED;
            }
        }
    }

    public int slotCount() {
        return slotCount;
    }

    public boolean isEmpty() {
        return slotCount == 0;
    }

    public SlotState state(final int slotIndex) {
        checkIndex(slotIndex);
        return Objects.requireNonNull(states[slotIndex]);
    }

    /**
     * 取出并移交 {@link SlotState#READY} 槽位的产物所有权（取出后内部槽位引用立即清空，防止二次释放）。
     * 若槽位非 {@link SlotState#READY} 或已被取出，返回 {@code null}。
     */
    @SuppressWarnings("unchecked")
    public @Nullable T takePayload(final int slotIndex) {
        checkIndex(slotIndex);
        if (states[slotIndex] != SlotState.READY) {
            return null;
        }
        final T payload = (T) payloads[slotIndex];
        payloads[slotIndex] = null;
        return payload;
    }

    /**
     * 查看槽位记录的失败异常；非 {@link SlotState#FAILED} 槽位返回 {@code null}。
     */
    public @Nullable Throwable failure(final int slotIndex) {
        checkIndex(slotIndex);
        return failures[slotIndex];
    }

    /**
     * 检查区间 {@code [startSlot, startSlot + count)} 中是否存在尚未被取出的 {@link SlotState#READY} 产物。
     */
    public boolean hasReadyInRange(final int startSlot, final int count) {
        final int end = (int) Math.min(slotCount, (long) startSlot + count);
        for (int i = Math.max(0, startSlot); i < end; i++) {
            if (states[i] == SlotState.READY && payloads[i] != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * 返回首个 {@link SlotState#FAILED} 槽位的下标；若无失败槽位返回 {@code -1}。
     */
    public int firstFailedSlot() {
        for (int i = 0; i < slotCount; i++) {
            if (states[i] == SlotState.FAILED) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 释放所有尚未通过 {@link #takePayload(int)} 移交的 {@link SlotState#READY} 产物，幂等。
     * 任何清理异常都会记入日志并在存在 {@code primaryFailure} 时挂接为 suppressed 异常。
     */
    @SuppressWarnings("unchecked")
    public void releaseRemaining(final @Nullable Consumer<? super T> releaser, final @Nullable Throwable primaryFailure) {
        if (slotCount == 0) {
            return;
        }
        for (int i = 0; i < slotCount; i++) {
            final T payload = (T) payloads[i];
            if (payload == null) {
                continue;
            }
            payloads[i] = null;
            if (releaser != null) {
                try {
                    releaser.accept(payload);
                } catch (Throwable releaseFailure) {
                    if (primaryFailure != null && releaseFailure != primaryFailure) {
                        primaryFailure.addSuppressed(releaseFailure);
                    }
                    LOGGER.log(System.Logger.Level.ERROR,
                            "[Flare2D] 释放未移交的逻辑槽位产物失败: slot=" + i, releaseFailure);
                }
            }
        }
    }

    /**
     * 清空全部槽位引用与计数供下一帧复用；若存在未移交的产物，先通过 {@code releaser} 安全释放。
     */
    public void reset(final @Nullable Consumer<? super T> releaser) {
        if (slotCount > 0) {
            releaseRemaining(releaser, null);
            Arrays.fill(states, 0, slotCount, null);
            Arrays.fill(failures, 0, slotCount, null);
            slotCount = 0;
        }
    }

    private void ensurePending(final int slotIndex) {
        checkIndex(slotIndex);
        final SlotState current = states[slotIndex];
        if (current != SlotState.PENDING) {
            throw new IllegalStateException(
                    "逻辑槽位 #" + slotIndex + " 已处于终态 " + current + "，禁止重复完结");
        }
    }

    private void checkIndex(final int slotIndex) {
        if (slotIndex < 0 || slotIndex >= slotCount) {
            throw new IndexOutOfBoundsException("slotIndex=" + slotIndex + ", slotCount=" + slotCount);
        }
    }

    private void ensureCapacity(final int required) {
        if (required <= states.length) {
            return;
        }
        int next = states.length;
        while (next < required) {
            next <<= 1;
        }
        states = Arrays.copyOf(states, next);
        payloads = Arrays.copyOf(payloads, next);
        failures = Arrays.copyOf(failures, next);
    }

}
