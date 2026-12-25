package github.kasuminova.ssoptimizer.common.concurrent;

import org.apache.log4j.Logger;
import org.jctools.queues.MpscUnboundedArrayQueue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.IntConsumer;

/**
 * 面向单帧 CPU 并行任务的执行器，仅限主线程投递并等待屏障。
 * 支持两类投递方式：
 * 1. {@link #executeBatch(Runnable[], int)} 与 {@link #executeIndexed(int, IntConsumer)}：
 *    基于共享原子下标的动态领取，主线程在等待全部完成之前与工作线程共同消费任务；
 * 2. {@link #submit(Runnable, Object)} 与 {@link #awaitAll()}：
 *    按工作线程 MPSC 队列投递，相同 {@code stripeKey} 在同一工作线程串行执行。
 * 工作线程空闲时短自旋以覆盖帧内多屏障间隔，仅当从休眠态通过 CAS 转为运行态时调用 {@link LockSupport#unpark}。
 * 工作线程上失败的任务保留现场，由主线程串行重跑一次后汇总异常。
 */
public final class FrameParallelExecutor {
    private static final Logger LOGGER = Logger.getLogger(FrameParallelExecutor.class);
    private static final long RERUN_WARN_INTERVAL_MS = 5_000L;
    private static final long WORKER_SPIN_NANOS = 250_000L;
    private static final long CALLER_SPIN_NANOS = 100_000L;
    private static final long CALLER_PARK_NANOS = 1_000_000L;

    private static final int STATE_RUNNING = 0;
    private static final int STATE_SPINNING = 1;
    private static final int STATE_PARKED = 2;

    private final String poolName;
    private final WorkerThread[] workers;
    private final AtomicInteger roundRobin = new AtomicInteger();
    private final AtomicInteger pending = new AtomicInteger();
    private final Object failureLock = new Object();
    private final List<TaskFailure> failures = new ArrayList<>();
    private final AtomicLong lastRerunWarnMs = new AtomicLong();

    private volatile Thread awaitingThread;
    private volatile BatchState activeBatch;

    public FrameParallelExecutor(final String poolName, final int threadCount) {
        if (threadCount < 1) {
            throw new IllegalArgumentException("threadCount must be >= 1, got " + threadCount);
        }
        this.poolName = poolName;
        this.workers = new WorkerThread[threadCount];
        for (int i = 0; i < threadCount; i++) {
            this.workers[i] = new WorkerThread("SSOptimizer-" + poolName + "-Worker-" + i);
            this.workers[i].setDaemon(true);
            this.workers[i].start();
        }
    }

    public void submit(final Runnable task, final Object stripeKey) {
        final int idx;
        if (stripeKey != null) {
            idx = (System.identityHashCode(stripeKey) & 0x7fffffff) % workers.length;
        } else {
            idx = (roundRobin.getAndIncrement() & 0x7fffffff) % workers.length;
        }
        pending.incrementAndGet();
        final WorkerThread worker = workers[idx];
        worker.queue.offer(task);
        worker.wakeUp();
    }

    public void awaitAll() {
        waitForPendingZero();
        final List<TaskFailure> snapshot;
        synchronized (failureLock) {
            if (failures.isEmpty()) {
                return;
            }
            snapshot = new ArrayList<>(failures);
            failures.clear();
        }
        // 失败任务可能已产生部分副作用，主线程仅按失败顺序重跑一次，重跑失败则汇总抛出。
        final List<Throwable> rerunFailures = new ArrayList<>(snapshot.size());
        for (final TaskFailure failure : snapshot) {
            try {
                failure.task.run();
            } catch (final Throwable t) {
                rerunFailures.add(t);
            }
        }
        if (!rerunFailures.isEmpty()) {
            throw buildPropagatedFailure(snapshot.size(), rerunFailures);
        }
        logRerunWarn(snapshot.size(), snapshot.get(0).error);
    }

    /**
     * 动态并行执行 {@code tasks[0..count-1]}，主线程同时参与领取剩余任务并在返回前等待全部完成。
     */
    public void executeBatch(final Runnable[] tasks, final int count) {
        if (count <= 0) {
            return;
        }
        if (count > tasks.length) {
            throw new IllegalArgumentException("count " + count + " exceeds tasks.length " + tasks.length);
        }
        if (count == 1 || isWorkerThread()) {
            for (int i = 0; i < count; i++) {
                final Runnable task = tasks[i];
                if (task == null) {
                    continue;
                }
                task.run();
                if (task instanceof PooledTask pooled) {
                    pooled.recycle();
                }
            }
            return;
        }
        runDynamicBatch(new BatchState(tasks, null, count, Thread.currentThread()));
    }

    /**
     * 动态并行执行下标区间 {@code [0, count)}，主线程同时参与领取剩余下标并在返回前等待全部完成。
     */
    public void executeIndexed(final int count, final IntConsumer task) {
        if (count <= 0) {
            return;
        }
        if (task == null) {
            throw new IllegalArgumentException("task must not be null");
        }
        if (count == 1 || isWorkerThread()) {
            for (int i = 0; i < count; i++) {
                task.accept(i);
            }
            return;
        }
        runDynamicBatch(new BatchState(null, task, count, Thread.currentThread()));
    }

    private void runDynamicBatch(final BatchState batch) {
        this.activeBatch = batch;
        try {
            wakeWorkersForBatch(batch.count - 1);
            drainBatch(batch, false);
            waitForBatchCompletion(batch);
        } finally {
            this.activeBatch = null;
        }
        handleBatchFailures(batch);
    }

    private void wakeWorkersForBatch(final int desiredWorkers) {
        if (desiredWorkers <= 0) {
            return;
        }
        final int target = Math.min(workers.length, desiredWorkers);
        int awake = 0;
        for (int i = 0; i < workers.length && awake < target; i++) {
            final WorkerThread worker = workers[i];
            final int s = worker.state.get();
            if (s == STATE_SPINNING) {
                awake++;
            } else if (s == STATE_PARKED && worker.wakeUp()) {
                awake++;
            }
        }
    }

    private void drainBatch(final BatchState batch, final boolean onWorker) {
        while (true) {
            final int idx = batch.nextIndex.getAndIncrement();
            if (idx >= batch.count) {
                return;
            }
            boolean success = false;
            final Runnable runnable = batch.tasks != null ? batch.tasks[idx] : null;
            try {
                if (batch.tasks != null) {
                    if (runnable != null) {
                        runnable.run();
                    }
                } else {
                    batch.indexedTask.accept(idx);
                }
                success = true;
            } catch (final Throwable t) {
                if (onWorker) {
                    LOGGER.error("[SSOptimizer] " + poolName + " batch task failed at index " + idx, t);
                    batch.recordWorkerFailure(idx, t);
                } else {
                    batch.recordCallerFailure(t);
                }
            } finally {
                if (success && runnable instanceof PooledTask pooled) {
                    pooled.recycle();
                }
                if (batch.remaining.decrementAndGet() == 0) {
                    LockSupport.unpark(batch.callerThread);
                }
            }
        }
    }

    private void waitForBatchCompletion(final BatchState batch) {
        if (batch.remaining.get() == 0) {
            return;
        }
        final long spinStart = System.nanoTime();
        int spins = 0;
        while (batch.remaining.get() != 0) {
            if ((++spins & 31) == 0 && System.nanoTime() - spinStart >= CALLER_SPIN_NANOS) {
                break;
            }
            Thread.onSpinWait();
        }
        while (batch.remaining.get() != 0) {
            LockSupport.parkNanos(CALLER_PARK_NANOS);
            if (Thread.interrupted()) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("[SSOptimizer] " + poolName + " executeBatch interrupted");
            }
        }
    }

    private void handleBatchFailures(final BatchState batch) {
        final List<BatchFailure> workerFailures;
        final List<Throwable> callerFailures;
        synchronized (batch.failureLock) {
            workerFailures = batch.workerFailures;
            callerFailures = batch.callerFailures;
        }
        if ((workerFailures == null || workerFailures.isEmpty())
                && (callerFailures == null || callerFailures.isEmpty())) {
            return;
        }
        final int workerFailureCount = workerFailures != null ? workerFailures.size() : 0;
        final int callerFailureCount = callerFailures != null ? callerFailures.size() : 0;
        final List<Throwable> rerunFailures = new ArrayList<>(workerFailureCount + callerFailureCount);
        if (workerFailures != null) {
            for (final BatchFailure failure : workerFailures) {
                try {
                    if (batch.tasks != null) {
                        final Runnable task = batch.tasks[failure.index];
                        if (task != null) {
                            task.run();
                        }
                    } else {
                        batch.indexedTask.accept(failure.index);
                    }
                } catch (final Throwable t) {
                    rerunFailures.add(t);
                }
            }
        }
        if (callerFailures != null) {
            rerunFailures.addAll(callerFailures);
        }
        if (!rerunFailures.isEmpty()) {
            throw buildPropagatedFailure(workerFailureCount + callerFailureCount, rerunFailures);
        }
        logRerunWarn(workerFailureCount, workerFailures.get(0).error);
    }

    private void waitForPendingZero() {
        if (pending.get() == 0) {
            return;
        }
        final long spinStart = System.nanoTime();
        int spins = 0;
        while (pending.get() != 0) {
            if ((++spins & 31) == 0 && System.nanoTime() - spinStart >= CALLER_SPIN_NANOS) {
                break;
            }
            Thread.onSpinWait();
        }
        if (pending.get() == 0) {
            return;
        }
        awaitingThread = Thread.currentThread();
        try {
            while (pending.get() != 0) {
                LockSupport.parkNanos(CALLER_PARK_NANOS);
                if (Thread.interrupted()) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(
                            "[SSOptimizer] " + poolName + " awaitAll interrupted");
                }
            }
        } finally {
            awaitingThread = null;
        }
    }

    private RuntimeException buildPropagatedFailure(final int totalFailed, final List<Throwable> rerunFailures) {
        final RuntimeException propagated = new RuntimeException(
                "[SSOptimizer] Parallel " + poolName + " failed (" + totalFailed + " task(s), "
                        + rerunFailures.size() + " rerun failed)", rerunFailures.get(0));
        for (int i = 1; i < rerunFailures.size(); i++) {
            propagated.addSuppressed(rerunFailures.get(i));
        }
        return propagated;
    }

    private void logRerunWarn(final int taskCount, final Throwable firstError) {
        final long now = System.currentTimeMillis();
        final long last = lastRerunWarnMs.get();
        if (now - last >= RERUN_WARN_INTERVAL_MS && lastRerunWarnMs.compareAndSet(last, now)) {
            LOGGER.warn("[SSOptimizer] " + taskCount + " 个并行 " + poolName + " 任务失败，主线程串行重跑成功（降级；"
                    + "首个异常摘要: " + firstError + "）");
        }
    }

    public boolean isBatchActive() {
        return this.activeBatch != null;
    }

    public boolean isWorkerThread() {
        return Thread.currentThread() instanceof WorkerThread;
    }

    public int threadCount() {
        return workers.length;
    }

    /** 成功任务由执行线程回收；失败任务保留字段，等待主线程串行重跑。 */
    public interface PooledTask {
        void recycle();
    }

    private static final class TaskFailure {
        final Runnable task;
        final Throwable error;

        TaskFailure(final Runnable task, final Throwable error) {
            this.task = task;
            this.error = error;
        }
    }

    private static final class BatchFailure {
        final int index;
        final Throwable error;

        BatchFailure(final int index, final Throwable error) {
            this.index = index;
            this.error = error;
        }
    }

    private static final class BatchState {
        final Runnable[] tasks;
        final IntConsumer indexedTask;
        final int count;
        final AtomicInteger nextIndex = new AtomicInteger();
        final AtomicInteger remaining;
        final Thread callerThread;
        final Object failureLock = new Object();
        List<BatchFailure> workerFailures;
        List<Throwable> callerFailures;

        BatchState(final Runnable[] tasks, final IntConsumer indexedTask, final int count, final Thread callerThread) {
            this.tasks = tasks;
            this.indexedTask = indexedTask;
            this.count = count;
            this.remaining = new AtomicInteger(count);
            this.callerThread = callerThread;
        }

        boolean hasClaimable() {
            return nextIndex.get() < count;
        }

        void recordWorkerFailure(final int index, final Throwable error) {
            synchronized (failureLock) {
                if (workerFailures == null) {
                    workerFailures = new ArrayList<>(4);
                }
                workerFailures.add(new BatchFailure(index, error));
            }
        }

        void recordCallerFailure(final Throwable error) {
            synchronized (failureLock) {
                if (callerFailures == null) {
                    callerFailures = new ArrayList<>(2);
                }
                callerFailures.add(error);
            }
        }
    }

    private final class WorkerThread extends Thread {
        private final MpscUnboundedArrayQueue<Runnable> queue = new MpscUnboundedArrayQueue<>(64);
        private final AtomicInteger state = new AtomicInteger(STATE_RUNNING);

        WorkerThread(final String name) {
            super(name);
        }

        boolean wakeUp() {
            if (state.get() == STATE_PARKED && state.compareAndSet(STATE_PARKED, STATE_RUNNING)) {
                LockSupport.unpark(this);
                return true;
            }
            return false;
        }

        private boolean hasWork() {
            final BatchState batch = activeBatch;
            return (batch != null && batch.hasClaimable()) || !queue.isEmpty();
        }

        @Override
        public void run() {
            while (true) {
                final BatchState batch = activeBatch;
                if (batch != null && batch.hasClaimable()) {
                    if (state.get() != STATE_RUNNING) {
                        state.lazySet(STATE_RUNNING);
                    }
                    drainBatch(batch, true);
                    continue;
                }
                final Runnable task = queue.poll();
                if (task != null) {
                    if (state.get() != STATE_RUNNING) {
                        state.lazySet(STATE_RUNNING);
                    }
                    executeQueued(task);
                    continue;
                }
                awaitWork();
            }
        }

        private void awaitWork() {
            state.lazySet(STATE_SPINNING);
            final long spinStart = System.nanoTime();
            int spins = 0;
            while (true) {
                if (hasWork()) {
                    state.lazySet(STATE_RUNNING);
                    return;
                }
                if ((++spins & 31) == 0 && System.nanoTime() - spinStart >= WORKER_SPIN_NANOS) {
                    break;
                }
                Thread.onSpinWait();
            }
            if (state.compareAndSet(STATE_SPINNING, STATE_PARKED)) {
                if (hasWork()) {
                    state.compareAndSet(STATE_PARKED, STATE_RUNNING);
                    return;
                }
                LockSupport.park();
                state.set(STATE_RUNNING);
            }
        }

        private void executeQueued(final Runnable task) {
            boolean success = false;
            try {
                task.run();
                success = true;
            } catch (final Throwable t) {
                LOGGER.error("[SSOptimizer] " + poolName + " task failed", t);
                synchronized (failureLock) {
                    failures.add(new TaskFailure(task, t));
                }
            } finally {
                // 回收必须先于屏障计数递减，且失败任务不能回收，以免主线程重跑前字段被复用任务覆写。
                if (success && task instanceof PooledTask pooled) {
                    pooled.recycle();
                }
                if (pending.decrementAndGet() == 0) {
                    final Thread awaiter = awaitingThread;
                    if (awaiter != null) {
                        LockSupport.unpark(awaiter);
                    }
                }
            }
        }
    }
}
