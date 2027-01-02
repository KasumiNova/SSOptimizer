package github.kasuminova.ssoptimizer.common.combat.ai.grid;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CollisionGridBvhReusePoolTest {

    private static void runOnFreshThread(final Runnable body) throws Throwable {
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread worker = new Thread(() -> {
            try {
                body.run();
            } catch (Throwable t) {
                failure.set(t);
            }
        }, "bvh-reuse-pool-test");
        worker.start();
        worker.join();
        if (failure.get() != null) {
            throw failure.get();
        }
    }

    @Test
    void recycleAndRebuildProducesExactQueriesAcrossVaryingSizes() throws Throwable {
        runOnFreshThread(() -> {
            final int baseX = 100;
            final int baseY = 100;
            final int gridWidth = 200;
            final int gridHeight = 200;
            final float cellSize = 100.0f;
            final int qMinX = Math.max(0, (int) (baseX + (300.0f - 600.0f / 2.0f) / cellSize));
            final int qMinY = Math.max(0, (int) (baseY + (300.0f - 600.0f / 2.0f) / cellSize));
            final int qMaxX = Math.min(gridWidth - 1, (int) (baseX + (300.0f + 600.0f / 2.0f) / cellSize));
            final int qMaxY = Math.min(gridHeight - 1, (int) (baseY + (300.0f + 600.0f / 2.0f) / cellSize));

            final int[] sizes = {0, 1, 5, 200, 10, 500, 32};
            for (final int size : sizes) {
                final CollisionGridBvh bvh = new CollisionGridBvh(baseX, baseY, gridWidth, gridHeight, cellSize);
                final Set<Object> expected = new HashSet<>();
                for (int i = 0; i < size; i++) {
                    final String item = "e-" + size + "-" + i;
                    final float x = (i % 25) * 120.0f;
                    final float y = (i / 25) * 120.0f;
                    bvh.addIndexedObject(item, i, x, y, 40.0f, 40.0f);
                    final int eMinX = Math.max(0, (int) (baseX + (x - 40.0f / 2.0f) / cellSize));
                    final int eMinY = Math.max(0, (int) (baseY + (y - 40.0f / 2.0f) / cellSize));
                    final int eMaxX = Math.min(gridWidth - 1, (int) (baseX + (x + 40.0f / 2.0f) / cellSize));
                    final int eMaxY = Math.min(gridHeight - 1, (int) (baseY + (y + 40.0f / 2.0f) / cellSize));
                    if (eMinX <= eMaxX && eMinY <= eMaxY
                            && eMinX <= qMaxX && qMinX <= eMaxX
                            && eMinY <= qMaxY && qMinY <= eMaxY) {
                        expected.add(item);
                    }
                }
                bvh.ensureBuilt();

                final ObjectArrayList<@Nullable Object> queried = new ObjectArrayList<>();
                bvh.queryInto(300.0f, 300.0f, 600.0f, 600.0f, queried);
                assertEquals(expected, new HashSet<>(queried), "queryInto mismatch for size=" + size);
                assertEquals(expected.size(), queried.size(), "queryInto duplicate or extra hits for size=" + size);

                final Set<@Nullable Object> iterHits = new HashSet<>();
                final Iterator<@Nullable Object> it = bvh.getCheckIterator(300.0f, 300.0f, 600.0f, 600.0f);
                while (it.hasNext()) {
                    iterHits.add(it.next());
                }
                assertEquals(expected, iterHits, "getCheckIterator mismatch for size=" + size);

                final IntArrayList indices = new IntArrayList();
                bvh.queryIndicesAfter(-1, 300.0f, 300.0f, 600.0f, 600.0f, indices);
                assertEquals(expected.size(), indices.size(), "queryIndicesAfter count mismatch for size=" + size);

                bvh.recycleForReuse();
            }
            CollisionGridBvh.clearThreadLocalPool();
        });
    }

    @Test
    void recycledOldInstanceReturnsEmptyAndIsIsolatedFromNewFrame() throws Throwable {
        runOnFreshThread(() -> {
            final CollisionGridBvh oldBvh = new CollisionGridBvh(100, 100, 200, 200, 100.0f);
            final Object oldShip = new Object();
            for (int i = 0; i < 300; i++) {
                oldBvh.addObject(i == 0 ? oldShip : new Object(), i * 20.0f, 0.0f, 50.0f, 50.0f);
            }
            oldBvh.ensureBuilt();
            oldBvh.updateObject(oldShip, 100.0f, 100.0f, 50.0f, 50.0f);

            oldBvh.recycleForReuse();
            // 重复归还必须保持幂等安全。
            oldBvh.recycleForReuse();

            assertFalse(oldBvh.getCheckIterator(100.0f, 100.0f, 5000.0f, 5000.0f).hasNext());
            final ObjectArrayList<@Nullable Object> oldOut = new ObjectArrayList<>();
            oldBvh.queryInto(100.0f, 100.0f, 5000.0f, 5000.0f, oldOut);
            assertTrue(oldOut.isEmpty());

            final CollisionGridBvh nextBvh = new CollisionGridBvh(100, 100, 200, 200, 100.0f);
            final Object newShip = new Object();
            nextBvh.addObject(newShip, 200.0f, 200.0f, 50.0f, 50.0f);
            nextBvh.ensureBuilt();
            nextBvh.updateObject(newShip, 400.0f, 400.0f, 50.0f, 50.0f);

            // 归还后再写入旧实例不得污染复用了数组的新帧实例。
            oldBvh.addObject(new Object(), 400.0f, 400.0f, 50.0f, 50.0f);
            oldBvh.ensureBuilt();

            final ObjectArrayList<@Nullable Object> nextOut = new ObjectArrayList<>();
            nextBvh.queryInto(400.0f, 400.0f, 200.0f, 200.0f, nextOut);
            assertEquals(1, nextOut.size());
            assertEquals(newShip, nextOut.get(0));
        });
    }

    @Test
    void updateObjectAndRemoveAfterRecycleRespectBuiltRawCountNotOversizedArrayLength() throws Throwable {
        runOnFreshThread(() -> {
            final CollisionGridBvh frame1 = new CollisionGridBvh(100, 100, 200, 200, 100.0f);
            for (int i = 0; i < 400; i++) {
                frame1.addObject(new Object(), i * 10.0f, 0.0f, 40.0f, 40.0f);
            }
            frame1.ensureBuilt();
            frame1.recycleForReuse();

            final CollisionGridBvh frame2 = new CollisionGridBvh(100, 100, 200, 200, 100.0f);
            final Object[] ships = new Object[6];
            for (int i = 0; i < 5; i++) {
                ships[i] = new Object();
                frame2.addObject(ships[i], i * 500.0f, 0.0f, 50.0f, 50.0f);
            }
            frame2.ensureBuilt();

            // 在溢出区追加并更新索引 5（超出 builtRawCount=5，但小于复用后的 rawToLeaf.length）。
            ships[5] = new Object();
            frame2.addObject(ships[5], 3000.0f, 0.0f, 50.0f, 50.0f);
            frame2.updateObject(ships[5], 3500.0f, 0.0f, 50.0f, 50.0f);

            final ObjectArrayList<@Nullable Object> out = new ObjectArrayList<>();
            frame2.queryInto(3500.0f, 0.0f, 200.0f, 200.0f, out);
            assertEquals(1, out.size());
            assertEquals(ships[5], out.get(0));

            // 删除溢出区条目不得借旧 rawToLeaf[5] 误伤快照叶子 0。
            frame2.removeObject(ships[5], 3500.0f, 0.0f, 50.0f, 50.0f);
            frame2.queryInto(0.0f, 0.0f, 200.0f, 200.0f, out);
            assertEquals(1, out.size());
            assertEquals(ships[0], out.get(0));
        });
    }

    @Test
    void oversizedGridRecycleStillProducesExactSubsequentSmallGrid() throws Throwable {
        runOnFreshThread(() -> {
            final CollisionGridBvh huge = new CollisionGridBvh(100, 100, 200, 200, 100.0f);
            for (int i = 0; i < 9000; i++) {
                huge.addObject("h" + (i & 31), (i & 255) * 10.0f, 0.0f, 10.0f, 10.0f);
            }
            huge.ensureBuilt();
            huge.recycleForReuse();

            final CollisionGridBvh fresh = new CollisionGridBvh(100, 100, 200, 200, 100.0f);
            final Object target = new Object();
            fresh.addObject(target, 50.0f, 50.0f, 20.0f, 20.0f);
            fresh.ensureBuilt();
            final ObjectArrayList<@Nullable Object> out = new ObjectArrayList<>();
            fresh.queryInto(50.0f, 50.0f, 100.0f, 100.0f, out);
            assertEquals(1, out.size());
            assertEquals(target, out.get(0));
        });
    }

}
