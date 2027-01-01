package github.kasuminova.ssoptimizer.common.combat.ai.grid;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CollisionGridBvhCompactTest {

    private static final float GRID_MIN = -10000.0f;
    private static final float GRID_MAX = 10000.0f;
    private static final float CELL     = 300.0f;

    @Test
    void compactTreeNodesFollowDfsPreorderAndBoundsUnion() {
        final Random rng = new Random(20261222L);
        final int[] sizes = {1, 4, 5, 17, 64, 257};
        for (final int n : sizes) {
            final int[] minX = new int[n];
            final int[] minY = new int[n];
            final int[] maxX = new int[n];
            final int[] maxY = new int[n];
            for (int i = 0; i < n; i++) {
                minX[i] = rng.nextInt(90);
                minY[i] = rng.nextInt(90);
                maxX[i] = minX[i] + rng.nextInt(6);
                maxY[i] = minY[i] + rng.nextInt(6);
            }
            final CollisionGridBvhBuild.CompactTree tree = CollisionGridBvhBuild.buildCompact(minX, minY, maxX, maxY, n);
            final boolean[] covered = new boolean[n];
            final int visitedNodes = validateCompactNode(tree, 0, minX, minY, maxX, maxY, covered);
            assertEquals(tree.nodeCount(), visitedNodes, "n=" + n);
            for (int i = 0; i < n; i++) {
                assertTrue(covered[i], "条目 " + i + " 未被叶子覆盖");
            }
        }
    }

    @Test
    void radixSortMortonCovers16BitWide32BitAndStability() {
        final int[] smallKeys = {10, 3, 10, 1, 3, 0, 255, 10};
        final int[] smallOrder = {0, 1, 2, 3, 4, 5, 6, 7};
        CollisionGridBvhBuild.radixSortByMorton(smallKeys, smallOrder, smallKeys.length, 255);
        assertSortedAndStable(new int[]{10, 3, 10, 1, 3, 0, 255, 10}, smallOrder);

        final Random rng = new Random(88881234L);
        final int[] maxCoords = {120, 500, 50000};
        for (final int maxCoord : maxCoords) {
            final int n = 300;
            final int[] origKeys = new int[n];
            final int[] keys = new int[n];
            final int[] order = new int[n];
            int orKeys = 0;
            for (int i = 0; i < n; i++) {
                final int x = rng.nextInt(maxCoord);
                final int y = rng.nextInt(maxCoord);
                final int code = CollisionGridBvhBuild.morton2D(x, y);
                origKeys[i] = code;
                keys[i] = code;
                order[i] = i;
                orKeys |= code;
            }
            CollisionGridBvhBuild.radixSortByMorton(keys, order, n, orKeys);
            assertSortedAndStable(origKeys, order);
        }
    }

    @Test
    void partialSubtractionGhostEntriesAndOverflowCompactionRebuild() {
        final ReferenceGrid ref = new ReferenceGrid(0, 9000, 0, 9000, CELL);
        final CollisionGridBvh bvh = newBvh(0, 9000, 0, 9000, CELL);

        final Object ghost = new Object();
        ref.addObject(ghost, 3000, 3000, 1800, 1800);
        bvh.addObject(ghost, 3000, 3000, 1800, 1800);

        final Random rng = new Random(314159L);
        for (int i = 0; i < 60; i++) {
            final Object obj = new Object();
            final float x = 300 + rng.nextFloat() * 8400;
            final float y = 300 + rng.nextFloat() * 8400;
            ref.addObject(obj, x, y, 240, 240);
            bvh.addObject(obj, x, y, 240, 240);
        }
        bvh.ensureBuilt();
        assertTrue(bvh.isFastUniqueReadOnly(), "无重复且未移除时应启用无去重快路径");

        ref.removeObject(ghost, 3000, 3000, 600, 600);
        bvh.removeObject(ghost, 3000, 3000, 600, 600);
        assertFalse(bvh.isFastUniqueReadOnly());
        assertFalse(drainToSet(bvh.getCheckIterator(3000, 3000, 100, 100)).contains(ghost));
        assertTrue(drainToSet(bvh.getCheckIterator(2200, 3000, 100, 100)).contains(ghost));

        for (int i = 0; i < 40; i++) {
            final Object extra = i == 5 ? ghost : new Object();
            final float x = 600 + i * 180.0f;
            final float y = 600 + (i % 10) * 600.0f;
            ref.addObject(extra, x, y, 300, 300);
            bvh.addObject(extra, x, y, 300, 300);
            if (i % 7 == 0) {
                final float qx = 300 + rng.nextFloat() * 8400;
                final float qy = 300 + rng.nextFloat() * 8400;
                assertEquals(
                        drainToSet(ref.getCheckIterator(qx, qy, 1800, 1800)),
                        drainToSet(bvh.getCheckIterator(qx, qy, 1800, 1800)),
                        "溢出增量阶段第 " + i + " 步查询不一致");
            }
        }
        for (int q = 0; q < 100; q++) {
            final float qx = rng.nextFloat() * 9000;
            final float qy = rng.nextFloat() * 9000;
            final float qw = 200 + rng.nextFloat() * 3000;
            final float qh = 200 + rng.nextFloat() * 3000;
            assertEquals(
                    drainToSet(ref.getCheckIterator(qx, qy, qw, qh)),
                    drainToSet(bvh.getCheckIterator(qx, qy, qw, qh)),
                    "重建后查询 #" + q + " 不一致");
        }
    }

    @Test
    void reentrantNestedQueriesPreserveOuterTraversalOnPrimaryAndWorkerThreads() throws Exception {
        final CollisionGridBvh bvh = newBvh(0, 6000, 0, 6000, CELL);
        final Object innerTarget = new Object();
        final AtomicBoolean armed = new AtomicBoolean(false);
        final List<Set<Object>> nestedResults = new ArrayList<>();
        final Object reentrantKey = new Object() {
            @Override
            public int hashCode() {
                if (armed.compareAndSet(true, false)) {
                    nestedResults.add(drainToSet(bvh.getCheckIterator(4800, 4800, 600, 600)));
                }
                return 29;
            }

            @Override
            public boolean equals(final Object other) {
                return this == other;
            }
        };

        bvh.addObject(reentrantKey, 900, 900, 300, 300);
        bvh.addObject(innerTarget, 4800, 4800, 300, 300);
        for (int i = 0; i < 40; i++) {
            bvh.addObject(new Object(), 300 + i * 120, 300 + i * 120, 120, 120);
        }
        bvh.ensureBuilt();

        armed.set(true);
        final Set<Object> mainOuter = drainToSet(bvh.getCheckIterator(900, 900, 300, 300));
        assertTrue(mainOuter.contains(reentrantKey));
        assertEquals(1, nestedResults.size());
        assertTrue(nestedResults.get(0).contains(innerTarget));

        final ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            pool.submit(() -> {
                armed.set(true);
                final Set<Object> workerOuter = drainToSet(bvh.getCheckIterator(900, 900, 300, 300));
                assertTrue(workerOuter.contains(reentrantKey));
                assertEquals(2, nestedResults.size());
                assertTrue(nestedResults.get(1).contains(innerTarget));
                assertTrue(drainToSet(bvh.getCheckIterator(4800, 4800, 600, 600)).contains(innerTarget));
            }).get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentReadOnlyQueriesAfterEnsureBuiltRemainDeterministic() throws Exception {
        final CollisionGridBvh bvh = newBvh(GRID_MIN, GRID_MAX, GRID_MIN, GRID_MAX, CELL);
        final List<Object> objects = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            final Object obj = new Object();
            objects.add(obj);
            final float x = GRID_MIN + (i % 20) * 900.0f;
            final float y = GRID_MIN + (i / 20) * 900.0f;
            bvh.addIndexedObject(obj, i, x, y, 600.0f, 600.0f);
        }
        bvh.ensureBuilt();
        assertTrue(bvh.isFastUniqueReadOnly());

        final float[][] windows = {
                {0.0f, 0.0f, 20000.0f, 20000.0f},
                {-6000.0f, -6000.0f, 4000.0f, 4000.0f},
                {-9000.0f, 0.0f, 12000.0f, 3000.0f},
                {5000.0f, 5000.0f, 3000.0f, 3000.0f},
        };
        final List<List<Object>> expectedIter = new ArrayList<>();
        final List<IntArrayList> expectedIndices = new ArrayList<>();
        for (final float[] w : windows) {
            expectedIter.add(drainToList(bvh.getCheckIterator(w[0], w[1], w[2], w[3])));
            final IntArrayList idx = new IntArrayList();
            bvh.queryIndicesAfter(150, w[0], w[1], w[2], w[3], idx);
            expectedIndices.add(idx);
        }

        final int threads = 8;
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        final CountDownLatch start = new CountDownLatch(1);
        final List<Future<?>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                final int offset = t;
                futures.add(pool.submit(() -> {
                    start.await();
                    final ObjectArrayList<Object> listOut = new ObjectArrayList<>();
                    final IntArrayList idxOut = new IntArrayList();
                    for (int round = 0; round < 150; round++) {
                        final int wIdx = (round + offset) % windows.length;
                        final float[] w = windows[wIdx];
                        final List<Object> iterRes = drainToList(bvh.getCheckIterator(w[0], w[1], w[2], w[3]));
                        bvh.queryInto(w[0], w[1], w[2], w[3], listOut);
                        bvh.queryIndicesAfter(150, w[0], w[1], w[2], w[3], idxOut);

                        final List<Object> refList = expectedIter.get(wIdx);
                        assertEquals(refList.size(), iterRes.size());
                        assertEquals(refList.size(), listOut.size());
                        for (int i = 0; i < refList.size(); i++) {
                            assertSame(refList.get(i), iterRes.get(i));
                            assertSame(refList.get(i), listOut.get(i));
                        }
                        assertEquals(expectedIndices.get(wIdx), idxOut);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (final Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void queryIndicesAfterAndIteratorCardinalitySemantics() {
        final ReferenceGrid ref = new ReferenceGrid(GRID_MIN, GRID_MAX, GRID_MIN, GRID_MAX, CELL);
        final CollisionGridBvh bvh = newBvh(GRID_MIN, GRID_MAX, GRID_MIN, GRID_MAX, CELL);
        final Random rng = new Random(7772026L);

        final int count = 300;
        final Object[] entities = new Object[count];
        final float[][] rects = new float[count][4];
        for (int i = 0; i < count; i++) {
            entities[i] = new Object();
            rects[i][0] = GRID_MIN + rng.nextFloat() * (GRID_MAX - GRID_MIN);
            rects[i][1] = GRID_MIN + rng.nextFloat() * (GRID_MAX - GRID_MIN);
            rects[i][2] = 60.0f + rng.nextFloat() * 400.0f;
            rects[i][3] = rects[i][2];
            ref.addObject(entities[i], rects[i][0], rects[i][1], rects[i][2], rects[i][3]);
            bvh.addIndexedObject(entities[i], i, rects[i][0], rects[i][1], rects[i][2], rects[i][3]);
        }
        bvh.ensureBuilt();

        final IntArrayList idxOut = new IntArrayList();
        final ObjectArrayList<Object> objOut = new ObjectArrayList<>();
        for (int i = 0; i < count; i++) {
            final float[] r = rects[i];
            ref.removeObject(entities[i], r[0], r[1], r[2], r[3]);
            final Set<Object> expected = drainToSet(ref.getCheckIterator(r[0], r[1], r[2], r[3]));
            expected.remove(entities[i]);

            bvh.queryIndicesAfter(i, r[0], r[1], r[2], r[3], idxOut);
            final Set<Object> actual = new HashSet<>();
            for (int k = 0; k < idxOut.size(); k++) {
                final int otherIdx = idxOut.getInt(k);
                assertTrue(otherIdx > i, "返回下标必须严格大于当前实体下标");
                assertTrue(actual.add(entities[otherIdx]), "同一候选下标不得重复出现");
            }
            assertEquals(expected, actual, "实体 " + i + " 的 queryIndicesAfter 结果与原版移除法不等价");
        }

        final CollisionGridBvh tiny = newBvh(0, 3000, 0, 3000, CELL);
        final Object only = new Object();
        tiny.addObject(only, 600, 600, 100, 100);
        tiny.addIndexedObject(only, 0, 1200, 1200, 100, 100);
        tiny.ensureBuilt();
        tiny.queryIndicesAfter(-10, 600, 600, 100, 100, idxOut);
        assertTrue(idxOut.isEmpty(), "未绑定下标的条目不得因负阈值返回 -1");

        final CollisionGridBvh singleGrid = newBvh(0, 3000, 0, 3000, CELL);
        singleGrid.addObject(only, 600, 600, 100, 100);
        singleGrid.ensureBuilt();

        final Iterator<Object> emptyIt = singleGrid.getCheckIterator(2400, 2400, 100, 100);
        assertFalse(emptyIt.hasNext());
        assertThrows(NoSuchElementException.class, emptyIt::next);
        assertThrows(UnsupportedOperationException.class, emptyIt::remove);

        final Iterator<Object> singleIt = singleGrid.getCheckIterator(600, 600, 100, 100);
        assertTrue(singleIt.hasNext());
        assertSame(only, singleIt.next());
        assertFalse(singleIt.hasNext());
        assertThrows(NoSuchElementException.class, singleIt::next);
        assertThrows(UnsupportedOperationException.class, singleIt::remove);

        singleGrid.queryInto(600, 600, 100, 100, objOut);
        assertEquals(1, objOut.size());
        assertSame(only, objOut.get(0));
    }

    @Test
    void updateObjectInPlaceRefitAvoidsRebuildAndMatchesReference() {
        final ReferenceGrid ref = new ReferenceGrid(0, 9000, 0, 9000, CELL);
        final CollisionGridBvh bvh = newBvh(0, 9000, 0, 9000, CELL);
        final Random rng = new Random(20261226L);

        final int count = 120;
        final Object[] ships = new Object[count];
        final float[] sx = new float[count];
        final float[] sy = new float[count];
        final float size = 200.0f;
        for (int i = 0; i < count; i++) {
            ships[i] = new Object();
            sx[i] = 600.0f + rng.nextFloat() * 7800.0f;
            sy[i] = 600.0f + rng.nextFloat() * 7800.0f;
            ref.addObject(ships[i], sx[i], sy[i], size, size);
            bvh.addObject(ships[i], sx[i], sy[i], size, size);
        }
        bvh.ensureBuilt();
        assertEquals(1, bvh.snapshotBuildCount());
        assertTrue(bvh.isFastUniqueReadOnly());

        for (int i = 0; i < 40; i++) {
            bvh.updateObject(ships[i], sx[i], sy[i], size, size);
        }
        assertEquals(1, bvh.snapshotBuildCount());
        assertEquals(0, bvh.currentRefitCount());
        assertFalse(bvh.isRemoveIndexAllocated());
        assertTrue(bvh.isFastUniqueReadOnly());

        for (int i = 0; i < 30; i++) {
            final float nx = 600.0f + rng.nextFloat() * 7800.0f;
            final float ny = 600.0f + rng.nextFloat() * 7800.0f;
            ref.removeObject(ships[i], sx[i], sy[i], size, size);
            ref.addObject(ships[i], nx, ny, size, size);
            bvh.updateObject(ships[i], nx, ny, size, size);
            sx[i] = nx;
            sy[i] = ny;
        }
        bvh.ensureBuilt();
        assertEquals(1, bvh.snapshotBuildCount(), "未超过 refit 阈值时不应整树重建");
        assertTrue(bvh.currentRefitCount() > 0);
        assertFalse(bvh.isRemoveIndexAllocated(), "唯一对象原地更新不应构建 HashMap removeIndex");
        assertTrue(bvh.isFastUniqueReadOnly(), "唯一对象原地 refit 后应保持快路径");

        for (int q = 0; q < 80; q++) {
            final float qx = rng.nextFloat() * 9000.0f;
            final float qy = rng.nextFloat() * 9000.0f;
            final float qw = 300.0f + rng.nextFloat() * 2400.0f;
            final float qh = 300.0f + rng.nextFloat() * 2400.0f;
            assertEquals(
                    drainToSet(ref.getCheckIterator(qx, qy, qw, qh)),
                    drainToSet(bvh.getCheckIterator(qx, qy, qw, qh)),
                    "原地 refit 阶段查询 #" + q + " 不一致");
        }

        for (int round = 0; round < 100; round++) {
            final int i = round % count;
            final float nx = (round % 2 == 0) ? 450.0f : 8550.0f;
            final float ny = (round % 3 == 0) ? 450.0f : 8550.0f;
            ref.removeObject(ships[i], sx[i], sy[i], size, size);
            ref.addObject(ships[i], nx, ny, size, size);
            bvh.updateObject(ships[i], nx, ny, size, size);
            sx[i] = nx;
            sy[i] = ny;
        }
        bvh.ensureBuilt();
        assertTrue(bvh.snapshotBuildCount() >= 2, "超过 refit 阈值后应触发重建收紧包围盒");
        assertEquals(0, bvh.currentRefitCount(), "重建后 refit 计数应归零");

        for (int q = 0; q < 80; q++) {
            final float qx = rng.nextFloat() * 9000.0f;
            final float qy = rng.nextFloat() * 9000.0f;
            final float qw = 300.0f + rng.nextFloat() * 2400.0f;
            final float qh = 300.0f + rng.nextFloat() * 2400.0f;
            assertEquals(
                    drainToSet(ref.getCheckIterator(qx, qy, qw, qh)),
                    drainToSet(bvh.getCheckIterator(qx, qy, qw, qh)),
                    "超阈值重建后查询 #" + q + " 不一致");
        }
    }

    @Test
    void updateObjectHandlesMissingDuplicateMultiRectAndOutOfBounds() {
        final CollisionGridBvh bvh = newBvh(0, 9000, 0, 9000, CELL);
        final Object spawned = new Object();
        final Object dup = new Object();
        final Object carved = new Object();
        final Object leaving = new Object();

        bvh.addObject(dup, 1200, 1200, 300, 300);
        bvh.addObject(dup, 6000, 6000, 300, 300);
        bvh.addObject(carved, 3000, 3000, 1800, 1800);
        bvh.addObject(leaving, 4500, 4500, 300, 300);
        bvh.ensureBuilt();

        bvh.updateObject(spawned, 900, 900, 200, 200);
        assertTrue(drainToSet(bvh.getCheckIterator(900, 900, 100, 100)).contains(spawned));
        bvh.updateObject(spawned, 7500, 7500, 200, 200);
        assertFalse(drainToSet(bvh.getCheckIterator(900, 900, 100, 100)).contains(spawned));
        assertTrue(drainToSet(bvh.getCheckIterator(7500, 7500, 100, 100)).contains(spawned));

        bvh.updateObject(dup, 1350, 1350, 300, 300);
        assertTrue(drainToSet(bvh.getCheckIterator(1350, 1350, 100, 100)).contains(dup));
        assertTrue(drainToSet(bvh.getCheckIterator(6000, 6000, 100, 100)).contains(dup));

        bvh.removeObject(carved, 3000, 3000, 600, 600);
        bvh.updateObject(carved, 5400, 2100, 300, 300);
        assertFalse(drainToSet(bvh.getCheckIterator(2200, 3000, 100, 100)).contains(carved));
        assertTrue(drainToSet(bvh.getCheckIterator(5400, 2100, 100, 100)).contains(carved));

        bvh.updateObject(leaving, -5000, -5000, 100, 100);
        assertFalse(drainToSet(bvh.getCheckIterator(4500, 4500, 300, 300)).contains(leaving));
        assertFalse(drainToSet(bvh.getCheckIterator(0, 0, 9000, 9000)).contains(leaving));
    }

    @Test
    void buildScratchIsReusedAcrossInstancesWithoutStaleData() {
        final CollisionGridBvh first = newBvh(0, 9000, 0, 9000, CELL);
        final CollisionGridBvh second = newBvh(0, 9000, 0, 9000, CELL);
        final Object firstOnly = new Object();
        final Object secondOnly = new Object();
        final Object overlapping = new Object();
        final ReferenceGrid ref = new ReferenceGrid(0, 9000, 0, 9000, CELL);

        first.addObject(firstOnly, 600, 600, 300, 300);
        first.addObject(overlapping, 3000, 3000, 600, 600);
        ref.addObject(firstOnly, 600, 600, 300, 300);
        ref.addObject(overlapping, 3000, 3000, 600, 600);
        first.ensureBuilt();

        second.addObject(secondOnly, 7500, 7500, 300, 300);
        second.addObject(overlapping, 4200, 4200, 600, 600);
        ref.removeObject(firstOnly, 600, 600, 300, 300);
        ref.removeObject(overlapping, 3000, 3000, 600, 600);
        ref.addObject(secondOnly, 7500, 7500, 300, 300);
        ref.addObject(overlapping, 4200, 4200, 600, 600);
        second.ensureBuilt();

        assertEquals(Set.of(overlapping), drainToSet(second.getCheckIterator(4200, 4200, 1000, 1000)));
        assertFalse(drainToSet(second.getCheckIterator(7500, 7500, 100, 100)).contains(firstOnly));
        assertEquals(drainToSet(second.getCheckIterator(0, 0, 9000, 9000)),
                drainToSet(ref.getCheckIterator(0, 0, 9000, 9000)));

        first.addObject(secondOnly, 1200, 1200, 200, 200);
        first.ensureBuilt();
        assertEquals(Set.of(secondOnly), drainToSet(first.getCheckIterator(1200, 1200, 100, 100)));
        assertFalse(drainToSet(first.getCheckIterator(1200, 1200, 100, 100)).contains(firstOnly));
    }

    @Test
    void ensureUniqueSlotIndexScalesAtBoundaryAndUpdateObjectMatchesReference() {
        final CollisionGridBvh bvh = newBvh(0, 12000, 0, 12000, CELL);
        final ReferenceGrid ref = new ReferenceGrid(0, 12000, 0, 12000, CELL);
        final int count = 300;
        final Object[] objects = new Object[count];
        final float[] xs = new float[count];
        final float[] ys = new float[count];
        for (int i = 0; i < count; i++) {
            objects[i] = new Object();
            xs[i] = 300.0f + (i % 30) * 380.0f;
            ys[i] = 300.0f + (i / 30) * 900.0f;
            bvh.addObject(objects[i], xs[i], ys[i], 100, 100);
            ref.addObject(objects[i], xs[i], ys[i], 100, 100);
        }
        bvh.updateObject(objects[0], xs[0], ys[0], 100, 100);
        bvh.ensureBuilt();

        for (int i = 0; i < count; i += 7) {
            final float nx = 400.0f + ((i * 37) % 11000);
            final float ny = 400.0f + ((i * 53) % 11000);
            ref.removeObject(objects[i], xs[i], ys[i], 100, 100);
            ref.addObject(objects[i], nx, ny, 100, 100);
            bvh.updateObject(objects[i], nx, ny, 100, 100);
            xs[i] = nx;
            ys[i] = ny;
        }
        for (int q = 0; q < 40; q++) {
            final float qx = 300.0f + (q * 271) % 11400;
            final float qy = 300.0f + (q * 431) % 11400;
            assertEquals(drainToSet(ref.getCheckIterator(qx, qy, 800, 800)),
                    drainToSet(bvh.getCheckIterator(qx, qy, 800, 800)),
                    "updateObject boundary query #" + q);
        }
    }

    private static int validateCompactNode(final CollisionGridBvhBuild.CompactTree tree,
                                           final int nodeOff,
                                           final int[] minX, final int[] minY,
                                           final int[] maxX, final int[] maxY,
                                           final boolean[] covered) {
        final int[] nodes = tree.nodes;
        final int leafCount = nodes[nodeOff + CollisionGridBvhBuild.OFF_COUNT];
        if (leafCount > 0) {
            assertTrue(leafCount <= CollisionGridBvhBuild.LEAF_CAPACITY);
            final int start = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
            int lo = Integer.MAX_VALUE;
            int to = Integer.MAX_VALUE;
            int hi = Integer.MIN_VALUE;
            int bo = Integer.MIN_VALUE;
            for (int i = start; i < start + leafCount; i++) {
                final int e = tree.entryOrder[i];
                assertFalse(covered[e], "条目 " + e + " 重复覆盖");
                covered[e] = true;
                final int lb = i << 2;
                assertEquals(minX[e], tree.leafBounds[lb]);
                assertEquals(minY[e], tree.leafBounds[lb + 1]);
                assertEquals(maxX[e], tree.leafBounds[lb + 2]);
                assertEquals(maxY[e], tree.leafBounds[lb + 3]);
                lo = Math.min(lo, minX[e]);
                to = Math.min(to, minY[e]);
                hi = Math.max(hi, maxX[e]);
                bo = Math.max(bo, maxY[e]);
            }
            assertEquals(lo, nodes[nodeOff + CollisionGridBvhBuild.OFF_MIN_X]);
            assertEquals(to, nodes[nodeOff + CollisionGridBvhBuild.OFF_MIN_Y]);
            assertEquals(hi, nodes[nodeOff + CollisionGridBvhBuild.OFF_MAX_X]);
            assertEquals(bo, nodes[nodeOff + CollisionGridBvhBuild.OFF_MAX_Y]);
            return 1;
        }
        final int leftOff = nodeOff + CollisionGridBvhBuild.NODE_STRIDE;
        final int rightOff = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
        final int leftNodes = validateCompactNode(tree, leftOff, minX, minY, maxX, maxY, covered);
        assertEquals(leftOff + leftNodes * CollisionGridBvhBuild.NODE_STRIDE, rightOff, "必须满足 DFS 先序紧凑排布");
        final int rightNodes = validateCompactNode(tree, rightOff, minX, minY, maxX, maxY, covered);
        assertEquals(
                Math.min(nodes[leftOff + CollisionGridBvhBuild.OFF_MIN_X], nodes[rightOff + CollisionGridBvhBuild.OFF_MIN_X]),
                nodes[nodeOff + CollisionGridBvhBuild.OFF_MIN_X]);
        assertEquals(
                Math.min(nodes[leftOff + CollisionGridBvhBuild.OFF_MIN_Y], nodes[rightOff + CollisionGridBvhBuild.OFF_MIN_Y]),
                nodes[nodeOff + CollisionGridBvhBuild.OFF_MIN_Y]);
        assertEquals(
                Math.max(nodes[leftOff + CollisionGridBvhBuild.OFF_MAX_X], nodes[rightOff + CollisionGridBvhBuild.OFF_MAX_X]),
                nodes[nodeOff + CollisionGridBvhBuild.OFF_MAX_X]);
        assertEquals(
                Math.max(nodes[leftOff + CollisionGridBvhBuild.OFF_MAX_Y], nodes[rightOff + CollisionGridBvhBuild.OFF_MAX_Y]),
                nodes[nodeOff + CollisionGridBvhBuild.OFF_MAX_Y]);
        return 1 + leftNodes + rightNodes;
    }

    private static void assertSortedAndStable(final int[] origKeys, final int[] order) {
        for (int i = 1; i < order.length; i++) {
            final int prevIdx = order[i - 1];
            final int currIdx = order[i];
            final int cmp = Integer.compareUnsigned(origKeys[prevIdx], origKeys[currIdx]);
            assertTrue(cmp <= 0, "Morton 序在位置 " + i + " 处逆序");
            if (cmp == 0) {
                assertTrue(prevIdx < currIdx, "相同 Morton 键必须保持原插入稳定序");
            }
        }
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

    private static Set<Object> drainToSet(final Iterator<Object> it) {
        final Set<Object> set = new HashSet<>();
        while (it.hasNext()) {
            set.add(it.next());
        }
        return set;
    }

    private static List<Object> drainToList(final Iterator<Object> it) {
        final List<Object> list = new ArrayList<>();
        while (it.hasNext()) {
            list.add(it.next());
        }
        return list;
    }

    private static final class ReferenceGrid {
        private final float cellSize;
        private final int baseX;
        private final int baseY;
        private final int gridWidth;
        private final int gridHeight;
        private final List<Object>[][] cells;

        @SuppressWarnings("unchecked")
        ReferenceGrid(final float minX, final float maxX, final float minY, final float maxY, final float cellSize) {
            this.cellSize = cellSize;
            this.baseX = -((int) Math.floor(minX / cellSize));
            this.gridWidth = baseX + (int) Math.ceil(maxX / cellSize);
            this.baseY = -((int) Math.floor(minY / cellSize));
            this.gridHeight = baseY + (int) Math.ceil(maxY / cellSize);
            this.cells = new List[gridWidth][gridHeight];
        }

        void addObject(final Object object, final float cx, final float cy, final float w, final float h) {
            final int minX = (int) (baseX + (cx - w / 2.0f) / cellSize);
            final int minY = (int) (baseY + (cy - h / 2.0f) / cellSize);
            final int maxX = (int) (baseX + (cx + w / 2.0f) / cellSize);
            final int maxY = (int) (baseY + (cy + h / 2.0f) / cellSize);
            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) {
                    if (x < 0 || x >= gridWidth || y < 0 || y >= gridHeight) {
                        continue;
                    }
                    if (cells[x][y] == null) {
                        cells[x][y] = new ArrayList<>();
                    }
                    cells[x][y].add(object);
                }
            }
        }

        void removeObject(final Object object, final float cx, final float cy, final float w, final float h) {
            final int minX = (int) (baseX + (cx - w / 2.0f) / cellSize);
            final int minY = (int) (baseY + (cy - h / 2.0f) / cellSize);
            final int maxX = (int) (baseX + (cx + w / 2.0f) / cellSize);
            final int maxY = (int) (baseY + (cy + h / 2.0f) / cellSize);
            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) {
                    if (x < 0 || x >= gridWidth || y < 0 || y >= gridHeight || cells[x][y] == null) {
                        continue;
                    }
                    cells[x][y].remove(object);
                }
            }
        }

        Iterator<Object> getCheckIterator(final float cx, final float cy, final float w, final float h) {
            int minX = (int) (baseX + (cx - w / 2.0f) / cellSize);
            int minY = (int) (baseY + (cy - h / 2.0f) / cellSize);
            int maxX = (int) (baseX + (cx + w / 2.0f) / cellSize);
            int maxY = (int) (baseY + (cy + h / 2.0f) / cellSize);
            if (minX < 0) minX = 0;
            if (minY < 0) minY = 0;
            if (maxX >= gridWidth) maxX = gridWidth - 1;
            if (maxY >= gridHeight) maxY = gridHeight - 1;
            final LinkedHashSet<Object> result = new LinkedHashSet<>();
            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) {
                    if (cells[x][y] != null) {
                        result.addAll(cells[x][y]);
                    }
                }
            }
            return result.iterator();
        }
    }
}
