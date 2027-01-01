package github.kasuminova.ssoptimizer.common.combat.ai.grid;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 CollisionGridBvh 的每线程快照迭代器池不变量：
 * 自然耗尽才清引用并归还、提前放弃不被覆写、跨线程消费不归还原线程池。
 * 每个用例在独立线程上运行，避免上一个用例遗留的未耗尽槽位影响本用例。
 */
class CollisionGridBvhIteratorPoolTest {

    private static final float CELL = 300.0f;

    @FunctionalInterface
    private interface Body {
        void run() throws Exception;
    }

    private static void onFreshThread(final Body body) throws Exception {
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
        assertFalse(thread.isAlive(), "测试线程超时未结束");
        final Throwable t = failure.get();
        if (t instanceof Error e) {
            throw e;
        }
        if (t instanceof Exception e) {
            throw e;
        }
        if (t != null) {
            throw new RuntimeException(t);
        }
    }

    @Test
    void sequentialDrainReusesPooledIteratorAndMatchesQueryIntoOrder() throws Exception {
        onFreshThread(() -> {
            final CollisionGridBvh bvh = newBvh(0, 9000, 0, 9000, CELL);
            final List<Object> expected = addCluster(bvh, 3000, 3000, 5, 150.0f);
            bvh.ensureBuilt();
            final ObjectArrayList<Object> into = new ObjectArrayList<>();
            bvh.queryInto(3000, 3000, 900, 900, into);
            assertEquals(expected, new ArrayList<>(into));

            final Iterator<Object> first = bvh.getCheckIterator(3000, 3000, 900, 900);
            assertEquals(expected, drain(first));
            assertFalse(first.hasNext(), "耗尽后 hasNext 必须为 false");
            assertFalse(first.hasNext(), "重复 hasNext 必须稳定返回 false");
            assertThrows(NoSuchElementException.class, first::next);
            assertThrows(UnsupportedOperationException.class, first::remove);

            for (int round = 0; round < 32; round++) {
                final Iterator<Object> reused = bvh.getCheckIterator(3000, 3000, 900, 900);
                assertSame(first, reused, "前一个迭代器自然耗尽后应复用同一池槽位");
                assertEquals(expected, drain(reused), "复用后内容与顺序必须一致，round=" + round);
                assertFalse(reused.hasNext());
                assertFalse(reused.hasNext());
            }
        });
    }

    @Test
    void singleHitIteratorPreservesSemantics() throws Exception {
        onFreshThread(() -> {
            final CollisionGridBvh bvh = newBvh(0, 9000, 0, 9000, CELL);
            final Object only = new Object();
            bvh.addObject(only, 1200, 1200, 100, 100);
            bvh.ensureBuilt();

            final Iterator<Object> first = bvh.getCheckIterator(1200, 1200, 100, 100);
            assertTrue(first.hasNext());
            assertSame(only, first.next());
            assertFalse(first.hasNext());
            assertFalse(first.hasNext());
            assertThrows(NoSuchElementException.class, first::next);
            assertThrows(UnsupportedOperationException.class, first::remove);

            final Iterator<Object> second = bvh.getCheckIterator(1200, 1200, 100, 100);
            assertTrue(second.hasNext());
            assertSame(only, second.next());
            assertFalse(second.hasNext());
        });
    }

    @Test
    void nestedTwoFourAndSixConcurrentIteratorsNeverInterfere() throws Exception {
        onFreshThread(() -> {
            for (final int depth : new int[]{2, 4, 6}) {
                final CollisionGridBvh bvh = newBvh(0, 18000, 0, 9000, CELL);
                final float[][] windows = new float[depth][4];
                final List<List<Object>> expected = new ArrayList<>();
                final ObjectArrayList<Object> scratch = new ObjectArrayList<>();
                for (int d = 0; d < depth; d++) {
                    final float cx = 1200.0f + d * 2400.0f;
                    addCluster(bvh, cx, 3000, 3 + d, 80.0f);
                    windows[d] = new float[]{cx, 3000, 1200, 1200};
                }
                bvh.ensureBuilt();
                for (int d = 0; d < depth; d++) {
                    bvh.queryInto(windows[d][0], windows[d][1], windows[d][2], windows[d][3], scratch);
                    expected.add(new ArrayList<>(scratch));
                }

                final List<Iterator<Object>> iters = new ArrayList<>();
                for (int d = 0; d < depth; d++) {
                    iters.add(bvh.getCheckIterator(windows[d][0], windows[d][1], windows[d][2], windows[d][3]));
                }
                for (int d = 0; d < depth; d++) {
                    for (int e = d + 1; e < depth; e++) {
                        assertNotSame(iters.get(d), iters.get(e), "同时持有的迭代器不得共享同一实例");
                    }
                }

                final List<List<Object>> actual = new ArrayList<>();
                for (int d = 0; d < depth; d++) {
                    actual.add(new ArrayList<>());
                }
                boolean progressed = true;
                while (progressed) {
                    progressed = false;
                    for (int d = 0; d < depth; d++) {
                        final Iterator<Object> it = iters.get(d);
                        if (it.hasNext()) {
                            actual.get(d).add(it.next());
                            progressed = true;
                        }
                    }
                }
                for (int d = 0; d < depth; d++) {
                    assertEquals(expected.get(d), actual.get(d), "嵌套 depth=" + depth + " 层 " + d + " 内容及顺序被污染");
                    assertFalse(iters.get(d).hasNext());
                }
            }
        });
    }

    @Test
    void abandonedIteratorsKeepOriginalSnapshotAcrossLaterQueries() throws Exception {
        for (final int abandonedCount : new int[]{1, 5}) {
            onFreshThread(() -> checkAbandonedIterators(abandonedCount));
        }
    }

    private static void checkAbandonedIterators(final int abandonedCount) {
        final CollisionGridBvh bvh = newBvh(0, 18000, 0, 9000, CELL);
        final float[][] windows = new float[abandonedCount][4];
        final List<List<Object>> expected = new ArrayList<>();
        for (int a = 0; a < abandonedCount; a++) {
            final float cx = 1200.0f + a * 2400.0f;
            final List<Object> cluster = addCluster(bvh, cx, 3000, 4, 80.0f);
            expected.add(cluster);
            windows[a] = new float[]{cx, 3000, 1200, 1200};
        }
        bvh.ensureBuilt();

        final List<Iterator<Object>> abandoned = new ArrayList<>();
        final List<Object> alreadyConsumed = new ArrayList<>();
        for (int a = 0; a < abandonedCount; a++) {
            final Iterator<Object> it = bvh.getCheckIterator(windows[a][0], windows[a][1], windows[a][2], windows[a][3]);
            alreadyConsumed.add(it.next());
            abandoned.add(it);
        }

        // 发起多轮新查询并完整耗尽：不得覆写上面提前 break 留下的任何快照。
        final ObjectArrayList<Object> scratch = new ObjectArrayList<>();
        final int totalExpected = 4 * abandonedCount;
        for (int round = 0; round < 10; round++) {
            final int w = round % abandonedCount;
            final Iterator<Object> fresh = bvh.getCheckIterator(windows[w][0], windows[w][1], windows[w][2], windows[w][3]);
            for (int k = 0; k < 2; k++) {
                assertTrue(fresh.hasNext());
                fresh.next();
            }
            while (fresh.hasNext()) {
                fresh.next();
            }
            assertFalse(fresh.hasNext());
            bvh.queryInto(9000, 3000, 18000, 9000, scratch);
            assertEquals(totalExpected, scratch.size());
        }

        for (int a = 0; a < abandonedCount; a++) {
            final List<Object> got = new ArrayList<>();
            got.add(alreadyConsumed.get(a));
            got.addAll(drain(abandoned.get(a)));
            assertEquals(expected.get(a), got,
                    "提前 break 的迭代器快照被后续查询覆写，abandonedCount=" + abandonedCount + ", idx=" + a);
            assertFalse(abandoned.get(a).hasNext());
        }
    }

    @Test
    void crossThreadConsumptionDoesNotReturnSlotToOwnerThreadPool() throws Exception {
        onFreshThread(() -> {
            final CollisionGridBvh bvh = newBvh(0, 9000, 0, 9000, CELL);
            final List<Object> expected = addCluster(bvh, 3000, 3000, 5, 150.0f);
            bvh.addObject(new Object(), 4000, 4000, 60, 60);
            bvh.ensureBuilt();

            final Iterator<Object> crossThread = bvh.getCheckIterator(3000, 3000, 900, 900);
            final ExecutorService pool = Executors.newSingleThreadExecutor();
            final List<Object> workerResult;
            try {
                final Future<List<Object>> future = pool.submit(() -> drain(crossThread));
                workerResult = future.get(30, TimeUnit.SECONDS);
            } finally {
                pool.shutdownNow();
            }
            assertEquals(expected, workerResult, "跨线程消费内容必须完整准确");
            assertFalse(crossThread.hasNext());
            assertFalse(crossThread.hasNext(), "重复 hasNext 不得再次归还或改变状态");

            final Iterator<Object> next = bvh.getCheckIterator(3000, 3000, 900, 900);
            assertNotSame(crossThread, next, "跨线程消费的迭代器不得归还原线程池");
            assertEquals(expected, drain(next), "原线程后续查询内容必须准确");
            final Iterator<Object> after = bvh.getCheckIterator(3000, 3000, 900, 900);
            assertSame(next, after, "原线程后续查询应复用本线程归还的槽位");
            assertEquals(expected, drain(after));
        });
    }

    @Test
    void earlyBreakDoesNotPinPoolAndLaterExhaustingQueriesStillReuse() throws Exception {
        onFreshThread(() -> {
            final CollisionGridBvh bvh = newBvh(0, 9000, 0, 9000, CELL);
            final List<Object> expected = addCluster(bvh, 3000, 3000, 6, 120.0f);
            bvh.ensureBuilt();

            // 连续 8 次提前 break（超过 4 槽空闲栈上限），模拟 AI 循环提前中断。
            final List<Iterator<Object>> abandoned = new ArrayList<>();
            final List<Object> firstElements = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                final Iterator<Object> it = bvh.getCheckIterator(3000, 3000, 900, 900);
                assertTrue(it.hasNext());
                firstElements.add(it.next());
                abandoned.add(it);
            }

            // 池不得被钉死：后续正常耗尽查询应立刻自愈并恢复复用。
            final Iterator<Object> q1 = bvh.getCheckIterator(3000, 3000, 900, 900);
            assertEquals(expected, drain(q1));
            final Iterator<Object> q2 = bvh.getCheckIterator(3000, 3000, 900, 900);
            assertSame(q1, q2, "提前 break 后空闲栈应自愈，正常耗尽的迭代器必须恢复复用");
            assertEquals(expected, drain(q2));

            // 之前提前 break 留下的 8 个迭代器仍完整保留原始快照。
            for (int i = 0; i < abandoned.size(); i++) {
                final List<Object> got = new ArrayList<>();
                got.add(firstElements.get(i));
                got.addAll(drain(abandoned.get(i)));
                assertEquals(expected, got, "提前 break 迭代器 #" + i + " 快照不应被后续复用查询覆写");
            }
        });
    }

    private static List<Object> addCluster(final CollisionGridBvh bvh, final float cx, final float cy,
                                           final int count, final float spacing) {
        final List<Object> objects = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            final Object obj = new Object();
            objects.add(obj);
            bvh.addObject(obj, cx + (i - (count - 1) * 0.5f) * spacing, cy, 60, 60);
        }
        return objects;
    }

    private static CollisionGridBvh newBvh(final float minX, final float maxX,
                                           final float minY, final float maxY,
                                           final float cellSize) {
        final int baseX = -((int) Math.floor(minX / cellSize));
        final int gridWidth = baseX + (int) Math.ceil(maxX / cellSize);
        final int baseY = -((int) Math.floor(minY / cellSize));
        final int gridHeight = baseY + (int) Math.ceil(maxY / cellSize);
        return new CollisionGridBvh(baseX, baseY, gridWidth, gridHeight, cellSize);
    }

    private static List<Object> drain(final Iterator<Object> it) {
        final List<Object> out = new ArrayList<>();
        while (it.hasNext()) {
            out.add(it.next());
        }
        return out;
    }
}
