package github.kasuminova.ssoptimizer.common.combat.ai.grid;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CollisionGridBvhIteratorPoolTest {

    private static final float CELL = 300.0f;

    private static CollisionGridBvh newBvh(final float minX, final float maxX,
                                           final float minY, final float maxY) {
        final int baseX = -((int) Math.floor(minX / CELL));
        final int gridWidth = baseX + (int) Math.ceil(maxX / CELL);
        final int baseY = -((int) Math.floor(minY / CELL));
        final int gridHeight = baseY + (int) Math.ceil(maxY / CELL);
        return new CollisionGridBvh(baseX, baseY, gridWidth, gridHeight, CELL);
    }

    private static List<@Nullable Object> drain(final Iterator<? extends @Nullable Object> it) {
        final List<@Nullable Object> out = new ArrayList<>();
        while (it.hasNext()) {
            out.add(it.next());
        }
        return out;
    }

    private static void runOnFreshThread(final Runnable body) throws Throwable {
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread thread = new Thread(() -> {
            try {
                body.run();
            } catch (final Throwable t) {
                failure.set(t);
            }
        }, "bvh-iterator-pool-test");
        thread.start();
        thread.join(30_000L);
        assertFalse(thread.isAlive());
        if (failure.get() != null) {
            throw failure.get();
        }
    }

    @Test
    void exhaustedIteratorRemainsPermanentlyEmptyAcrossLaterQueries() throws Throwable {
        runOnFreshThread(() -> {
            final CollisionGridBvh bvh = newBvh(0, 6000, 0, 6000);
            for (int i = 0; i < 12; i++) {
                bvh.addObject("item-" + i, 500 + i * 50, 500, 80, 80);
            }
            bvh.ensureBuilt();

            final ObjectArrayList<@Nullable Object> expected = new ObjectArrayList<>();
            bvh.queryInto(800, 500, 1200, 400, expected);
            assertEquals(12, expected.size());

            final Iterator<@Nullable Object> first = bvh.getCheckIterator(800, 500, 1200, 400);
            assertEquals(new ArrayList<>(expected), drain(first));
            assertFalse(first.hasNext());
            assertThrows(NoSuchElementException.class, first::next);

            final Iterator<@Nullable Object> second = bvh.getCheckIterator(800, 500, 1200, 400);
            assertNotSame(first, second);
            assertFalse(first.hasNext());
            assertThrows(NoSuchElementException.class, first::next);
            assertEquals(new ArrayList<>(expected), drain(second));
        });
    }

    @Test
    void nestedAndEarlyBreakIteratorsKeepIndependentSnapshots() throws Throwable {
        runOnFreshThread(() -> {
            final CollisionGridBvh bvh = newBvh(0, 12000, 0, 12000);
            for (int g = 0; g < 6; g++) {
                final float base = 1000 + g * 1800;
                for (int i = 0; i < 6; i++) {
                    bvh.addObject("g" + g + "-" + i, base + i * 40, base, 60, 60);
                }
            }
            bvh.ensureBuilt();

            final List<Iterator<@Nullable Object>> active = new ArrayList<>();
            for (int g = 0; g < 6; g++) {
                final float base = 1000 + g * 1800;
                final Iterator<@Nullable Object> it = bvh.getCheckIterator(base + 100, base, 500, 500);
                assertTrue(it.hasNext());
                assertTrue(String.valueOf(it.next()).startsWith("g" + g + "-"));
                active.add(it);
            }

            // 交叉再发额外查询并提前放弃，验证所有活跃迭代器剩余元素不被后续查询覆写。
            for (int i = 0; i < 8; i++) {
                final Iterator<@Nullable Object> abandoned = bvh.getCheckIterator(1100, 1000, 500, 500);
                assertTrue(abandoned.hasNext());
                abandoned.next();
            }

            for (int g = 0; g < 6; g++) {
                final List<@Nullable Object> rest = drain(active.get(g));
                assertEquals(5, rest.size());
                for (final Object item : rest) {
                    assertTrue(String.valueOf(item).startsWith("g" + g + "-"));
                }
            }
        });
    }

    @Test
    void largeQueryOverPoolCapacityAndCrossThreadDrainPreserveElements() throws Throwable {
        runOnFreshThread(() -> {
            final CollisionGridBvh bvh = newBvh(0, 30000, 0, 30000);
            final int total = 1100;
            for (int i = 0; i < total; i++) {
                bvh.addObject("large-" + i, 500 + (i % 50) * 40, 500 + (i / 50) * 40, 50, 50);
            }
            bvh.ensureBuilt();

            assertEquals(total, drain(bvh.getCheckIterator(1500, 950, 4000, 4000)).size());

            final Iterator<@Nullable Object> crossThread = bvh.getCheckIterator(600, 500, 400, 200);
            final AtomicReference<Integer> drained = new AtomicReference<>(0);
            final Thread consumer = new Thread(() -> {
                drained.set(drain(crossThread).size());
                assertFalse(crossThread.hasNext());
            }, "bvh-cross-thread-consumer");
            consumer.start();
            try {
                consumer.join(10_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
            assertTrue(drained.get() > 1);
            assertFalse(crossThread.hasNext());
        });
    }

}
