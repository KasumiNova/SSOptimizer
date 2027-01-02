package github.kasuminova.stride;

import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.IntConsumer;

// 通过继承链构造 128 字节隔离带，避免 x86-64 相邻缓存行预取与 ARM64 128B 缓存行下的 False Sharing。
@SuppressWarnings({"checkstyle:OuterTypeFilename", "checkstyle:MultipleVariableDeclarations"})
abstract class SlotPad0 {

    @SuppressWarnings("unused")
    long p00, p01, p02, p03, p04, p05, p06, p07, p08, p09, p10, p11, p12, p13, p14, p15;

}

abstract class SlotDescriptorFields extends SlotPad0 {

    static final byte MODE_BATCH   = 1;
    static final byte MODE_INDEXED = 2;
    static final byte MODE_RANGES  = 3;

    byte                  mode;
    int                   count;
    int                   minGrain;
    long                  batchId;
    boolean               callerOffloaded;
    Runnable @Nullable [] tasks;
    @Nullable
    IntConsumer           indexedTask;
    @Nullable
    RangeConsumer         rangeTask;
    @Nullable
    Thread                callerThread;

}

@SuppressWarnings("checkstyle:MultipleVariableDeclarations")
abstract class SlotPad1 extends SlotDescriptorFields {

    @SuppressWarnings("unused")
    long p100, p101, p102, p103, p104, p105, p106, p107, p108, p109, p110, p111, p112, p113, p114, p115;

}

abstract class SlotCursorField extends SlotPad1 {

    /**
     * 高 32 位存批次世代号 epoch，低 32 位存当前已领取下标 cursor。
     */
    long epochAndCursor;

}

@SuppressWarnings("checkstyle:MultipleVariableDeclarations")
abstract class SlotPad2 extends SlotCursorField {

    @SuppressWarnings("unused")
    long p200, p201, p202, p203, p204, p205, p206, p207, p208, p209, p210, p211, p212, p213, p214, p215;

}

abstract class SlotRemainingField extends SlotPad2 { int remaining; }

@SuppressWarnings("checkstyle:MultipleVariableDeclarations")
abstract class SlotPad3 extends SlotRemainingField {

    @SuppressWarnings("unused")
    long p300, p301, p302, p303, p304, p305, p306, p307, p308, p309, p310, p311, p312, p313, p314, p315;

}

final class StrideBatchSlot extends SlotPad3 {

    static final VarHandle EPOCH_AND_CURSOR;
    static final VarHandle REMAINING;

    static {
        try {
            final MethodHandles.Lookup lookup = MethodHandles.lookup();
            EPOCH_AND_CURSOR = lookup.findVarHandle(SlotCursorField.class, "epochAndCursor", long.class);
            REMAINING = lookup.findVarHandle(SlotRemainingField.class, "remaining", int.class);
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final Object failureLock = new Object();

    private int @Nullable [] failedStarts;
    private int @Nullable [] failedEnds;

    private @Nullable Throwable @Nullable [] failedErrors;

    private int failureCount;

    static long packEpochCursor(final int epoch, final int cursor) {
        return (((long) epoch) << 32) | (cursor & 0xFFFFFFFFL);
    }

    static int unpackEpoch(final long packed) {
        return (int) (packed >>> 32);
    }

    static int unpackCursor(final long packed) {
        return (int) packed;
    }

    void prepareBatch(final int epoch,
                      final long batchId,
                      final byte mode,
                      final Runnable @Nullable [] tasks,
                      final @Nullable IntConsumer indexedTask,
                      final @Nullable RangeConsumer rangeTask,
                      final int count,
                      final int minGrain,
                      final Thread callerThread,
                      final boolean callerOffloaded) {
        // 先通过全序写将 epochAndCursor 置为无效，阻止历史延迟工作线程读取半更新描述符。
        EPOCH_AND_CURSOR.setVolatile(this, 0L);
        this.batchId = batchId;
        this.mode = mode;
        this.tasks = tasks;
        this.indexedTask = indexedTask;
        this.rangeTask = rangeTask;
        this.count = count;
        this.minGrain = minGrain;
        this.callerThread = callerThread;
        this.callerOffloaded = callerOffloaded;
        clearFailures();
        REMAINING.setOpaque(this, count);
        EPOCH_AND_CURSOR.setRelease(this, packEpochCursor(epoch, 0));
    }

    void clearDescriptorRefs() {
        this.tasks = null;
        this.indexedTask = null;
        this.rangeTask = null;
        this.callerThread = null;
        this.callerOffloaded = false;
    }

    void recordFailure(final int start, final int end, final Throwable error) {
        synchronized (failureLock) {
            if (failedStarts == null || failedEnds == null || failedErrors == null) {
                failedStarts = new int[4];
                failedEnds = new int[4];
                failedErrors = new @Nullable Throwable[4];
            } else if (failureCount == failedStarts.length) {
                final int nextCap = failedStarts.length * 2;
                failedStarts = Arrays.copyOf(failedStarts, nextCap);
                failedEnds = Arrays.copyOf(failedEnds, nextCap);
                failedErrors = Arrays.copyOf(failedErrors, nextCap);
            }
            failedStarts[failureCount] = start;
            failedEnds[failureCount] = end;
            failedErrors[failureCount] = error;
            failureCount++;
        }
    }

    int failureCount() {
        synchronized (failureLock) {
            return failureCount;
        }
    }

    int failedStart(final int index) {
        return Objects.requireNonNull(failedStarts)[index];
    }

    int failedEnd(final int index) {
        return Objects.requireNonNull(failedEnds)[index];
    }

    Throwable failedError(final int index) {
        return Objects.requireNonNull(Objects.requireNonNull(failedErrors)[index]);
    }

    void clearFailures() {
        if (failureCount == 0) {
            return;
        }
        synchronized (failureLock) {
            if (failedErrors != null) {
                Arrays.fill(failedErrors, 0, failureCount, null);
            }
            failureCount = 0;
        }
    }

}
