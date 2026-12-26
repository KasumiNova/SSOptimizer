package github.kasuminova.ssoptimizer.common.loading.spec;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpecLoadSchedulerFailFastTest {
    @Test
    void executesDependenciesInTopologicalOrder() throws Exception {
        final List<String> order = new CopyOnWriteArrayList<>();

        SpecLoadScheduler.newDag()
                .task("base", () -> order.add("base"))
                .task("mid", () -> order.add("mid"), "base")
                .task("leaf", () -> order.add("leaf"), "mid")
                .join(2);

        assertEquals(List.of("base", "mid", "leaf"), order);
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void failsFastAndInterruptsBlockedSiblingTasksOnFirstFailure() throws Exception {
        final IOException rootCause = new IOException("missing mission descriptor");
        final CountDownLatch siblingStarted = new CountDownLatch(1);
        final CountDownLatch siblingInterrupted = new CountDownLatch(1);
        final AtomicBoolean sawAbortFlag = new AtomicBoolean(false);
        final AtomicBoolean downstreamExecuted = new AtomicBoolean(false);

        final IOException thrown = assertThrows(IOException.class, () ->
                SpecLoadScheduler.newDag()
                        .task("blockedSibling", () -> {
                            siblingStarted.countDown();
                            try {
                                Thread.sleep(30_000L);
                            } catch (final InterruptedException e) {
                                sawAbortFlag.set(SpecLoadScheduler.isCurrentTaskAborted());
                                siblingInterrupted.countDown();
                                throw e;
                            }
                        })
                        .task("failingTask", () -> {
                            assertTrue(siblingStarted.await(5L, TimeUnit.SECONDS));
                            throw rootCause;
                        })
                        .task("downstream", () -> downstreamExecuted.set(true), "failingTask")
                        .join(4)
        );

        assertSame(rootCause, thrown);
        assertTrue(siblingInterrupted.await(5L, TimeUnit.SECONDS));
        assertTrue(sawAbortFlag.get());
        assertFalse(downstreamExecuted.get());
    }

    @Test
    void rethrowsErrorWithoutWrapping() {
        final AssertionError rootError = new AssertionError("fatal linkage error");

        final AssertionError thrown = assertThrows(AssertionError.class, () ->
                SpecLoadScheduler.newDag()
                        .task("errorTask", () -> {
                            throw rootError;
                        })
                        .join(2)
        );

        assertSame(rootError, thrown);
    }

    @Test
    void propagatesUnexpectedTaskAbortedExceptionWhenDagWasNotAborted() {
        final SpecLoadScheduler.TaskAbortedException unexpected =
                new SpecLoadScheduler.TaskAbortedException("unexpected external abort");

        final SpecLoadScheduler.TaskAbortedException thrown = assertThrows(
                SpecLoadScheduler.TaskAbortedException.class,
                () -> SpecLoadScheduler.newDag()
                        .task("unexpectedAbort", () -> {
                            throw unexpected;
                        })
                        .join(2)
        );

        assertSame(unexpected, thrown);
    }
}
