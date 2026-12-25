package github.kasuminova.ssoptimizer.common.concurrent;

import org.junit.jupiter.api.Test;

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
