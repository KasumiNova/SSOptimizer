package github.kasuminova.ssoptimizer.common.loading.spec;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpecJsonPreparserTest {

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void boundsInFlightTasksToWindowSizeAndPreservesOrder() throws Exception {
        final ExecutorService pool = Executors.newFixedThreadPool(4);
        final AtomicInteger active = new AtomicInteger();
        final AtomicInteger maxActive = new AtomicInteger();
        final List<String> paths = List.of("a.ship", "b.ship", "c.ship", "d.ship", "e.ship", "f.ship");
        final List<String> consumed = new ArrayList<>();

        try (SpecJsonPreparser.Session session = SpecJsonPreparser.openSession(
                3,
                pool::submit,
                path -> {
                    final int now = active.incrementAndGet();
                    maxActive.accumulateAndGet(now, Math::max);
                    try {
                        Thread.sleep(15L);
                        return new JSONObject().put("path", path);
                    } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("interrupted", e);
                    } finally {
                        active.decrementAndGet();
                    }
                },
                () -> false
        )) {
            session.enqueue(paths);
            for (final String path : paths) {
                final JSONObject json = SpecJsonPreparser.readJson(path);
                consumed.add(json.getString("path"));
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(paths, consumed);
        assertTrue(maxActive.get() <= 3);
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void handlesUnrelatedReadWithoutDisturbingQueueAndResyncsOnSkippedItem() throws Exception {
        final ExecutorService pool = Executors.newFixedThreadPool(2);
        final List<Future<JSONObject>> submitted = new CopyOnWriteArrayList<>();
        final AtomicInteger directReads = new AtomicInteger();

        try (SpecJsonPreparser.Session session = SpecJsonPreparser.openSession(
                3,
                task -> {
                    final Future<JSONObject> future = pool.submit(task);
                    submitted.add(future);
                    return future;
                },
                path -> {
                    if ("economy.json".equals(path)) {
                        directReads.incrementAndGet();
                    }
                    return new JSONObject().put("path", path);
                },
                () -> false
        )) {
            session.enqueue(List.of("a.faction", "b.faction", "c.faction", "d.faction"));

            assertEquals("economy.json", SpecJsonPreparser.readJson("economy.json").getString("path"));
            assertEquals(1, directReads.get());

            assertEquals("a.faction", SpecJsonPreparser.readJson("a.faction").getString("path"));
            // 跳过 b.faction 直接读取 c.faction，滑动窗口应自动重同步并继续命中 d.faction。
            assertEquals("c.faction", SpecJsonPreparser.readJson("c.faction").getString("path"));
            assertEquals("d.faction", SpecJsonPreparser.readJson("d.faction").getString("path"));
        } finally {
            pool.shutdownNow();
        }

        assertEquals(4, submitted.size());
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void propagatesExactCheckedExceptionAndCancelsRemainingFuturesOnClose() throws Exception {
        final ExecutorService pool = Executors.newFixedThreadPool(2);
        final IOException rootCause = new IOException("corrupt ship file");
        final CountDownLatch secondStarted = new CountDownLatch(1);
        final CountDownLatch secondCancelled = new CountDownLatch(1);

        final IOException thrown = assertThrows(IOException.class, () -> {
            try (SpecJsonPreparser.Session session = SpecJsonPreparser.openSession(
                    2,
                    pool::submit,
                    path -> {
                        if ("bad.ship".equals(path)) {
                            try {
                                assertTrue(secondStarted.await(5L, TimeUnit.SECONDS));
                            } catch (final InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new IOException("interrupted waiting for sibling", e);
                            }
                            throw rootCause;
                        }
                        secondStarted.countDown();
                        try {
                            Thread.sleep(30_000L);
                        } catch (final InterruptedException e) {
                            secondCancelled.countDown();
                            Thread.currentThread().interrupt();
                            throw new IOException("cancelled", e);
                        }
                        return new JSONObject();
                    },
                    () -> false
            )) {
                session.enqueue(List.of("bad.ship", "slow.ship", "queued.ship"));
                SpecJsonPreparser.readJson("bad.ship");
            }
        });

        try {
            assertSame(rootCause, thrown);
            assertTrue(secondCancelled.await(5L, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void abortsImmediatelyWhenAbortFlagIsSetAndRestoresOuterSession() throws Exception {
        final ExecutorService pool = Executors.newFixedThreadPool(2);
        final AtomicBoolean aborted = new AtomicBoolean(false);
        final CountDownLatch blockedStarted = new CountDownLatch(1);
        final CountDownLatch blockedCancelled = new CountDownLatch(1);

        try (SpecJsonPreparser.Session outer = SpecJsonPreparser.openSession(
                2,
                pool::submit,
                path -> new JSONObject().put("source", "outer:" + path),
                () -> false
        )) {
            outer.enqueue(List.of("outer.ship"));

            assertThrows(SpecLoadScheduler.TaskAbortedException.class, () -> {
                try (SpecJsonPreparser.Session inner = SpecJsonPreparser.openSession(
                        2,
                        pool::submit,
                        path -> {
                            blockedStarted.countDown();
                            try {
                                Thread.sleep(30_000L);
                            } catch (final InterruptedException e) {
                                blockedCancelled.countDown();
                                Thread.currentThread().interrupt();
                                throw new IOException("cancelled", e);
                            }
                            return new JSONObject();
                        },
                        aborted::get
                )) {
                    inner.enqueue(List.of("inner.ship"));
                    assertTrue(blockedStarted.await(5L, TimeUnit.SECONDS));
                    aborted.set(true);
                    SpecJsonPreparser.readJson("inner.ship");
                }
            });

            assertTrue(blockedCancelled.await(5L, TimeUnit.SECONDS));
            assertEquals("outer:outer.ship", SpecJsonPreparser.readJson("outer.ship").getString("source"));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void propagatesJsonExceptionUnwrapped() throws Exception {
        final ExecutorService pool = Executors.newSingleThreadExecutor();
        final JSONException rootCause = new JSONException("malformed json");

        try (SpecJsonPreparser.Session session = SpecJsonPreparser.openSession(
                2,
                pool::submit,
                path -> {
                    throw rootCause;
                },
                () -> false
        )) {
            session.enqueue(List.of("broken.system"));
            final JSONException thrown = assertThrows(JSONException.class,
                    () -> SpecJsonPreparser.readJson("broken.system"));
            assertSame(rootCause, thrown);
        } finally {
            pool.shutdownNow();
        }
    }

}
