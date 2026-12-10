package github.kasuminova.ssoptimizer.common.combat;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ObjectRepositoryBatchCompactorTest {

    @Test
    void batchCompactionPreservesOrderAndOriginalListInstance() {
        final ObjectRepositoryBatchCompactor compactor = new ObjectRepositoryBatchCompactor();
        final List<String> all = new ArrayList<>(Arrays.asList("a", "b", "c", "d", "e", "f"));
        final List<String> ships = new ArrayList<>(Arrays.asList("b", "d", "f"));

        compactor.beginBatchRemove();
        assertTrue(compactor.isBatchActive());
        compactor.deferRemove(all, "b");
        compactor.deferRemove(ships, "b");
        compactor.deferRemove(all, "e");
        compactor.deferRemove(all, "f");
        compactor.deferRemove(ships, "f");

        // 结束前仅压缩单个脏表时不影响另一张表。
        compactor.compactIfDirty(ships);
        assertEquals(List.of("d"), ships);
        assertEquals(6, all.size());

        compactor.endBatchRemove();
        assertFalse(compactor.isBatchActive());
        assertEquals(List.of("a", "c", "d"), all);
        assertEquals(List.of("d"), ships);
    }

    @Test
    void reAddDuringBatchFlushesOldPositionBeforeAppending() {
        final ObjectRepositoryBatchCompactor compactor = new ObjectRepositoryBatchCompactor();
        final List<String> all = new ArrayList<>(Arrays.asList("a", "b", "c"));
        final List<String> sub = new ArrayList<>(Arrays.asList("a", "c"));

        compactor.beginBatchRemove();
        compactor.deferRemove(all, "a");
        compactor.deferRemove(sub, "a");

        // 批内先删后重加同元素：beforeAdd 必须先清掉旧位置，再追加到尾部。
        compactor.beforeAdd("a");
        all.add("a");
        sub.add("a");
        compactor.endBatchRemove();

        assertEquals(List.of("b", "c", "a"), all);
        assertEquals(List.of("c", "a"), sub);
    }

    @Test
    void reentrantDepthDelaysCompactionUntilOutermostEnd() {
        final ObjectRepositoryBatchCompactor compactor = new ObjectRepositoryBatchCompactor();
        final List<String> list = new ArrayList<>(Arrays.asList("1", "2", "3", "4"));

        compactor.beginBatchRemove();
        compactor.beginBatchRemove();
        assertEquals(2, compactor.batchDepth());

        compactor.deferRemove(list, "2");
        compactor.endBatchRemove();
        assertTrue(compactor.isBatchActive());
        assertEquals(4, list.size());

        compactor.deferRemove(list, "4");
        compactor.endBatchRemove();
        assertFalse(compactor.isBatchActive());
        assertEquals(List.of("1", "3"), list);
    }

    @Test
    void clearDuringBatchResetsDirtyTrackingWithoutBreakingDepth() {
        final ObjectRepositoryBatchCompactor compactor = new ObjectRepositoryBatchCompactor();
        final List<String> list = new ArrayList<>(Arrays.asList("x", "y"));

        compactor.beginBatchRemove();
        compactor.deferRemove(list, "x");
        compactor.onClear();
        list.clear();
        list.add("x");
        compactor.endBatchRemove();

        assertFalse(compactor.isBatchActive());
        assertEquals(List.of("x"), list);
    }

    @Test
    void randomizedSequenceMatchesImmediateRemovalReference() {
        final Random rng = new Random(2026121101L);
        final FakeRepo ref = new FakeRepo(false);
        final FakeRepo batched = new FakeRepo(true);

        for (int step = 0; step < 2000; step++) {
            final int op = rng.nextInt(10);
            final String item = "e" + rng.nextInt(40);
            final int category = Math.abs(item.hashCode()) % 3;
            switch (op) {
                case 0, 1, 2 -> {
                    ref.add(item, category);
                    batched.add(item, category);
                }
                case 3, 4, 5 -> {
                    ref.remove(item, category);
                    batched.remove(item, category);
                }
                case 6 -> {
                    batched.compactor.beginBatchRemove();
                }
                case 7 -> {
                    batched.compactor.endBatchRemove();
                }
                case 8 -> {
                    final int key = rng.nextInt(4) - 1;
                    assertEquals(ref.getList(key), batched.getList(key), "step=" + step + " key=" + key);
                }
                default -> {
                    if (rng.nextInt(25) == 0) {
                        ref.clear();
                        batched.clear();
                    }
                }
            }
        }
        while (batched.compactor.isBatchActive()) {
            batched.compactor.endBatchRemove();
        }
        for (int key = -1; key <= 2; key++) {
            final List<String> expected = ref.getList(key);
            final List<String> actual = batched.getList(key);
            assertSame(batched.lists.get(key), actual);
            assertEquals(expected, actual);
        }
    }

    private static final class FakeRepo {
        private final boolean useBatch;
        private final ObjectRepositoryBatchCompactor compactor = new ObjectRepositoryBatchCompactor();
        private final Set<String> present = new HashSet<>();
        private final Map<Integer, List<String>> lists = new HashMap<>();

        FakeRepo(final boolean useBatch) {
            this.useBatch = useBatch;
        }

        void add(final String item, final int category) {
            if (useBatch) {
                compactor.beforeAdd(item);
            }
            if (!present.add(item)) {
                return;
            }
            rawList(-1).add(item);
            rawList(category).add(item);
        }

        void remove(final String item, final int category) {
            if (!present.remove(item)) {
                return;
            }
            removeFromList(rawList(-1), item);
            removeFromList(rawList(category), item);
        }

        List<String> getList(final int key) {
            final List<String> list = rawList(key);
            if (useBatch) {
                compactor.compactIfDirty(list);
            }
            return list;
        }

        void clear() {
            if (useBatch) {
                compactor.onClear();
            }
            present.clear();
            lists.clear();
        }

        private List<String> rawList(final int key) {
            return lists.computeIfAbsent(key, k -> new ArrayList<>());
        }

        private void removeFromList(final List<String> list, final String item) {
            if (useBatch && compactor.isBatchActive()) {
                compactor.deferRemove(list, item);
            } else {
                list.remove(item);
            }
        }
    }
}
