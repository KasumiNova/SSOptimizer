package github.kasuminova.ssoptimizer.common.concurrent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class StartupWorkersBoundedDispatchTest {

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void forEachBoundedProcessesEveryItemExactlyOnceWithinWorkerCap() {
        final List<Integer> items = IntStream.range(0, 64).boxed().toList();
        final Set<Integer> seen = ConcurrentHashMap.newKeySet();
        final AtomicInteger duplicateCount = new AtomicInteger();
        final AtomicInteger activeWorkers = new AtomicInteger();
        final AtomicInteger peakWorkers = new AtomicInteger();
        final ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            StartupWorkers.forEachBounded(pool, items, 3, () -> false, item -> {
                final int current = activeWorkers.incrementAndGet();
                peakWorkers.accumulateAndGet(current, Math::max);
                try {
                    if (!seen.add(item)) {
                        duplicateCount.incrementAndGet();
                    }
                } finally {
                    activeWorkers.decrementAndGet();
                }
            });
        } finally {
            pool.shutdownNow();
        }

        assertEquals(64, seen.size());
        assertEquals(0, duplicateCount.get());
        assertTrue(peakWorkers.get() <= 3, "活跃并发数不得超过 workerCount");
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void forEachBoundedFailsFastAndInterruptsBlockingSibling() {
        final IllegalStateException boom = new IllegalStateException("root cause");
        final CountDownLatch siblingStarted = new CountDownLatch(1);
        final CountDownLatch siblingInterrupted = new CountDownLatch(1);
        final AtomicBoolean siblingExited = new AtomicBoolean(false);
        final ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            final IllegalStateException thrown = assertThrows(IllegalStateException.class,
                    () -> StartupWorkers.forEachBounded(pool, List.of(0, 1, 2, 3), 2, () -> false, item -> {
                        if (item == 0) {
                            siblingStarted.countDown();
                            try {
                                new CountDownLatch(1).await();
                            } catch (final InterruptedException e) {
                                siblingInterrupted.countDown();
                                Thread.currentThread().interrupt();
                            } finally {
                                siblingExited.set(true);
                            }
                            return;
                        }
                        if (item == 1) {
                            try {
                                assertTrue(siblingStarted.await(2, TimeUnit.SECONDS));
                            } catch (final InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                            throw boom;
                        }
                    }));

            assertSame(boom, thrown);
            assertTrue(siblingInterrupted.await(2, TimeUnit.SECONDS), "首个任务失败后应立即中断阻塞中的兄弟槽位");
            assertTrue(siblingExited.get(), "异常向上抛出前必须等待已启动的兄弟槽位彻底退出");
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void forEachBoundedStopsClaimingRemainingItemsWhenCancelled() {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicInteger processed = new AtomicInteger();
        final CountDownLatch bothEntered = new CountDownLatch(2);
        final CountDownLatch cancelApplied = new CountDownLatch(1);
        final List<Integer> items = IntStream.range(0, 100).boxed().toList();
        final ExecutorService pool = Executors.newFixedThreadPool(2);
        final Thread canceller = new Thread(() -> {
            try {
                if (bothEntered.await(2, TimeUnit.SECONDS)) {
                    cancelled.set(true);
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                cancelApplied.countDown();
            }
        });
        canceller.start();
        try {
            StartupWorkers.forEachBounded(pool, items, 2, cancelled::get, item -> {
                processed.incrementAndGet();
                bothEntered.countDown();
                try {
                    cancelApplied.await(2, TimeUnit.SECONDS);
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            canceller.join(2000L);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        } finally {
            pool.shutdownNow();
        }

        assertEquals(2, processed.get(), "取消生效后工作槽不得继续领取剩余元素");
    }

}
