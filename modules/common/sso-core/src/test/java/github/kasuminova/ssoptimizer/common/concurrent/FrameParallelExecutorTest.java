package github.kasuminova.ssoptimizer.common.concurrent;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameParallelExecutorTest {
    private static final FrameParallelExecutor EXECUTOR = new FrameParallelExecutor("TestBatch", 2);

    @Test
    void workerSpinGateSkipsSpinUntilWorkExecutedAndBacksOffAfterTimeout() {
        final FrameParallelExecutor.WorkerSpinGate gate = new FrameParallelExecutor.WorkerSpinGate();

        assertFalse(gate.beginWaitAndShouldSpin(), "初始尚未执行任务时应直接休眠");

        gate.recordWorkExecuted();
        assertTrue(gate.beginWaitAndShouldSpin(), "执行任务且上轮未自旋超时时允许短自旋");
        gate.recordSpinFoundWork();

        assertFalse(gate.beginWaitAndShouldSpin(), "醒来后若未抢到任务，下次应直接休眠");

        gate.recordWorkExecuted();
        assertTrue(gate.beginWaitAndShouldSpin(), "再次执行任务后恢复短自旋资格");
        gate.recordSpinTimedOut();

        gate.recordWorkExecuted();
        assertFalse(gate.beginWaitAndShouldSpin(), "上轮自旋超时后，本轮即使执行任务也应跳过自旋直接休眠");

        gate.recordWorkExecuted();
        assertTrue(gate.beginWaitAndShouldSpin(), "跳过自旋直接休眠且下一轮执行任务后恢复短自旋资格");
    }

    @Test
    void wakeBudgetCountsRunningAndSpinningWorkersWithoutOverwaking() {
        assertEquals(0, FrameParallelExecutor.computeWakeBudget(0, 4, 0));
        assertEquals(0, FrameParallelExecutor.computeWakeBudget(3, 4, 2));
        assertEquals(0, FrameParallelExecutor.computeWakeBudget(4, 4, 8));
        assertEquals(1, FrameParallelExecutor.computeWakeBudget(2, 4, 3));
        assertEquals(2, FrameParallelExecutor.computeWakeBudget(2, 4, 8));
        assertEquals(4, FrameParallelExecutor.computeWakeBudget(0, 4, 10));
    }

    @Test
    void executeIndexedAndStripedSubmitPreserveSemanticsAcrossRepeatedBatches() {
        final FrameParallelExecutor executor = new FrameParallelExecutor("StateMachine", 3);
        for (int round = 0; round < 8; round++) {
            final int count = 24;
            final AtomicInteger[] hits = new AtomicInteger[count];
            for (int i = 0; i < count; i++) {
                hits[i] = new AtomicInteger();
            }
            executor.executeIndexed(count, idx -> hits[idx].incrementAndGet());
            assertFalse(executor.isBatchActive());
            for (int i = 0; i < count; i++) {
                assertEquals(1, hits[i].get(), "round " + round + " index " + i);
            }
        }

        final Object stripeA = new Object();
        final List<Integer> orderA = new ArrayList<>();
        final AtomicBoolean sawWorkerThread = new AtomicBoolean(false);
        for (int i = 0; i < 32; i++) {
            final int value = i;
            executor.submit(() -> {
                if (executor.isWorkerThread()) {
                    sawWorkerThread.set(true);
                }
                orderA.add(value);
            }, stripeA);
        }
        executor.awaitAll();
        assertTrue(sawWorkerThread.get());
        assertEquals(32, orderA.size());
        for (int i = 0; i < 32; i++) {
            assertEquals(i, orderA.get(i));
        }
    }

    @Test
    void pooledTaskRecycleFailureDoesNotHangBarrier() {
        final AtomicInteger ran = new AtomicInteger();
        final Runnable[] tasks = new Runnable[6];
        for (int i = 0; i < tasks.length; i++) {
            tasks[i] = new PooledRunnable() {
                @Override
                public void run() {
                    ran.incrementAndGet();
                }

                @Override
                public void recycle() {
                    throw new IllegalStateException("recycle error");
                }
            };
        }
        EXECUTOR.executeBatch(tasks, tasks.length);
        assertFalse(EXECUTOR.isBatchActive());
        assertEquals(tasks.length, ran.get());
    }

    @Test
    void callerAndWorkerTransientFailuresAreRetriedSeriallyAfterBatchCompletes() {
        final Thread callerThread = Thread.currentThread();
        final int taskCount = 16;
        final AtomicInteger[] attempts = new AtomicInteger[taskCount];
        final AtomicInteger callerFirstFailures = new AtomicInteger();
        final AtomicInteger rerunCount = new AtomicInteger();
        final AtomicBoolean rerunSawActiveBatchOrWrongThread = new AtomicBoolean(false);
        final AtomicBoolean recycledDuringActiveBatch = new AtomicBoolean(false);
        final AtomicInteger recycled = new AtomicInteger();
        final CountDownLatch callerFailed = new CountDownLatch(1);
        final Runnable[] tasks = new Runnable[taskCount];
        for (int i = 0; i < taskCount; i++) {
            final int idx = i;
            attempts[idx] = new AtomicInteger();
            tasks[idx] = new PooledRunnable() {
                @Override
                public void run() {
                    final int attempt = attempts[idx].incrementAndGet();
                    if (attempt == 1) {
                        if (Thread.currentThread() == callerThread) {
                            callerFirstFailures.incrementAndGet();
                            callerFailed.countDown();
                        } else {
                            awaitQuietly(callerFailed);
                        }
                        throw new IllegalStateException("transient concurrent failure " + idx);
                    }
                    rerunCount.incrementAndGet();
                    if (EXECUTOR.isBatchActive() || Thread.currentThread() != callerThread) {
                        rerunSawActiveBatchOrWrongThread.set(true);
                    }
                }

                @Override
                public void recycle() {
                    if (EXECUTOR.isBatchActive()) {
                        recycledDuringActiveBatch.set(true);
                    }
                    recycled.incrementAndGet();
                }
            };
        }

        EXECUTOR.executeBatch(tasks, taskCount);

        assertFalse(EXECUTOR.isBatchActive());
        assertTrue(callerFirstFailures.get() > 0, "caller thread must claim and fail at least one task");
        assertEquals(taskCount, rerunCount.get());
        assertFalse(rerunSawActiveBatchOrWrongThread.get());
        assertFalse(recycledDuringActiveBatch.get());
        assertEquals(taskCount, recycled.get());
        for (int i = 0; i < taskCount; i++) {
            assertEquals(2, attempts[i].get(), "task " + i + " should run once in parallel and once on serial rerun");
        }
    }

    @Test
    void persistentCallerFailurePropagatesAfterSerialRerun() {
        final Thread callerThread = Thread.currentThread();
        final int taskCount = 4;
        final AtomicInteger callerFirstFailures = new AtomicInteger();
        final AtomicInteger totalAttempts = new AtomicInteger();
        final CountDownLatch callerFailed = new CountDownLatch(1);
        final Runnable[] tasks = new Runnable[taskCount];
        for (int i = 0; i < taskCount; i++) {
            tasks[i] = () -> {
                totalAttempts.incrementAndGet();
                if (Thread.currentThread() == callerThread && EXECUTOR.isBatchActive()) {
                    callerFirstFailures.incrementAndGet();
                    callerFailed.countDown();
                    throw new IllegalStateException("persistent caller failure");
                }
                if (EXECUTOR.isBatchActive()) {
                    awaitQuietly(callerFailed);
                    return;
                }
                throw new IllegalStateException("persistent caller failure");
            };
        }

        final RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> EXECUTOR.executeBatch(tasks, taskCount));

        assertFalse(EXECUTOR.isBatchActive());
        assertTrue(callerFirstFailures.get() > 0, "caller thread must trigger the persistent failure");
        assertEquals(taskCount + callerFirstFailures.get(), totalAttempts.get());
        final IllegalStateException cause = assertInstanceOf(IllegalStateException.class, thrown.getCause());
        assertEquals("persistent caller failure", cause.getMessage());
        assertEquals(callerFirstFailures.get() - 1, thrown.getSuppressed().length);
    }

    private static void awaitQuietly(final CountDownLatch latch) {
        try {
            latch.await(1, TimeUnit.SECONDS);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private interface PooledRunnable extends Runnable, FrameParallelExecutor.PooledTask {
    }
}
