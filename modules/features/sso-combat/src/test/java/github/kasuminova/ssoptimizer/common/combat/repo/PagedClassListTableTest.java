package github.kasuminova.ssoptimizer.common.combat.repo;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PagedClassListTableTest {

    @Test
    void multiPageReadWriteAndGetIfPresentDoNotAllocate() {
        final PagedClassListTable table = new PagedClassListTable();
        // 覆盖 9 页以上（每页 32 槽），触发页目录多次扩容（4 -> 8 -> 16）。
        final int[] slots = {0, 1, 31, 32, 63, 64, 95, 96, 128, 175, 256, 287};

        for (final int slot : slots) {
            assertNull(table.getIfPresent(slot));
        }

        for (final int slot : slots) {
            final ArrayList<Object> list = table.getOrCreateBySlot(slot);
            list.add("slot-" + slot);
        }

        for (final int slot : slots) {
            final ArrayList<Object> list = table.getIfPresent(slot);
            assertSame(list, table.getOrCreateBySlot(slot));
            assertEquals(List.of("slot-" + slot), list);
        }

        assertNull(table.getIfPresent(2));
        assertNull(table.getIfPresent(33));
        assertNull(table.getIfPresent(500));
        assertThrows(IllegalArgumentException.class, () -> table.getOrCreateBySlot(-1));
    }

    @Test
    void inlineTwoSlotCacheAndClearSemantics() {
        final PagedClassListTable table = new PagedClassListTable();
        final ArrayList<Object> objList = table.getOrCreate(Object.class);
        final ArrayList<Object> strList = table.getOrCreate(String.class);
        final ArrayList<Object> intList = table.getOrCreate(Integer.class);

        objList.add("a");
        strList.add("b");
        intList.add(1);

        // 交替命中双槽缓存与冷槽位切换。
        assertSame(intList, table.getOrCreate(Integer.class));
        assertSame(strList, table.getOrCreate(String.class));
        assertSame(intList, table.getOrCreate(Integer.class));
        assertSame(objList, table.getOrCreate(Object.class));
        assertSame(strList, table.getOrCreate(String.class));

        table.clear();
        assertNull(table.getIfPresent(ClassSlotRegistry.slotOf(Object.class)));
        assertNull(table.getIfPresent(ClassSlotRegistry.slotOf(String.class)));

        final ArrayList<Object> newObjList = table.getOrCreate(Object.class);
        assertNotSame(objList, newObjList);
        assertTrue(newObjList.isEmpty());
    }

    @Test
    void concurrentColdGetOrCreateReturnsSameListInstancePerSlot() throws Exception {
        final int threads = 8;
        final int rounds = 20;
        final int slotCount = 140;
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int round = 0; round < rounds; round++) {
                final PagedClassListTable table = new PagedClassListTable();
                final CountDownLatch ready = new CountDownLatch(threads);
                final CountDownLatch start = new CountDownLatch(1);
                @SuppressWarnings("unchecked")
                final Future<ArrayList<Object>[]>[] futures = new Future[threads];

                for (int t = 0; t < threads; t++) {
                    final int threadIndex = t;
                    futures[t] = pool.submit(() -> {
                        ready.countDown();
                        start.await();
                        @SuppressWarnings("unchecked")
                        final ArrayList<Object>[] seen = new ArrayList[slotCount];
                        // 不同线程按不同步进遍历，同时制造同槽竞争与跨页扩容竞争。
                        for (int step = 0; step < slotCount; step++) {
                            final int slot = (step + threadIndex * 17) % slotCount;
                            seen[slot] = table.getOrCreateBySlot(slot);
                        }
                        return seen;
                    });
                }

                assertTrue(ready.await(5, TimeUnit.SECONDS));
                start.countDown();

                final ArrayList<Object>[] baseline = futures[0].get(10, TimeUnit.SECONDS);
                for (int t = 1; t < threads; t++) {
                    final ArrayList<Object>[] other = futures[t].get(10, TimeUnit.SECONDS);
                    for (int slot = 0; slot < slotCount; slot++) {
                        assertSame(baseline[slot], other[slot],
                                "round=" + round + " slot=" + slot + " 并发冷创建返回了不同列表实例");
                    }
                }
                for (int slot = 0; slot < slotCount; slot++) {
                    assertSame(baseline[slot], table.getIfPresent(slot));
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentGetOrCreateAndClearNeverPollutesInlineCache() throws Exception {
        final PagedClassListTable table = new PagedClassListTable();
        final Class<?>[] types = {Object.class, String.class, Integer.class, Long.class};
        final int readerThreads = 4;
        final int iterations = 2_000;
        final ExecutorService pool = Executors.newFixedThreadPool(readerThreads + 1);
        try {
            final CountDownLatch start = new CountDownLatch(1);
            final List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < readerThreads; t++) {
                final int tid = t;
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < iterations; i++) {
                        table.getOrCreate(types[(i + tid) % types.length]);
                    }
                    return null;
                }));
            }
            futures.add(pool.submit(() -> {
                start.await();
                for (int i = 0; i < iterations / 5; i++) {
                    table.clear();
                }
                return null;
            }));
            start.countDown();
            for (final Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }

            // 全部并发写回结束后，再执行一次 clear 并验证所有类型都不会命中清仓前的旧内联缓存。
            table.clear();
            for (final Class<?> type : types) {
                assertNull(table.getIfPresent(ClassSlotRegistry.slotOf(type)));
                final ArrayList<Object> fresh = table.getOrCreate(type);
                assertSame(fresh, table.getIfPresent(ClassSlotRegistry.slotOf(type)));
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
