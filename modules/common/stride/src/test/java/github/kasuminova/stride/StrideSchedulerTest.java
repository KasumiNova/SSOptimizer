package github.kasuminova.stride;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StrideSchedulerTest {

    @Test
    void guidedStepAndInitialWakeCountFollowBounds() {
        assertEquals(1, StrideSchedulerImpl.computeGuidedStep(1, 0, 4, 8));
        assertEquals(4, StrideSchedulerImpl.computeGuidedStep(20, 16, 4, 8));
        assertEquals(32, StrideSchedulerImpl.computeGuidedStep(512, 0, 4, 8));
        assertEquals(4, StrideSchedulerImpl.computeGuidedStep(512, 500, 4, 8));

        assertEquals(1, StrideSchedulerImpl.ceilDivPositive(1, 4));
        assertEquals(1, StrideSchedulerImpl.ceilDivPositive(4, 4));
        assertEquals(2, StrideSchedulerImpl.ceilDivPositive(5, 4));
        assertEquals(536_870_912, StrideSchedulerImpl.ceilDivPositive(Integer.MAX_VALUE, 4));

        assertEquals(0, StrideSchedulerImpl.computeWakeBudget(0, 0, 2));
        assertEquals(1, StrideSchedulerImpl.computeWakeBudget(1, 0, 2));
        assertEquals(0, StrideSchedulerImpl.computeWakeBudget(3, 3, 2));
        assertEquals(1, StrideSchedulerImpl.computeWakeBudget(3, 2, 2));
        assertEquals(2, StrideSchedulerImpl.computeWakeBudget(12, 0, 2));
        assertEquals(1, StrideSchedulerImpl.computeWakeBudget(12, 4, 1));
        assertEquals(0, StrideSchedulerImpl.computeWakeBudget(12, 12, 2));
    }

    @Test
    void epochCursorPackingPreservesFullRange() {
        final long packed = StrideBatchSlot.packEpochCursor(0x7FFFFFFF, 123456);
        assertEquals(0x7FFFFFFF, StrideBatchSlot.unpackEpoch(packed));
        assertEquals(123456, StrideBatchSlot.unpackCursor(packed));

        final long negativeEpoch = StrideBatchSlot.packEpochCursor(-1, 512);
        assertEquals(-1, StrideBatchSlot.unpackEpoch(negativeEpoch));
        assertEquals(512, StrideBatchSlot.unpackCursor(negativeEpoch));
    }

    @Test
    void spinGateOnlyAllowsSpinAfterWorkWithoutTimeout() {
        final StrideWorkerSpinGate gate = new StrideWorkerSpinGate();
        assertFalse(gate.consumeSpinAllowance());

        gate.recordWorkExecuted();
        assertTrue(gate.consumeSpinAllowance());
        assertFalse(gate.consumeSpinAllowance());

        gate.recordSpinTimedOut();
        for (int i = 0; i < StrideWorkerSpinGate.TIMEOUT_COOLDOWN_ROUNDS; i++) {
            gate.recordWorkExecuted();
            assertFalse(gate.consumeSpinAllowance());
        }

        gate.recordWorkExecuted();
        assertTrue(gate.consumeSpinAllowance());

        gate.recordSpinTimedOut();
        gate.recordSpinHit();
        gate.recordWorkExecuted();
        assertTrue(gate.consumeSpinAllowance());
    }

    @Test
    void executeIndexedRangesAndBatchCoverEveryItemExactlyOnce() {
        for (final IdlePolicy policy : IdlePolicy.values()) {
            try (JobScheduler scheduler = JobScheduler.builder()
                    .name("Test-" + policy)
                    .workerCount(4)
                    .idlePolicy(policy)
                    .build()) {
                assertEquals(4, scheduler.parallelism());
                assertFalse(scheduler.isWorkerThread());
                assertFalse(scheduler.isBatchActive());

                for (int round = 0; round < 32; round++) {
                    final int n = 67;
                    final AtomicIntegerArray indexedHits = new AtomicIntegerArray(n);
                    scheduler.executeIndexed(n, idx -> {
                        indexedHits.incrementAndGet(idx);
                        assertTrue(scheduler.isBatchActive());
                    });
                    assertFalse(scheduler.isBatchActive());
                    for (int i = 0; i < n; i++) {
                        assertEquals(1, indexedHits.get(i));
                    }

                    final AtomicIntegerArray rangeHits = new AtomicIntegerArray(257);
                    scheduler.executeRanges(257, 4, (start, end) -> {
                        for (int i = start; i < end; i++) {
                            rangeHits.incrementAndGet(i);
                        }
                    });
                    for (int i = 0; i < 257; i++) {
                        assertEquals(1, rangeHits.get(i));
                    }

                    final AtomicInteger recycled = new AtomicInteger();
                    final Runnable[] tasks = new Runnable[33];
                    final AtomicIntegerArray batchHits = new AtomicIntegerArray(33);
                    for (int i = 0; i < tasks.length; i++) {
                        final int idx = i;
                        tasks[i] = new CountingRecyclableTask(() -> batchHits.incrementAndGet(idx), recycled);
                    }
                    scheduler.executeBatch(tasks, tasks.length);
                    for (int i = 0; i < tasks.length; i++) {
                        assertEquals(1, batchHits.get(i));
                    }
                    assertEquals(tasks.length, recycled.get());
                    if ((round & 3) == 3) {
                        scheduler.quiesce();
                    }
                }
            }
        }
    }

    @Test
    void rerunOnCallerRecoversFailuresAndPreservesRecyclableSemantics() {
        final AtomicInteger taskFailures = new AtomicInteger();
        final AtomicInteger recycleFailures = new AtomicInteger();
        final AtomicInteger recoveredTotal = new AtomicInteger();

        final FailureObserver observer = new FailureObserver() {

            @Override
            public void onTaskFailure(final String schedulerName, final boolean onWorker, final int taskIndex, final Throwable error) {
                taskFailures.incrementAndGet();
            }

            @Override
            public void onRecycleFailure(final String schedulerName, final int taskIndex, final Throwable error) {
                recycleFailures.incrementAndGet();
            }

            @Override
            public void onRerunRecovered(final String schedulerName, final int recoveredCount, final Throwable firstError) {
                recoveredTotal.addAndGet(recoveredCount);
            }

        };

        try (JobScheduler scheduler = JobScheduler.builder()
                .name("RerunTest")
                .workerCount(4)
                .failurePolicy(FailurePolicy.RERUN_ON_CALLER_ONCE)
                .failureObserver(observer)
                .build()) {
            final Thread callerThread = Thread.currentThread();
            final AtomicInteger attemptsA = new AtomicInteger();
            final AtomicInteger recycledA = new AtomicInteger();
            final AtomicInteger recycledB = new AtomicInteger();

            final Runnable[] tasks = new Runnable[8];
            for (int i = 0; i < tasks.length; i++) {
                final int idx = i;
                if (idx == 0) {
                    tasks[i] = new RecyclableTask(
                            () -> {
                                if (attemptsA.incrementAndGet() == 1) {
                                    throw new IllegalStateException("first-attempt-fail");
                                }
                                assertEquals(callerThread, Thread.currentThread());
                                assertFalse(scheduler.isBatchActive());
                            },
                            recycledA::incrementAndGet
                    );
                } else if (idx == 1) {
                    tasks[i] = new RecyclableTask(
                            () -> {},
                            () -> {
                                recycledB.incrementAndGet();
                                throw new IllegalStateException("recycle-fail");
                            }
                    );
                } else {
                    tasks[i] = () -> {};
                }
            }

            scheduler.executeBatch(tasks, tasks.length);
            assertEquals(2, attemptsA.get());
            assertEquals(1, recycledA.get());
            assertEquals(1, recycledB.get());
            assertEquals(1, taskFailures.get());
            assertEquals(1, recycleFailures.get());
            assertEquals(1, recoveredTotal.get());
        }
    }

    @Test
    void failFastPropagatesWithoutRerunAndClosedRejectsNewBatches() {
        final AtomicInteger attempts = new AtomicInteger();
        final JobScheduler scheduler = JobScheduler.builder()
                .name("FailFastTest")
                .workerCount(2)
                .failurePolicy(FailurePolicy.FAIL_FAST)
                .build();
        try (scheduler) {
            assertThrows(RuntimeException.class, () -> scheduler.executeIndexed(8, idx -> {
                if (idx == 3) {
                    attempts.incrementAndGet();
                    throw new IllegalArgumentException("boom");
                }
            }));
            assertEquals(1, attempts.get());
        }
        assertThrows(IllegalStateException.class, () -> scheduler.executeIndexed(2, idx -> {}));
    }

    @Test
    void observerExceptionDoesNotDeadlockBarrierAndRejectsConcurrentExternalDispatch() throws Exception {
        final FailureObserver throwingObserver = new FailureObserver() {

            @Override
            public void onTaskFailure(final String schedulerName,
                                      final boolean onWorker,
                                      final int taskIndex,
                                      final Throwable error) {
                throw new IllegalStateException("observer-boom");
            }

        };
        try (JobScheduler scheduler = JobScheduler.builder()
                .name("GuardTest")
                .workerCount(2)
                .failurePolicy(FailurePolicy.FAIL_FAST)
                .failureObserver(throwingObserver)
                .build()) {
            // 观察器抛异常时既不能打断剩余任务与屏障等待，也不能丢失原任务异常。
            for (int round = 0; round < 32; round++) {
                final AtomicInteger completed = new AtomicInteger();
                final RuntimeException propagated = assertThrows(RuntimeException.class, () -> scheduler.executeIndexed(8, idx -> {
                    if (idx == 1) {
                        throw new RuntimeException("task-boom");
                    }
                    completed.incrementAndGet();
                }));
                assertEquals(7, completed.get());
                assertNotNull(propagated.getCause());
                assertEquals("task-boom", propagated.getCause().getMessage());
                assertEquals(1, propagated.getCause().getSuppressed().length);
                assertEquals("observer-boom", propagated.getCause().getSuppressed()[0].getMessage());
            }

            final java.util.concurrent.CountDownLatch insideBatch = new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.CountDownLatch releaseBatch = new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.atomic.AtomicReference<Throwable> concurrentError = new java.util.concurrent.atomic.AtomicReference<>();
            final Thread concurrentCaller = new Thread(() -> {
                try {
                    insideBatch.await();
                    scheduler.executeIndexed(4, idx -> {});
                } catch (final Throwable t) {
                    concurrentError.set(t);
                } finally {
                    releaseBatch.countDown();
                }
            });
            concurrentCaller.start();
            scheduler.executeIndexed(4, idx -> {
                if (idx == 0) {
                    insideBatch.countDown();
                    try {
                        releaseBatch.await();
                    } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            });
            concurrentCaller.join(5_000L);
            assertTrue(concurrentError.get() instanceof IllegalStateException);
        }
    }

    @Test
    void executeWithCallerWorkOverlapsWorkersAndAllowsSameThreadReentry() {
        try (JobScheduler scheduler = JobScheduler.builder()
                .name("Test-CallerWork")
                .workerCount(2)
                .failurePolicy(FailurePolicy.FAIL_FAST)
                .build()) {
            final Thread mainThread = Thread.currentThread();
            final java.util.concurrent.CountDownLatch workerStarted = new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.CountDownLatch callerRan = new java.util.concurrent.CountDownLatch(1);
            final AtomicIntegerArray hits = new AtomicIntegerArray(16);
            final AtomicInteger nestedSum = new AtomicInteger();

            scheduler.executeWithCallerWork(16, idx -> {
                if (Thread.currentThread() != mainThread) {
                    workerStarted.countDown();
                }
                hits.incrementAndGet(idx);
            }, () -> {
                assertEquals(mainThread, Thread.currentThread());
                try {
                    assertTrue(workerStarted.await(3L, java.util.concurrent.TimeUnit.SECONDS));
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                // 同线程嵌套重入必须安全退化为原地执行，不得抛 IllegalStateException。
                scheduler.executeRanges(10, 2, (lo, hi) -> {
                    assertEquals(mainThread, Thread.currentThread());
                    for (int i = lo; i < hi; i++) {
                        nestedSum.addAndGet(i);
                    }
                });
                callerRan.countDown();
            });

            assertEquals(0L, callerRan.getCount());
            assertEquals(45, nestedSum.get());
            for (int i = 0; i < 16; i++) {
                assertEquals(1, hits.get(i));
            }
            assertFalse(scheduler.isBatchActive());

            final AtomicInteger completedAfterCallerError = new AtomicInteger();
            final RuntimeException callerErr = assertThrows(RuntimeException.class, () -> scheduler.executeWithCallerWork(8, idx -> {
                if (idx == 2) {
                    throw new IllegalStateException("worker-fail");
                }
                completedAfterCallerError.incrementAndGet();
            }, () -> {
                throw new IllegalArgumentException("caller-fail");
            }));
            assertEquals("caller-fail", callerErr.getMessage());
            assertEquals(7, completedAfterCallerError.get());
            assertEquals(1, callerErr.getSuppressed().length);
            assertEquals("worker-fail", callerErr.getSuppressed()[0].getMessage());
            assertFalse(scheduler.isBatchActive());
        }
    }

    @Test
    void callerSpinZeroCompletesAllDispatchModesWithoutCallerSpin() {
        try (JobScheduler scheduler = JobScheduler.builder()
                .name("Test-CallerSpinZero")
                .workerCount(4)
                .callerSpinNanos(0L)
                .build()) {
            final AtomicInteger batchHits = new AtomicInteger();
            final Runnable[] tasks = new Runnable[64];
            for (int i = 0; i < tasks.length; i++) {
                tasks[i] = () -> {
                    busyWaitNanos(20_000L);
                    batchHits.incrementAndGet();
                };
            }
            scheduler.executeBatch(tasks, tasks.length);
            assertEquals(tasks.length, batchHits.get());
            assertFalse(scheduler.isBatchActive());

            final AtomicIntegerArray indexedHits = new AtomicIntegerArray(64);
            scheduler.executeIndexed(64, idx -> {
                busyWaitNanos(20_000L);
                indexedHits.incrementAndGet(idx);
            });
            for (int i = 0; i < 64; i++) {
                assertEquals(1, indexedHits.get(i));
            }
            assertFalse(scheduler.isBatchActive());

            final AtomicIntegerArray rangeHits = new AtomicIntegerArray(128);
            scheduler.executeRanges(128, 4, (start, end) -> {
                busyWaitNanos(20_000L);
                for (int i = start; i < end; i++) {
                    rangeHits.incrementAndGet(i);
                }
            });
            for (int i = 0; i < 128; i++) {
                assertEquals(1, rangeHits.get(i));
            }
            assertFalse(scheduler.isBatchActive());

            final java.util.concurrent.CountDownLatch workerStarted = new java.util.concurrent.CountDownLatch(2);
            final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
            final AtomicIntegerArray callerHits = new AtomicIntegerArray(2);
            scheduler.executeWithCallerWork(2, idx -> {
                workerStarted.countDown();
                try {
                    release.await();
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                busyWaitNanos(20_000L);
                callerHits.incrementAndGet(idx);
            }, () -> {
                try {
                    assertTrue(workerStarted.await(3L, java.util.concurrent.TimeUnit.SECONDS));
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                release.countDown();
            });
            for (int i = 0; i < 2; i++) {
                assertEquals(1, callerHits.get(i));
            }
            assertFalse(scheduler.isBatchActive());
        }
    }

    @Test
    void callerSpinZeroInterruptDuringParkPropagatesAndPreservesBatchCleanup() throws Exception {
        try (JobScheduler scheduler = JobScheduler.builder()
                .name("Test-CallerSpinZero-Interrupt")
                .workerCount(2)
                .callerSpinNanos(0L)
                .build()) {
            final java.util.concurrent.CountDownLatch workerStarted = new java.util.concurrent.CountDownLatch(2);
            final java.util.concurrent.CountDownLatch callerWorkDone = new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.CountDownLatch workersDone = new java.util.concurrent.CountDownLatch(2);
            final AtomicInteger completed = new AtomicInteger();
            final java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
            final java.util.concurrent.atomic.AtomicBoolean interruptRestored = new java.util.concurrent.atomic.AtomicBoolean();
            final Thread dispatcher = new Thread(() -> {
                try {
                    scheduler.executeWithCallerWork(2, idx -> {
                        workerStarted.countDown();
                        try {
                            release.await();
                        } catch (final InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        completed.incrementAndGet();
                        workersDone.countDown();
                    }, () -> {
                        try {
                            assertTrue(workerStarted.await(3L, java.util.concurrent.TimeUnit.SECONDS));
                        } catch (final InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        callerWorkDone.countDown();
                    });
                } catch (final Throwable t) {
                    failure.set(t);
                    interruptRestored.set(Thread.interrupted());
                }
            });
            dispatcher.start();
            assertTrue(callerWorkDone.await(3L, java.util.concurrent.TimeUnit.SECONDS));
            Thread.sleep(50L);
            dispatcher.interrupt();
            dispatcher.join(5_000L);
            assertFalse(dispatcher.isAlive());
            assertTrue(failure.get() instanceof IllegalStateException);
            final String msg = failure.get().getMessage();
            assertTrue(msg != null && msg.contains("interrupted while waiting for batch"));
            assertTrue(interruptRestored.get());
            assertFalse(scheduler.isBatchActive());
            release.countDown();
            assertTrue(workersDone.await(3L, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(2, completed.get());
            assertFalse(scheduler.isBatchActive());
        }
    }

    private static void busyWaitNanos(final long nanos) {
        final long deadline = System.nanoTime() + nanos;
        while (System.nanoTime() - deadline < 0L) {
            Thread.onSpinWait();
        }
    }

    private static final class CountingRecyclableTask implements Runnable, Recyclable {

        private final Runnable      body;
        private final AtomicInteger counter;

        CountingRecyclableTask(final Runnable body, final AtomicInteger counter) {
            this.body = body;
            this.counter = counter;
        }

        @Override
        public void run() {
            body.run();
        }

        @Override
        public void recycle() {
            counter.incrementAndGet();
        }

    }

    private static final class RecyclableTask implements Runnable, Recyclable {

        private final Runnable body;
        private final Runnable onRecycle;

        RecyclableTask(final Runnable body, final Runnable onRecycle) {
            this.body = body;
            this.onRecycle = onRecycle;
        }

        @Override
        public void run() {
            body.run();
        }

        @Override
        public void recycle() {
            onRecycle.run();
        }

    }

}
