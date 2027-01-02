package github.kasuminova.ssoptimizer.common.combat.repo;

import github.kasuminova.ssoptimizer.common.combat.repo.ClassSlotRegistry.ClassSlotInfo;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClassSlotRegistryTest {

    private interface RootIface {}

    private interface LeftIface extends RootIface {}

    private interface RightIface extends RootIface {}

    private interface ExtraIface {}

    private abstract static class BaseType implements LeftIface {}

    private static final class DiamondType extends BaseType implements RightIface, ExtraIface {}

    @Test
    void objectClassAlwaysOccupiesSlotZero() {
        assertEquals(0, ClassSlotRegistry.slotOf(Object.class));
        final ClassSlotInfo info = ClassSlotRegistry.infoOf(Object.class);
        assertEquals(0, info.slotId());
        assertArrayEquals(new Class<?>[] {Object.class}, info.hierarchy());
        assertArrayEquals(new int[] {0}, info.hierarchySlots());
    }

    @Test
    void diamondHierarchyIsDeduplicatedSortedAndAligned() {
        final ClassSlotInfo info = ClassSlotRegistry.infoOf(DiamondType.class);
        final Class<?>[] classes = info.hierarchy();
        final int[] slots = info.hierarchySlots();

        assertEquals(classes.length, slots.length);
        final Set<Class<?>> expected = Set.of(
                Object.class,
                RootIface.class,
                LeftIface.class,
                RightIface.class,
                ExtraIface.class,
                BaseType.class,
                DiamondType.class
        );
        final Set<Class<?>> actual = new HashSet<>();
        for (int i = 0; i < classes.length; i++) {
            assertTrue(actual.add(classes[i]), "存在重复类型: " + classes[i]);
            assertEquals(ClassSlotRegistry.slotOf(classes[i]), slots[i]);
            if (i > 0) {
                assertTrue(slots[i] > slots[i - 1], "槽位未严格升序");
            }
        }
        assertEquals(expected, actual);
        assertEquals(0, slots[0]);
        assertSame(Object.class, classes[0]);
    }

    @Test
    @SuppressWarnings("NullAway") // 刻意传入 null 以验证运行期空参校验抛出 NullPointerException
    void repeatedQueriesReturnStableInfoAndSlot() {
        final ClassSlotInfo first = ClassSlotRegistry.infoOf(DiamondType.class);
        final ClassSlotInfo second = ClassSlotRegistry.infoOf(DiamondType.class);
        assertSame(first, second);
        assertEquals(first.slotId(), ClassSlotRegistry.slotOf(DiamondType.class));
        assertThrows(NullPointerException.class, () -> ClassSlotRegistry.slotOf(null));
        assertThrows(NullPointerException.class, () -> ClassSlotRegistry.infoOf(null));
    }

    @Test
    void concurrentRegistrationReturnsConsistentSlots() throws Exception {
        final Class<?>[] types = {
                ConcurrentA.class,
                ConcurrentB.class,
                ConcurrentC.class,
                ConcurrentD.class
        };
        final int threads = 8;
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        final CountDownLatch ready = new CountDownLatch(threads);
        final CountDownLatch start = new CountDownLatch(1);
        try {
            @SuppressWarnings("unchecked") final Future<ClassSlotInfo[]>[] futures = new Future[threads];
            for (int t = 0; t < threads; t++) {
                futures[t] = pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    final ClassSlotInfo[] results = new ClassSlotInfo[types.length];
                    for (int i = 0; i < types.length; i++) {
                        results[i] = ClassSlotRegistry.infoOf(types[i]);
                    }
                    return results;
                });
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            final ClassSlotInfo[] baseline = futures[0].get(5, TimeUnit.SECONDS);
            final Set<Integer> uniqueSlots = new HashSet<>();
            for (final ClassSlotInfo info : baseline) {
                assertTrue(uniqueSlots.add(info.slotId()));
            }
            for (int t = 1; t < threads; t++) {
                final ClassSlotInfo[] current = futures[t].get(5, TimeUnit.SECONDS);
                for (int i = 0; i < types.length; i++) {
                    assertSame(baseline[i], current[i]);
                    assertEquals(baseline[i].slotId(), ClassSlotRegistry.slotOf(types[i]));
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static final class ConcurrentA implements LeftIface {}

    private static final class ConcurrentB implements RightIface {}

    private static final class ConcurrentC extends BaseType {}

    private static final class ConcurrentD implements ExtraIface {}

}
