package github.kasuminova.ssoptimizer.common.loading.sound;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StartupSoundLoadSchedulerTest {

    @Test
    void ignoresSubmissionsOutsideActiveSessionAndTransitionsCleanly() {
        final StartupSoundLoadScheduler scheduler = new StartupSoundLoadScheduler();
        assertEquals(StartupSoundLoadScheduler.State.IDLE, scheduler.state());
        assertFalse(scheduler.trySubmit("sounds/ui/click.ogg"));

        final Set<String> loaded = ConcurrentHashMap.newKeySet();
        scheduler.beginSession(2, loaded::add);
        assertEquals(StartupSoundLoadScheduler.State.ACTIVE, scheduler.state());
        assertFalse(scheduler.trySubmit(null));
        assertFalse(scheduler.trySubmit("   "));

        assertTrue(scheduler.trySubmit("sounds/a.ogg"));
        assertTrue(scheduler.trySubmit("sounds/b.ogg"));
        // 同路径去重：仍表示已接管，但不会重复调度执行。
        assertTrue(scheduler.trySubmit("sounds/a.ogg"));

        scheduler.awaitAll();

        assertEquals(StartupSoundLoadScheduler.State.COMPLETED, scheduler.state());
        assertEquals(2, scheduler.submittedCount());
        assertEquals(2, scheduler.completedCount());
        assertEquals(Set.of("sounds/a.ogg", "sounds/b.ogg"), loaded);
        assertFalse(scheduler.trySubmit("sounds/c.ogg"));

        // 幂等重复等待。
        scheduler.awaitAll();
        assertEquals(StartupSoundLoadScheduler.State.COMPLETED, scheduler.state());
    }

    @Test
    void executesSubmittedSoundsConcurrentlyAcrossWorkerThreads() throws InterruptedException {
        final StartupSoundLoadScheduler scheduler = new StartupSoundLoadScheduler();
        final CountDownLatch bothStarted = new CountDownLatch(2);
        final CountDownLatch releaseWorkers = new CountDownLatch(1);
        final AtomicInteger peakConcurrency = new AtomicInteger();
        final AtomicInteger inFlight = new AtomicInteger();

        scheduler.beginSession(2, path -> {
            final int current = inFlight.incrementAndGet();
            peakConcurrency.accumulateAndGet(current, Math::max);
            bothStarted.countDown();
            try {
                assertTrue(releaseWorkers.await(5, TimeUnit.SECONDS), "工作线程应能并发进入执行");
            } finally {
                inFlight.decrementAndGet();
            }
        });

        assertTrue(scheduler.trySubmit("sounds/p1.ogg"));
        assertTrue(scheduler.trySubmit("sounds/p2.ogg"));

        assertTrue(bothStarted.await(5, TimeUnit.SECONDS), "2 个音频任务必须并发启动");
        releaseWorkers.countDown();
        scheduler.awaitAll();

        assertEquals(2, peakConcurrency.get());
        assertEquals(2, scheduler.completedCount());
    }

    @Test
    void awaitAllRethrowsFirstRuntimeFailureWithoutSwallowing() {
        final StartupSoundLoadScheduler scheduler = new StartupSoundLoadScheduler();
        final IllegalStateException boom = new IllegalStateException("corrupted sound");

        scheduler.beginSession(2, path -> {
            if ("sounds/bad.ogg".equals(path)) {
                throw boom;
            }
        });

        assertTrue(scheduler.trySubmit("sounds/ok.ogg"));
        assertTrue(scheduler.trySubmit("sounds/bad.ogg"));

        final IllegalStateException thrown = assertThrows(IllegalStateException.class, scheduler::awaitAll);
        assertSame(boom, thrown);
        assertEquals(StartupSoundLoadScheduler.State.COMPLETED, scheduler.state());
        assertEquals(2, scheduler.completedCount());
    }

    @Test
    void awaitAllWrapsCheckedExceptionFromLoader() {
        final StartupSoundLoadScheduler scheduler = new StartupSoundLoadScheduler();
        final IOException ioError = new IOException("disk read error");

        scheduler.beginSession(2, path -> {
            throw ioError;
        });

        assertTrue(scheduler.trySubmit("sounds/missing.ogg"));

        final RuntimeException thrown = assertThrows(RuntimeException.class, scheduler::awaitAll);
        assertSame(ioError, thrown.getCause());
        assertEquals(StartupSoundLoadScheduler.State.COMPLETED, scheduler.state());
    }

    @Test
    void abortCancelsQueuedTasksAndAllowsFreshSession() throws InterruptedException {
        final StartupSoundLoadScheduler scheduler = new StartupSoundLoadScheduler();
        final CountDownLatch firstStarted = new CountDownLatch(1);
        final CountDownLatch holdFirst = new CountDownLatch(1);
        final AtomicInteger startedCount = new AtomicInteger();

        scheduler.beginSession(1, path -> {
            startedCount.incrementAndGet();
            firstStarted.countDown();
            holdFirst.await(5, TimeUnit.SECONDS);
        });

        assertTrue(scheduler.trySubmit("sounds/first.ogg"));
        assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
        assertTrue(scheduler.trySubmit("sounds/queued_second.ogg"));

        scheduler.abort();
        holdFirst.countDown();

        assertEquals(StartupSoundLoadScheduler.State.ABORTED, scheduler.state());
        assertFalse(scheduler.trySubmit("sounds/after_abort.ogg"));
        assertEquals(1, startedCount.get(), "abort 后排队尚未启动的任务不应执行");

        // 支持在同一状态机实例上重新开启新会话。
        final Set<String> secondSessionLoaded = ConcurrentHashMap.newKeySet();
        scheduler.beginSession(2, secondSessionLoaded::add);
        assertTrue(scheduler.trySubmit("sounds/fresh.ogg"));
        scheduler.awaitAll();
        assertEquals(Set.of("sounds/fresh.ogg"), secondSessionLoaded);
        assertEquals(StartupSoundLoadScheduler.State.COMPLETED, scheduler.state());
    }
}
