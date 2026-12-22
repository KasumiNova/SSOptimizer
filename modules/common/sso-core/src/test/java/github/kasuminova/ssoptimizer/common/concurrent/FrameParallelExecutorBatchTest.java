package github.kasuminova.ssoptimizer.common.concurrent;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameParallelExecutorBatchTest {

    @Test
    void executeBatchRunsAllTasksExactlyOnceWithCallerHelping() {
        final FrameParallelExecutor executor = new FrameParallelExecutor("Batch", 2);
        final int count = 64;
        final AtomicIntegerArray hits = new AtomicIntegerArray(count);
        final AtomicBoolean callerParticipated = new AtomicBoolean(false);
        final AtomicBoolean workerParticipated = new AtomicBoolean(false);
        final Thread caller = Thread.currentThread();

        final Runnable[] tasks = new Runnable[count];
        for (int i = 0; i < count; i++) {
            final int index = i;
            tasks[i] = () -> {
                hits.incrementAndGet(index);
                if (Thread.currentThread() == caller) {
                    callerParticipated.set(true);
                } else if (executor.isWorkerThread()) {
                    workerParticipated.set(true);
                }
                // 适度延长单项耗时，确保工作线程与主线程均能领取到任务。
                long acc = 0L;
                for (int k = 0; k < 4000; k++) {
                    acc += k;
                }
                if (acc == -1L) {
                    throw new AssertionError();
                }
            };
        }

        executor.executeBatch(tasks, count);

        for (int i = 0; i < count; i++) {
            assertEquals(1, hits.get(i), "每个下标必须且只能执行一次: " + i);
        }
        assertTrue(callerParticipated.get(), "主线程必须协同消费动态批次任务");
        assertTrue(workerParticipated.get(), "工作线程必须参与消费动态批次任务");
    }

    @Test
    void executeIndexedCoversAllIndicesAcrossMultipleConsecutiveBarriersAfterPark() throws Exception {
        final FrameParallelExecutor executor = new FrameParallelExecutor("Indexed", 3);
        // 超过 250us 自旋阈值，确保唤醒路径在 PARKED -> RUNNING 状态转换下不丢失唤醒。
        Thread.sleep(5L);

        for (int round = 0; round < 20; round++) {
            final int n = (round % 5 == 0) ? 1 : 37;
            final AtomicIntegerArray counts = new AtomicIntegerArray(n);
            executor.executeIndexed(n, counts::incrementAndGet);
            for (int i = 0; i < n; i++) {
                assertEquals(1, counts.get(i), "第 " + round + " 轮下标 " + i + " 执行次数错误");
            }
            if (round == 10) {
                Thread.sleep(5L);
            }
        }
    }

    @Test
    void executeBatchRerunsTransientWorkerFailureOnCallerThreadAndRecyclesOnlySuccess() {
        final FrameParallelExecutor executor = new FrameParallelExecutor("Rerun", 1);
        final CountDownLatch workerBlocked = new CountDownLatch(1);
        final CountDownLatch releaseWorker = new CountDownLatch(1);
        final AtomicInteger recycled = new AtomicInteger();
        final AtomicInteger targetAttempts = new AtomicInteger();

        final Runnable[] tasks = new Runnable[2];
        // 下标 0 被主线程先领到后阻塞等待下标 1 在工作线程上首次失败，再放行继续。
        tasks[0] = () -> {
            try {
                if (!executor.isWorkerThread()) {
                    workerBlocked.await(5, TimeUnit.SECONDS);
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                releaseWorker.countDown();
            }
        };
        tasks[1] = new TransientPooledTask(executor, targetAttempts, recycled, workerBlocked, releaseWorker);

        assertDoesNotThrow(() -> executor.executeBatch(tasks, 2));
        assertEquals(2, targetAttempts.get(), "工作线程首次失败后必须在主线程重跑一次");
        assertEquals(0, recycled.get(), "工作线程失败的 PooledTask 不得回收");
    }

    @Test
    void executeIndexedPropagatesPersistentFailureAndRecoversOnNextBatch() {
        final FrameParallelExecutor executor = new FrameParallelExecutor("Propagate", 2);
        final RuntimeException ex = assertThrows(RuntimeException.class, () ->
                executor.executeIndexed(8, idx -> {
                    if (idx == 3) {
                        throw new IllegalStateException("persistent-" + idx);
                    }
                }));
        assertTrue(String.valueOf(ex.getMessage()).contains("Parallel Propagate failed"));
        assertInstanceOf(IllegalStateException.class, ex.getCause());

        final AtomicInteger nextSum = new AtomicInteger();
        assertDoesNotThrow(() -> executor.executeIndexed(10, nextSum::addAndGet));
        assertEquals(45, nextSum.get());
    }

    @Test
    void executeBatchValidatesCountAndHandlesZeroOrOne() {
        final FrameParallelExecutor executor = new FrameParallelExecutor("Edge", 2);
        final AtomicInteger ran = new AtomicInteger();
        final Runnable[] tasks = {ran::incrementAndGet};

        executor.executeBatch(tasks, 0);
        assertEquals(0, ran.get());

        executor.executeBatch(tasks, 1);
        assertEquals(1, ran.get());

        assertThrows(IllegalArgumentException.class, () -> executor.executeBatch(tasks, 2));
        assertThrows(IllegalArgumentException.class, () -> executor.executeIndexed(2, null));
    }

    @Test
    void sharedFrameWorkersResolvesDefaultCapAndRespectsExplicitConfig() {
        assertEquals(1, SharedFrameWorkers.resolveThreadCount(0, 1));
        assertEquals(1, SharedFrameWorkers.resolveThreadCount(0, 2));
        assertEquals(1, SharedFrameWorkers.resolveThreadCount(0, 3));
        assertEquals(6, SharedFrameWorkers.resolveThreadCount(0, 8));
        assertEquals(12, SharedFrameWorkers.resolveThreadCount(0, 16));
        assertEquals(12, SharedFrameWorkers.resolveThreadCount(0, 32));
        assertEquals(24, SharedFrameWorkers.resolveThreadCount(24, 32));
        assertEquals(1, SharedFrameWorkers.resolveThreadCount(1, 32));
    }

    private static final class TransientPooledTask implements Runnable, FrameParallelExecutor.PooledTask {
        private final FrameParallelExecutor executor;
        private final AtomicInteger attempts;
        private final AtomicInteger recycled;
        private final CountDownLatch workerBlocked;
        private final CountDownLatch releaseWorker;

        private TransientPooledTask(final FrameParallelExecutor executor,
                                    final AtomicInteger attempts,
                                    final AtomicInteger recycled,
                                    final CountDownLatch workerBlocked,
                                    final CountDownLatch releaseWorker) {
            this.executor = executor;
            this.attempts = attempts;
            this.recycled = recycled;
            this.workerBlocked = workerBlocked;
            this.releaseWorker = releaseWorker;
        }

        @Override
        public void run() {
            final int attempt = attempts.incrementAndGet();
            if (attempt == 1 && executor.isWorkerThread()) {
                workerBlocked.countDown();
                try {
                    releaseWorker.await(5, TimeUnit.SECONDS);
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                throw new IllegalStateException("worker transient error");
            }
            workerBlocked.countDown();
        }

        @Override
        public void recycle() {
            recycled.incrementAndGet();
        }
    }
}
