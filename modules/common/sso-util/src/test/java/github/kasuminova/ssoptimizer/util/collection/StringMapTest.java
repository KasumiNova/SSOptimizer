package github.kasuminova.ssoptimizer.util.collection;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class StringMapTest {

    @Test
    void flatToHashTransitionAndNullKeyValueSemantics() {
        final StringMap<@Nullable Integer> map = new StringMap<>();
        assertTrue(map.isEmpty());
        assertNull(map.get("missing"));
        assertEquals(99, map.getOrDefault("missing", 99));

        assertNull(map.put(null, 100));
        assertTrue(map.containsKey(null));
        assertEquals(100, map.get(null));
        assertEquals(100, map.put(null, null));
        assertTrue(map.containsKey(null));
        assertNull(map.get(null));
        assertNull(map.getOrDefault(null, 77));

        for (int i = 0; i < 20; i++) {
            final String key = "k_" + i;
            assertNull(map.put(key, i == 5 ? null : i));
            assertTrue(map.containsKey(key));
            assertEquals(i == 5 ? null : i, map.get(key));
            assertEquals(i + 2, map.size());
        }

        assertNull(map.getOrDefault("k_5", -1));
        assertEquals(-1, map.getOrDefault("not_here", -1));
        assertEquals(12, map.remove("k_12"));
        assertFalse(map.containsKey("k_12"));
        assertNull(map.remove(null));
        assertFalse(map.containsKey(null));

        final StringMap<@Nullable Integer> copy = map.copy();
        assertEquals(map, copy);
        copy.put("extra", 1);
        assertFalse(map.containsKey("extra"));
    }

    @Test
    void randomizedDifferentialAgainstHashMap() {
        final Random rng = new Random(0x550_1234L);
        final @Nullable String[] keyPool = new @Nullable String[96];
        keyPool[0] = null;
        for (int i = 1; i < keyPool.length; i++) {
            // 故意构造短 ASCII、重复前缀与相等哈希碰撞对。
            keyPool[i] = switch (i % 5) {
                case 0 -> "slot_" + i;
                case 1 -> "Aa".repeat(1 + (i % 3)) + (i / 5);
                case 2 -> "BB".repeat(1 + (i % 3)) + (i / 5);
                case 3 -> new String(("dup_key_" + (i % 19)).toCharArray());
                default -> "k" + i;
            };
        }

        for (int trial = 0; trial < 30; trial++) {
            final int initCap = trial % 3 == 0 ? 0 : (trial % 3 == 1 ? 6 : 32);
            final StringMap<@Nullable Integer> actual = new StringMap<>(initCap);
            final HashMap<@Nullable String, @Nullable Integer> expected = new HashMap<>();

            for (int step = 0; step < 500; step++) {
                final String key = keyPool[rng.nextInt(keyPool.length)];
                final int op = rng.nextInt(10);
                if (op < 4) {
                    final Integer val = rng.nextInt(8) == 0 ? null : rng.nextInt(1000);
                    assertEquals(expected.put(key, val), actual.put(key, val));
                } else if (op < 6) {
                    assertEquals(expected.remove(key), actual.remove(key));
                } else if (op == 6) {
                    assertEquals(expected.get(key), actual.get(key));
                    assertEquals(expected.containsKey(key), actual.containsKey(key));
                    assertEquals(expected.getOrDefault(key, -42), actual.getOrDefault(key, -42));
                } else if (op == 7) {
                    final Integer val = rng.nextInt(500);
                    assertEquals(expected.putIfAbsent(key, val), actual.putIfAbsent(key, val));
                } else if (op == 8) {
                    final int stepVal = step;
                    assertEquals(expected.computeIfAbsent(key, k -> stepVal), actual.computeIfAbsent(key, k -> stepVal));
                } else if (step % 73 == 0) {
                    actual.clear();
                    expected.clear();
                }

                assertEquals(expected.size(), actual.size());
            }

            assertEquals(expected, actual);
            assertEquals(expected.keySet(), actual.keySet());
            assertEquals(expected.entrySet(), actual.entrySet());

            final Map<@Nullable String, @Nullable Integer> viaForEach = new HashMap<>();
            actual.forEach(viaForEach::put);
            assertEquals(expected, viaForEach);
        }
    }

    @Test
    void iteratorRemovalHandlesHashBackwardShiftAndWrapAround() {
        for (int count : new int[] {1, 4, 8, 12, 24, 64}) {
            final StringMap<Integer> map = new StringMap<>();
            final HashMap<String, Integer> ref = new HashMap<>();
            map.put(null, -1);
            ref.put(null, -1);
            for (int i = 0; i < count; i++) {
                final String k = "wrap_key_" + i;
                map.put(k, i);
                ref.put(k, i);
            }

            final Set<String> seen = new HashSet<>();
            final Iterator<Map.Entry<String, Integer>> it = map.entrySet().iterator();
            while (it.hasNext()) {
                final Map.Entry<String, Integer> entry = it.next();
                assertTrue(seen.add(entry.getKey()), "duplicate visited key: " + entry.getKey());
                assertEquals(ref.get(entry.getKey()), entry.getValue());
                if (entry.getKey() == null || (entry.getValue() & 1) == 0) {
                    it.remove();
                    ref.remove(entry.getKey());
                }
            }
            assertEquals(count + 1, seen.size());
            assertEquals(ref, map);
        }
    }

    @Test
    void sortedNonNullKeysExcludesNull() {
        final StringMap<String> map = new StringMap<>();
        map.put(null, "n");
        map.put("z", "1");
        map.put("a", "2");
        map.put("m", "3");
        assertArrayEquals(new String[] {"a", "m", "z"}, map.sortedNonNullKeysArray());
    }

    @Test
    void collidingHashKeysSurviveDeletionChain() {
        // "Aa" 与 "BB" 在 Java String.hashCode 下具有相同哈希值。
        final List<String> collisions = new ArrayList<>();
        final String[] parts = {"Aa", "BB"};
        for (String a : parts) {
            for (String b : parts) {
                for (String c : parts) {
                    for (String d : parts) {
                        collisions.add(a + b + c + d);
                    }
                }
            }
        }
        final StringMap<Integer> map = new StringMap<>();
        for (int i = 0; i < collisions.size(); i++) {
            map.put(collisions.get(i), i);
        }
        assertEquals(16, map.size());
        for (int i = 0; i < collisions.size(); i += 2) {
            assertEquals(i, map.remove(collisions.get(i)));
        }
        for (int i = 0; i < collisions.size(); i++) {
            if ((i & 1) == 0) {
                assertFalse(map.containsKey(collisions.get(i)));
            } else {
                assertEquals(i, map.get(collisions.get(i)));
            }
        }
    }

}
