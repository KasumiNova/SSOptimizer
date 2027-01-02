package github.kasuminova.stride;

import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import java.util.function.IntConsumer;

@SuppressWarnings({"checkstyle:OuterTypeFilename", "checkstyle:MultipleVariableDeclarations"})
abstract class SchedPad0 {

    @SuppressWarnings("unused")
    long s00, s01, s02, s03, s04, s05, s06, s07, s08, s09, s10, s11, s12, s13, s14, s15;

}

abstract class SchedEpochField extends SchedPad0 {

    /**
     * 当前活跃批次世代号；0 表示当前无活跃批次。
     */
    int publishedEpoch;

}

@SuppressWarnings("checkstyle:MultipleVariableDeclarations")
abstract class SchedPad1 extends SchedEpochField {

    @SuppressWarnings("unused")
    long s100, s101, s102, s103, s104, s105, s106, s107, s108, s109, s110, s111, s112, s113, s114, s115;

}

abstract class SchedParkedMaskField extends SchedPad1 {

    /**
     * 64 位休眠工作线程位图：第 i 位为 1 表示 workers[i] 已登记进入休眠态。
     */
    long parkedMask;

}

@SuppressWarnings("checkstyle:MultipleVariableDeclarations")
abstract class SchedPad2 extends SchedParkedMaskField {

    @SuppressWarnings("unused")
    long s200, s201, s202, s203, s204, s205, s206, s207, s208, s209, s210, s211, s212, s213, s214, s215;

}

final class StrideSchedulerImpl extends SchedPad2 implements JobScheduler {

    private static final int  SLOT_COUNT        = 4;
    private static final int  SLOT_MASK         = SLOT_COUNT - 1;
    private static final int  CASCADE_FANOUT    = 2;
    private static final long CALLER_PARK_NANOS = 1_000_000L;

    private static final VarHandle PUBLISHED_EPOCH;
    private static final VarHandle PARKED_MASK;

    private static final StrideJfrEvents.StrideBatchEvent        BATCH_PROBE   = new StrideJfrEvents.StrideBatchEvent();
    private static final StrideJfrEvents.StrideBatchSummaryEvent SUMMARY_PROBE = new StrideJfrEvents.StrideBatchSummaryEvent();
    /**
     * 只读启用探针：JFR 关闭时避免每次调用 waitForCompletion 都新建 Event 对象。
     */
    private static final StrideJfrEvents.StrideWaitEvent         WAIT_PROBE    = new StrideJfrEvents.StrideWaitEvent();

    static {
        try {
            final MethodHandles.Lookup lookup = MethodHandles.lookup();
            PUBLISHED_EPOCH = lookup.findVarHandle(SchedEpochField.class, "publishedEpoch", int.class);
            PARKED_MASK = lookup.findVarHandle(SchedParkedMaskField.class, "parkedMask", long.class);
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final int    schedulerId;
    private final String name;
    private final int    workerCount;

    private final IdlePolicy      idlePolicy;
    private final FailurePolicy   failurePolicy;
    private final FailureObserver failureObserver;

    private final long workerSpinNanos;
    private final long callerSpinNanos;

    private final StrideBatchSlot[]    slots;
    private final StrideWorkerThread[] workers;

    private final StrideTagSummaryTable tagSummary = new StrideTagSummaryTable();

    private final AtomicBoolean       callerBusy = new AtomicBoolean();
    private volatile @Nullable Thread activeCallerThread;

    private int epochSequence;

    private volatile boolean quiesced;
    private volatile boolean closed;

    StrideSchedulerImpl(final String name,
                        final int workerCount,
                        final boolean daemon,
                        final IdlePolicy idlePolicy,
                        final FailurePolicy failurePolicy,
                        final FailureObserver failureObserver,
                        final long workerSpinNanos,
                        final long callerSpinNanos) {
        this.schedulerId = StrideTelemetryContext.nextSchedulerId();
        this.name = name;
        this.workerCount = workerCount;
        this.idlePolicy = idlePolicy;
        this.failurePolicy = failurePolicy;
        this.failureObserver = failureObserver;
        this.workerSpinNanos = workerSpinNanos;
        this.callerSpinNanos = callerSpinNanos;
        this.slots = new StrideBatchSlot[SLOT_COUNT];
        for (int i = 0; i < SLOT_COUNT; i++) {
            this.slots[i] = new StrideBatchSlot();
        }
        this.workers = new StrideWorkerThread[workerCount];
        for (int i = 0; i < workerCount; i++) {
            final StrideWorkerThread worker = new StrideWorkerThread(i, name + "-Worker-" + i);
            worker.setDaemon(daemon);
            this.workers[i] = worker;
            worker.start();
        }
    }

    @Override
    public void executeBatch(final Runnable[] tasks, final int count) {
        executeBatch(UNTAGGED, tasks, count);
    }

    @Override
    public void executeBatch(final @Nullable String tag, final Runnable[] tasks, final int count) {
        ensureOpen();
        if (count <= 0) {
            return;
        }
        Objects.requireNonNull(tasks, "tasks");
        if (count > tasks.length) {
            throw new IllegalArgumentException("count " + count + " exceeds tasks.length " + tasks.length);
        }
        if (count == 1 || isReentrantCall()) {
            for (int i = 0; i < count; i++) {
                final Runnable task = tasks[i];
                if (task == null) {
                    continue;
                }
                task.run();
                if (task instanceof Recyclable recyclable) {
                    try {
                        recyclable.recycle();
                    } catch (final Throwable recycleError) {
                        failureObserver.onRecycleFailure(name, i, recycleError);
                    }
                }
            }
            return;
        }
        dispatch(tag, StrideBatchSlot.MODE_BATCH, tasks, null, null, count, 1, null);
    }

    @Override
    public void executeIndexed(final int count, final IntConsumer task) {
        executeIndexed(UNTAGGED, count, task);
    }

    @Override
    public void executeIndexed(final @Nullable String tag, final int count, final IntConsumer task) {
        ensureOpen();
        if (count <= 0) {
            return;
        }
        Objects.requireNonNull(task, "task");
        if (count == 1 || isReentrantCall()) {
            for (int i = 0; i < count; i++) {
                task.accept(i);
            }
            return;
        }
        dispatch(tag, StrideBatchSlot.MODE_INDEXED, null, task, null, count, 1, null);
    }

    @Override
    public void executeRanges(final int count, final int minGrain, final RangeConsumer task) {
        executeRanges(UNTAGGED, count, minGrain, task);
    }

    @Override
    public void executeRanges(final @Nullable String tag, final int count, final int minGrain, final RangeConsumer task) {
        ensureOpen();
        if (count <= 0) {
            return;
        }
        if (minGrain < 1) {
            throw new IllegalArgumentException("minGrain must be >= 1, got " + minGrain);
        }
        Objects.requireNonNull(task, "task");
        if (count <= minGrain || isReentrantCall()) {
            task.accept(0, count);
            return;
        }
        dispatch(tag, StrideBatchSlot.MODE_RANGES, null, null, task, count, minGrain, null);
    }

    @Override
    public void executeWithCallerWork(final int count,
                                      final IntConsumer parallelTask,
                                      final @Nullable Runnable callerWork) {
        executeWithCallerWork(UNTAGGED, count, parallelTask, callerWork);
    }

    @Override
    public void executeWithCallerWork(final @Nullable String tag,
                                      final int count,
                                      final IntConsumer parallelTask,
                                      final @Nullable Runnable callerWork) {
        ensureOpen();
        if (count <= 0) {
            if (callerWork != null) {
                callerWork.run();
            }
            return;
        }
        Objects.requireNonNull(parallelTask, "parallelTask");
        if (callerWork == null) {
            executeIndexed(tag, count, parallelTask);
            return;
        }
        if (isReentrantCall() || workerCount <= 0) {
            for (int i = 0; i < count; i++) {
                parallelTask.accept(i);
            }
            callerWork.run();
            return;
        }
        dispatch(tag, StrideBatchSlot.MODE_INDEXED, null, parallelTask, null, count, 1, callerWork);
    }

    @Override
    public void flushTelemetrySummary(final long frameId) {
        if (!SUMMARY_PROBE.isEnabled()) {
            return;
        }
        tagSummary.flushToJfr(schedulerId, frameId);
    }

    @Override
    public void clearTelemetrySummary() {
        tagSummary.clear();
    }

    @Override
    public void quiesce() {
        quiesced = true;
    }

    @Override
    public boolean isWorkerThread() {
        final Thread current = Thread.currentThread();
        return current instanceof StrideWorkerThread worker && worker.owner() == this;
    }

    @Override
    public boolean isBatchActive() {
        return (int) PUBLISHED_EPOCH.getVolatile(this) != 0;
    }

    @Override
    public int parallelism() {
        return workerCount;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        flushTelemetrySummary(StrideTelemetryContext.MISSING_ID);
        closed = true;
        quiesced = true;
        PUBLISHED_EPOCH.setVolatile(this, 0);
        for (final StrideWorkerThread worker : workers) {
            LockSupport.unpark(worker);
        }
    }

    static int ceilDivPositive(final int value, final int divisor) {
        return ((value - 1) / divisor) + 1;
    }

    static int computeGuidedStep(final int count, final int pos, final int minGrain, final int totalParticipants) {
        final int remaining = count - pos;
        if (remaining <= minGrain) {
            return remaining;
        }
        final int targetChunks = Math.max(2, totalParticipants << 1);
        final int guided = remaining / targetChunks;
        return Math.max(minGrain, guided);
    }

    static int computeWakeBudget(final int desiredHelpers, final int activeWorkers, final int maxFanout) {
        final int needed = desiredHelpers - activeWorkers;
        if (needed <= 0 || maxFanout <= 0) {
            return 0;
        }
        return Math.min(needed, maxFanout);
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("JobScheduler [" + name + "] is closed");
        }
    }

    private int nextEpoch() {
        int next = ++epochSequence;
        if (next == 0) {
            next = ++epochSequence;
        }
        return next;
    }

    private boolean isReentrantCall() {
        final Thread current = Thread.currentThread();
        return (current instanceof StrideWorkerThread worker && worker.owner() == this)
                || activeCallerThread == current;
    }

    private void dispatch(final @Nullable String tag,
                          final byte mode,
                          final Runnable @Nullable [] tasks,
                          final @Nullable IntConsumer indexedTask,
                          final @Nullable RangeConsumer rangeTask,
                          final int count,
                          final int minGrain,
                          final @Nullable Runnable callerWork) {
        if (!callerBusy.compareAndSet(false, true)) {
            throw new IllegalStateException("JobScheduler [" + name + "] does not support concurrent external dispatch");
        }
        final Thread callerThread = Thread.currentThread();
        activeCallerThread = callerThread;
        final long batchId = StrideTelemetryContext.nextBatchId();
        final long parentBatchId = StrideTelemetryContext.pushBatchId(batchId);
        final boolean recordBatch = BATCH_PROBE.isEnabled();
        final boolean recordSummary = SUMMARY_PROBE.isEnabled();
        final String resolvedTag = (recordBatch || recordSummary)
                ? StrideTagSummaryTable.normalizeTag(tag)
                : UNTAGGED;
        final StrideJfrEvents.StrideBatchEvent batchEvent;
        if (recordBatch) {
            batchEvent = new StrideJfrEvents.StrideBatchEvent();
            batchEvent.schedulerId = schedulerId;
            batchEvent.batchId = batchId;
            batchEvent.parentBatchId = parentBatchId;
            batchEvent.tag = resolvedTag;
            batchEvent.taskCount = count;
            batchEvent.workerCount = workerCount;
            batchEvent.begin();
        } else {
            batchEvent = null;
        }
        final long summaryStartNs = recordSummary ? System.nanoTime() : 0L;
        String outcome = "COMPLETED";
        boolean completed = false;
        StrideBatchSlot slot = null;
        try {
            final int epoch = nextEpoch();
            slot = slots[epoch & SLOT_MASK];
            final boolean callerOffloaded = callerWork != null;
            slot.prepareBatch(epoch, batchId, mode, tasks, indexedTask, rangeTask, count, minGrain, callerThread, callerOffloaded);
            if (quiesced) {
                quiesced = false;
            }
            // setVolatile 建立与工作线程 parkedMask 登记之间的全序栅栏，杜绝漏唤醒。
            PUBLISHED_EPOCH.setVolatile(this, epoch);

            final int workUnits = minGrain <= 1 ? count : ceilDivPositive(count, minGrain);
            final int desiredHelpers = callerOffloaded
                    ? Math.min(workerCount, workUnits)
                    : Math.min(workerCount, workUnits - 1);
            if (desiredHelpers > 0) {
                wakeNeededWorkers(desiredHelpers, CASCADE_FANOUT, false);
            }

            Throwable callerFailure = null;
            try {
                if (callerWork != null) {
                    try {
                        callerWork.run();
                    } catch (final Throwable t) {
                        callerFailure = t;
                    }
                }
                try {
                    drainSlot(slot, epoch, false);
                    waitForCompletion(slot, batchId);
                    completed = true;
                } catch (final Throwable waitFailure) {
                    if (callerFailure != null) {
                        callerFailure.addSuppressed(waitFailure);
                    } else {
                        throw waitFailure;
                    }
                }
            } finally {
                PUBLISHED_EPOCH.setRelease(this, 0);
            }

            if (callerFailure != null) {
                final int workerFailures = slot.failureCount();
                for (int i = 0; i < workerFailures; i++) {
                    final Throwable workerError = slot.failedError(i);
                    if (workerError != null && workerError != callerFailure) {
                        callerFailure.addSuppressed(workerError);
                    }
                }
                throw rethrowUnchecked(callerFailure);
            }

            if (slot.failureCount() > 0) {
                outcome = "RECOVERED_RERUN";
            }
            handleFailures(slot, mode, tasks, indexedTask, rangeTask);
        } catch (final Throwable t) {
            outcome = "FAILED";
            throw t;
        } finally {
            if (batchEvent != null) {
                batchEvent.outcome = outcome;
                batchEvent.end();
                if (batchEvent.shouldCommit()) {
                    batchEvent.commit();
                }
            }
            if (recordSummary) {
                final long elapsedNs = Math.max(0L, System.nanoTime() - summaryStartNs);
                if (tagSummary.record(resolvedTag, count, elapsedNs)) {
                    tagSummary.flushToJfr(schedulerId, StrideTelemetryContext.MISSING_ID);
                }
            }
            StrideTelemetryContext.popBatchId(parentBatchId);
            if (completed && slot != null) {
                // 先作废 epochAndCursor 再清空业务引用，避免延迟工作线程读到已清空描述符。
                StrideBatchSlot.EPOCH_AND_CURSOR.setVolatile(slot, 0L);
                slot.clearFailures();
                slot.clearDescriptorRefs();
            }
            activeCallerThread = null;
            callerBusy.set(false);
        }
    }

    private static RuntimeException rethrowUnchecked(final Throwable failure) {
        if (failure instanceof RuntimeException runtime) {
            return runtime;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        return new RuntimeException(failure);
    }

    private boolean drainSlot(final StrideBatchSlot slot, final int epoch, final boolean onWorker) {
        long cur = (long) StrideBatchSlot.EPOCH_AND_CURSOR.getAcquire(slot);
        if (StrideBatchSlot.unpackEpoch(cur) != epoch) {
            return false;
        }
        final byte mode = slot.mode;
        final int count = slot.count;
        final int minGrain = slot.minGrain;
        final long batchId = slot.batchId;
        final Runnable @Nullable [] tasks = slot.tasks;
        final @Nullable IntConsumer indexedTask = slot.indexedTask;
        final @Nullable RangeConsumer rangeTask = slot.rangeTask;
        final @Nullable Thread callerThread = slot.callerThread;
        // 复核 epoch 与游标，确认读取到的描述符属于当前有效批次而非回绕后正在清理的槽位。
        if (StrideBatchSlot.unpackEpoch((long) StrideBatchSlot.EPOCH_AND_CURSOR.getAcquire(slot)) != epoch) {
            return false;
        }
        if (StrideBatchSlot.unpackCursor(cur) >= count) {
            return false;
        }
        final int totalParticipants = workerCount + 1;
        final int totalUnits = mode == StrideBatchSlot.MODE_RANGES
                ? ceilDivPositive(count, minGrain)
                : count;
        final int desiredHelpers = slot.callerOffloaded
                ? Math.min(workerCount, totalUnits)
                : Math.min(workerCount, totalUnits - 1);

        final StrideJfrEvents.StrideSliceEvent sliceEvent = new StrideJfrEvents.StrideSliceEvent();
        final boolean recordSlice = sliceEvent.isEnabled();
        if (recordSlice) {
            sliceEvent.batchId = batchId;
            sliceEvent.kind = onWorker ? "WORKER" : "CALLER";
            sliceEvent.begin();
        }
        final long previousWorkerBatch = onWorker
                ? StrideTelemetryContext.pushBatchId(batchId)
                : StrideTelemetryContext.MISSING_ID;

        int localCompleted = 0;
        boolean executedAny = false;
        try {
            while (true) {
                if (StrideBatchSlot.unpackEpoch(cur) != epoch) {
                    break;
                }
                final int pos = StrideBatchSlot.unpackCursor(cur);
                if (pos >= count) {
                    break;
                }
                final int step = mode == StrideBatchSlot.MODE_RANGES
                        ? computeGuidedStep(count, pos, minGrain, totalParticipants)
                        : 1;
                final int end = Math.min(count, pos + step);
                final long next = StrideBatchSlot.packEpochCursor(epoch, end);
                final long witness = (long) StrideBatchSlot.EPOCH_AND_CURSOR.compareAndExchangeAcquire(slot, cur, next);
                if (witness != cur) {
                    cur = witness;
                    continue;
                }
                executedAny = true;

                try {
                    // 工作线程确认仍有未领取任务且活跃线程不足时级联唤醒下一级，避免主线程承担全部 unpark 延迟。
                    if (onWorker && end < count && ((long) PARKED_MASK.getOpaque(this) != 0L)) {
                        final int left = count - end;
                        final int remainingUnits = mode == StrideBatchSlot.MODE_RANGES
                                ? ceilDivPositive(left, minGrain)
                                : left;
                        if (remainingUnits > 0) {
                            wakeNeededWorkers(desiredHelpers, Math.min(remainingUnits, CASCADE_FANOUT), true);
                        }
                    }

                    executeClaimed(slot, mode, tasks, indexedTask, rangeTask, pos, end, onWorker);
                } finally {
                    localCompleted += (end - pos);
                }
                cur = (long) StrideBatchSlot.EPOCH_AND_CURSOR.getAcquire(slot);
            }
        } finally {
            if (onWorker) {
                StrideTelemetryContext.popBatchId(previousWorkerBatch);
            }
            if (localCompleted > 0) {
                final int after = (int) StrideBatchSlot.REMAINING.getAndAdd(slot, -localCompleted) - localCompleted;
                if (after == 0 && callerThread != null && callerThread != Thread.currentThread()) {
                    LockSupport.unpark(callerThread);
                }
            }
            if (recordSlice && executedAny) {
                sliceEvent.workCount = localCompleted;
                sliceEvent.result = "COMPLETED";
                sliceEvent.end();
                if (sliceEvent.shouldCommit()) {
                    sliceEvent.commit();
                }
            }
        }
        return executedAny;
    }

    private void executeClaimed(final StrideBatchSlot slot,
                                final byte mode,
                                final Runnable @Nullable [] tasks,
                                final @Nullable IntConsumer indexedTask,
                                final @Nullable RangeConsumer rangeTask,
                                final int start,
                                final int end,
                                final boolean onWorker) {
        if (mode == StrideBatchSlot.MODE_RANGES) {
            final RangeConsumer nonNullRangeTask = Objects.requireNonNull(rangeTask);
            try {
                nonNullRangeTask.accept(start, end);
            } catch (final Throwable t) {
                slot.recordFailure(start, end, t);
                notifyTaskFailureSafely(onWorker, start, t);
            }
            return;
        }
        if (mode == StrideBatchSlot.MODE_INDEXED) {
            final IntConsumer nonNullIndexedTask = Objects.requireNonNull(indexedTask);
            for (int idx = start; idx < end; idx++) {
                try {
                    nonNullIndexedTask.accept(idx);
                } catch (final Throwable t) {
                    slot.recordFailure(idx, idx + 1, t);
                    notifyTaskFailureSafely(onWorker, idx, t);
                }
            }
            return;
        }
        final Runnable[] nonNullTasks = Objects.requireNonNull(tasks);
        for (int idx = start; idx < end; idx++) {
            final Runnable runnable = nonNullTasks[idx];
            if (runnable == null) {
                continue;
            }
            boolean success = false;
            try {
                runnable.run();
                success = true;
            } catch (final Throwable t) {
                slot.recordFailure(idx, idx + 1, t);
                notifyTaskFailureSafely(onWorker, idx, t);
            } finally {
                if (success && runnable instanceof Recyclable recyclable) {
                    try {
                        recyclable.recycle();
                    } catch (final Throwable recycleError) {
                        notifyRecycleFailureSafely(idx, recycleError);
                    }
                }
            }
        }
    }

    private void notifyTaskFailureSafely(final boolean onWorker, final int taskIndex, final Throwable error) {
        try {
            failureObserver.onTaskFailure(name, onWorker, taskIndex, error);
        } catch (final Throwable observerError) {
            error.addSuppressed(observerError);
        }
    }

    private void notifyRecycleFailureSafely(final int taskIndex, final Throwable recycleError) {
        try {
            failureObserver.onRecycleFailure(name, taskIndex, recycleError);
        } catch (final Throwable observerError) {
            recycleError.addSuppressed(observerError);
            System.err.println("[Stride][" + name + "] FailureObserver.onRecycleFailure threw for task "
                    + taskIndex + ": " + observerError);
        }
    }

    private void waitForCompletion(final StrideBatchSlot slot, final long batchId) {
        int remaining = (int) StrideBatchSlot.REMAINING.getAcquire(slot);
        if (remaining == 0) {
            return;
        }
        if (callerSpinNanos > 0L) {
            final StrideJfrEvents.StrideWaitEvent spinEvent = WAIT_PROBE.isEnabled() ? new StrideJfrEvents.StrideWaitEvent() : null;
            if (spinEvent != null) {
                spinEvent.batchId = batchId;
                spinEvent.kind = "CALLER_SPIN";
                spinEvent.begin();
            }
            final long spinStart = System.nanoTime();
            int spins = 0;
            while (true) {
                remaining = (int) StrideBatchSlot.REMAINING.getAcquire(slot);
                if (remaining == 0) {
                    break;
                }
                if ((++spins & 15) == 0 && System.nanoTime() - spinStart >= callerSpinNanos) {
                    break;
                }
                Thread.onSpinWait();
            }
            final boolean satisfied = remaining == 0;
            if (spinEvent != null) {
                spinEvent.workCount = spins;
                spinEvent.result = satisfied ? "SATISFIED" : "TIMED_OUT";
                spinEvent.end();
                if (spinEvent.shouldCommit()) {
                    spinEvent.commit();
                }
            }
            if (satisfied) {
                return;
            }
        }
        if (remaining != 0) {
            final StrideJfrEvents.StrideWaitEvent parkEvent = WAIT_PROBE.isEnabled() ? new StrideJfrEvents.StrideWaitEvent() : null;
            if (parkEvent != null) {
                parkEvent.batchId = batchId;
                parkEvent.kind = "CALLER_PARK";
                parkEvent.begin();
            }
            int parks = 0;
            String parkResult = "SATISFIED";
            try {
                while ((int) StrideBatchSlot.REMAINING.getAcquire(slot) != 0) {
                    parks++;
                    LockSupport.parkNanos(this, CALLER_PARK_NANOS);
                    if (Thread.interrupted()) {
                        parkResult = "INTERRUPTED";
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("JobScheduler [" + name + "] interrupted while waiting for batch");
                    }
                }
            } finally {
                if (parkEvent != null) {
                    parkEvent.workCount = parks;
                    parkEvent.result = parkResult;
                    parkEvent.end();
                    if (parkEvent.shouldCommit()) {
                        parkEvent.commit();
                    }
                }
            }
        }
    }

    private void handleFailures(final StrideBatchSlot slot,
                                final byte mode,
                                final Runnable @Nullable [] tasks,
                                final @Nullable IntConsumer indexedTask,
                                final @Nullable RangeConsumer rangeTask) {
        final int failureCount = slot.failureCount();
        if (failureCount == 0) {
            return;
        }
        if (failurePolicy == FailurePolicy.FAIL_FAST) {
            final List<Throwable> errors = new ArrayList<>(failureCount);
            for (int i = 0; i < failureCount; i++) {
                errors.add(slot.failedError(i));
            }
            throw buildPropagatedFailure(failureCount, errors, false);
        }

        final List<Throwable> rerunFailures = new ArrayList<>(failureCount);
        for (int i = 0; i < failureCount; i++) {
            final int start = slot.failedStart(i);
            final int end = slot.failedEnd(i);
            try {
                if (mode == StrideBatchSlot.MODE_RANGES) {
                    Objects.requireNonNull(rangeTask).accept(start, end);
                } else if (mode == StrideBatchSlot.MODE_INDEXED) {
                    Objects.requireNonNull(indexedTask).accept(start);
                } else {
                    final Runnable runnable = Objects.requireNonNull(tasks)[start];
                    if (runnable != null) {
                        runnable.run();
                        if (runnable instanceof Recyclable recyclable) {
                            try {
                                recyclable.recycle();
                            } catch (final Throwable recycleError) {
                                failureObserver.onRecycleFailure(name, start, recycleError);
                            }
                        }
                    }
                }
            } catch (final Throwable t) {
                rerunFailures.add(t);
            }
        }
        if (!rerunFailures.isEmpty()) {
            throw buildPropagatedFailure(failureCount, rerunFailures, true);
        }
        failureObserver.onRerunRecovered(name, failureCount, slot.failedError(0));
    }

    private RuntimeException buildPropagatedFailure(final int totalFailed,
                                                    final List<Throwable> errors,
                                                    final boolean rerun) {
        final String msg = rerun
                ? "[" + name + "] Parallel batch failed (" + totalFailed + " task(s), " + errors.size() + " rerun failed)"
                : "[" + name + "] Parallel batch failed (" + totalFailed + " task(s))";
        final RuntimeException propagated = new RuntimeException(msg, errors.get(0));
        for (int i = 1; i < errors.size(); i++) {
            propagated.addSuppressed(errors.get(i));
        }
        return propagated;
    }

    private void wakeNeededWorkers(final int desiredHelpers, final int maxFanout, final boolean onWorker) {
        int woken = 0;
        while (woken < maxFanout) {
            final long mask = onWorker
                    ? (long) PARKED_MASK.getOpaque(this)
                    : (long) PARKED_MASK.getVolatile(this);
            if (mask == 0L) {
                return;
            }
            final int activeWorkers = workerCount - Long.bitCount(mask);
            final int budget = computeWakeBudget(desiredHelpers, activeWorkers, maxFanout - woken);
            if (budget <= 0) {
                return;
            }
            final int idx = Long.numberOfTrailingZeros(mask);
            final long bit = 1L << idx;
            if (PARKED_MASK.compareAndSet(this, mask, mask & ~bit)) {
                LockSupport.unpark(workers[idx]);
                woken++;
            }
        }
    }

    private boolean hasClaimableBatch() {
        final int epoch = (int) PUBLISHED_EPOCH.getAcquire(this);
        if (epoch == 0) {
            return false;
        }
        final StrideBatchSlot slot = slots[epoch & SLOT_MASK];
        final long cur = (long) StrideBatchSlot.EPOCH_AND_CURSOR.getAcquire(slot);
        if (StrideBatchSlot.unpackEpoch(cur) != epoch) {
            return false;
        }
        final int count = slot.count;
        if (StrideBatchSlot.unpackEpoch((long) StrideBatchSlot.EPOCH_AND_CURSOR.getAcquire(slot)) != epoch) {
            return false;
        }
        return StrideBatchSlot.unpackCursor(cur) < count;
    }

    private final class StrideWorkerThread extends Thread {

        private final long bit;

        private final StrideWorkerSpinGate spinGate = new StrideWorkerSpinGate();

        StrideWorkerThread(final int index, final String threadName) {
            super(threadName);
            this.bit = 1L << index;
        }

        StrideSchedulerImpl owner() {
            return StrideSchedulerImpl.this;
        }

        @Override
        public void run() {
            while (!closed) {
                final int epoch = (int) PUBLISHED_EPOCH.getAcquire(StrideSchedulerImpl.this);
                if (epoch != 0) {
                    final StrideBatchSlot slot = slots[epoch & SLOT_MASK];
                    if (drainSlot(slot, epoch, true)) {
                        spinGate.recordWorkExecuted();
                        continue;
                    }
                }
                awaitWork();
            }
        }

        private void awaitWork() {
            if (idlePolicy != IdlePolicy.PARKING && workerSpinNanos > 0L && !quiesced) {
                final boolean allowSpin = idlePolicy == IdlePolicy.SPIN_YIELD || spinGate.consumeSpinAllowance();
                if (allowSpin) {
                    final long spinStart = System.nanoTime();
                    int spins = 0;
                    while (!closed && !quiesced) {
                        if (hasClaimableBatch()) {
                            spinGate.recordSpinHit();
                            return;
                        }
                        if ((++spins & 15) == 0 && System.nanoTime() - spinStart >= workerSpinNanos) {
                            break;
                        }
                        Thread.onSpinWait();
                    }
                    if (idlePolicy == IdlePolicy.SPIN_YIELD && !closed && !quiesced) {
                        for (int y = 0; y < 2; y++) {
                            Thread.yield();
                            if (hasClaimableBatch()) {
                                spinGate.recordSpinHit();
                                return;
                            }
                        }
                    }
                    spinGate.recordSpinTimedOut();
                }
            } else {
                spinGate.consumeSpinAllowance();
            }

            if (closed) {
                return;
            }
            // 先通过原子位或登记休眠位，再二次检查活跃批次，与主线程 setVolatile(publishedEpoch) 形成 Dekker 全序。
            PARKED_MASK.getAndBitwiseOr(StrideSchedulerImpl.this, bit);
            if (closed || hasClaimableBatch()) {
                PARKED_MASK.getAndBitwiseAnd(StrideSchedulerImpl.this, ~bit);
                return;
            }
            final StrideJfrEvents.StrideWaitEvent parkEvent = WAIT_PROBE.isEnabled() ? new StrideJfrEvents.StrideWaitEvent() : null;
            if (parkEvent != null) {
                parkEvent.batchId = StrideTelemetryContext.MISSING_ID;
                parkEvent.kind = "WORKER_PARK";
                parkEvent.begin();
            }
            LockSupport.park(StrideSchedulerImpl.this);
            if (parkEvent != null) {
                parkEvent.workCount = 1;
                parkEvent.result = closed ? "CLOSED" : "WOKEN";
                parkEvent.end();
                if (parkEvent.shouldCommit()) {
                    parkEvent.commit();
                }
            }
            // 清除工作线程的意外中断标记，避免未关闭前 park 退化为忙等循环。
            if (!closed && Thread.interrupted()) {
                Thread.onSpinWait();
            }
            if (((long) PARKED_MASK.getOpaque(StrideSchedulerImpl.this) & bit) != 0L) {
                PARKED_MASK.getAndBitwiseAnd(StrideSchedulerImpl.this, ~bit);
            }
        }

    }

}
