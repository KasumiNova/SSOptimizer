package github.kasuminova.ssoptimizer.common.combat.repo;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlatObjectHashSetTest {

    private static final class CollidingKey {

        private final int id;
        private final int hash;

        CollidingKey(final int id, final int hash) {
            this.id = id;
            this.hash = hash;
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(final @Nullable Object obj) {
            return obj instanceof CollidingKey other && this.id == other.id;
        }

    }

    @Test
    @SuppressWarnings("NullAway") // 刻意传入 null 以验证运行期空参校验抛出 NullPointerException
    void nullSemanticsAndEmptyBehavior() {
        final FlatObjectHashSet set = new FlatObjectHashSet();
        assertTrue(set.isEmpty());
        assertEquals(0, set.size());
        assertFalse(set.contains(null));
        assertFalse(set.remove(null));
        assertFalse(set.contains("missing"));
        assertFalse(set.remove("missing"));
        assertThrows(NullPointerException.class, () -> set.add(null));
        assertTrue(set.isEmpty());
    }

    @Test
    void customEqualsAndHashCodeSemantics() {
        final FlatObjectHashSet set = new FlatObjectHashSet();
        final CollidingKey k1 = new CollidingKey(7, 123);
        final CollidingKey k1Copy = new CollidingKey(7, 123);
        final CollidingKey k2 = new CollidingKey(8, 123);

        assertTrue(set.add(k1));
        assertFalse(set.add(k1Copy));
        assertTrue(set.contains(k1Copy));
        assertTrue(set.add(k2));
        assertEquals(2, set.size());

        assertTrue(set.remove(k1Copy));
        assertFalse(set.contains(k1));
        assertTrue(set.contains(k2));
        assertEquals(1, set.size());
    }

    @Test
    void backwardShiftDeletionPreservesProbeChainAcrossWrapAround() {
        final FlatObjectHashSet set = new FlatObjectHashSet(8);
        // 哈希值 15 映射到容量 16 的末尾槽位，后续碰撞元素将回绕到下标 0, 1, 2...
        final int count = 10;
        final CollidingKey[] keys = new CollidingKey[count];
        for (int i = 0; i < count; i++) {
            keys[i] = new CollidingKey(i, 15);
            assertTrue(set.add(keys[i]));
        }

        // 先删除链头与跨回绕位置的多个元素，校验剩余元素均不断链。
        final int[] removeOrder = {0, 3, 1, 6, 2, 9, 4, 8, 5, 7};
        final Set<Integer> removed = new HashSet<>();
        for (final int idx : removeOrder) {
            assertTrue(set.remove(keys[idx]), "未能移除元素: " + idx);
            assertFalse(set.remove(keys[idx]));
            removed.add(idx);
            assertEquals(count - removed.size(), set.size());
            for (int j = 0; j < count; j++) {
                assertEquals(!removed.contains(j), set.contains(keys[j]),
                        "删除 " + idx + " 后元素 " + j + " 可见性异常");
            }
        }
        assertTrue(set.isEmpty());
    }

    @Test
    void heavyCollisionsAndResizeMaintainIntegrity() {
        final FlatObjectHashSet set = new FlatObjectHashSet();
        final int total = 400;
        for (int i = 0; i < total; i++) {
            assertTrue(set.add(new CollidingKey(i, i % 7)));
        }
        assertEquals(total, set.size());

        for (int i = 0; i < total; i += 2) {
            assertTrue(set.remove(new CollidingKey(i, i % 7)));
        }
        assertEquals(total / 2, set.size());

        for (int i = 0; i < total; i++) {
            assertEquals((i & 1) == 1, set.contains(new CollidingKey(i, i % 7)));
        }

        set.clear();
        assertTrue(set.isEmpty());
        assertEquals(0, set.size());
        assertFalse(set.contains(new CollidingKey(1, 1)));
        assertTrue(set.add(new CollidingKey(1, 1)));
        assertTrue(set.contains(new CollidingKey(1, 1)));
    }

    @Test
    void randomizedOperationsMatchJavaHashSet() {
        final Random rng = new Random(2026122601L);
        final FlatObjectHashSet actual = new FlatObjectHashSet();
        final Set<Object> expected = new HashSet<>();

        for (int step = 0; step < 20_000; step++) {
            final int op = rng.nextInt(100);
            final int id = rng.nextInt(600);
            final Object key = (id % 5 == 0)
                    ? new CollidingKey(id, id % 13)
                    : "item-" + id;
            if (op < 45) {
                assertEquals(expected.add(key), actual.add(key), "add mismatch at step " + step);
            } else if (op < 80) {
                assertEquals(expected.remove(key), actual.remove(key), "remove mismatch at step " + step);
            } else if (op < 99) {
                assertEquals(expected.contains(key), actual.contains(key), "contains mismatch at step " + step);
            } else {
                expected.clear();
                actual.clear();
            }
            assertEquals(expected.size(), actual.size(), "size mismatch at step " + step);
            assertEquals(expected.isEmpty(), actual.isEmpty(), "isEmpty mismatch at step " + step);
        }

        for (int id = 0; id < 600; id++) {
            final Object key = (id % 5 == 0)
                    ? new CollidingKey(id, id % 13)
                    : "item-" + id;
            assertEquals(expected.contains(key), actual.contains(key));
        }

        final HashSet<Object> copied = new HashSet<>();
        actual.copyInto(copied);
        assertEquals(expected, copied);
    }

}
