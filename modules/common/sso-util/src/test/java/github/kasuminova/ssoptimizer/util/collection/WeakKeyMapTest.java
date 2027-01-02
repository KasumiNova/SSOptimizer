package github.kasuminova.ssoptimizer.util.collection;

import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class WeakKeyMapTest {

    private record CollidingKey(int id) {

        @Override
        public int hashCode() {
            return 42;
        }

        @Override
        public boolean equals(final Object obj) {
            return obj instanceof CollidingKey other && this.id == other.id;
        }

    }

    @Test
    void supportsPutGetRemoveResizeAndForEachWithHashCollisions() {
        final WeakKeyMap<CollidingKey, Integer> map = new WeakKeyMap<>();
        assertTrue(map.isEmpty());

        final List<CollidingKey> keys = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            final CollidingKey key = new CollidingKey(i);
            keys.add(key);
            assertNull(map.put(key, i * 10));
        }
        assertEquals(40, map.size());
        assertFalse(map.isEmpty());
        assertEquals(100, map.put(keys.get(10), 999));
        assertEquals(999, map.get(keys.get(10)));

        assertEquals(0, map.remove(keys.getFirst()));
        assertEquals(390, map.remove(keys.getLast()));
        assertEquals(200, map.remove(keys.get(20)));
        assertNull(map.remove(keys.get(20)));
        assertEquals(37, map.size());

        final Map<CollidingKey, Integer> snapshot = new HashMap<>();
        map.forEach(snapshot::put);
        assertEquals(37, snapshot.size());
        assertEquals(999, snapshot.get(keys.get(10)));

        map.clear();
        assertTrue(map.isEmpty());
        assertEquals(0, map.size());
    }

    @Test
    void expungesCollectedWeakKeysWithoutDisturbingLiveEntries() {
        final WeakKeyMap<Object, String> map = new WeakKeyMap<>();
        final WeakReference<Object> weak = new WeakReference<>(putAndReturnKey(map, "temp"));
        final Object live = new Object();
        map.put(live, "live");
        assertSame("temp", map.get(Objects.requireNonNull(weak.get())));
        assertEquals(2, map.size());

        forceGcUntil(map, weak, 1);
        assertNull(weak.get());
        assertEquals("live", map.get(live));
        assertEquals(1, map.size());
        assertFalse(map.isEmpty());

        map.remove(live);
        assertTrue(map.isEmpty());
    }

    private static Object putAndReturnKey(final WeakKeyMap<Object, String> map, final String value) {
        final Object key = new Object();
        map.put(key, value);
        return key;
    }

    private static void forceGcUntil(final WeakKeyMap<Object, String> map,
                                     final WeakReference<?> weak,
                                     final int expectedLive) {
        for (int i = 0; i < 100; i++) {
            if (weak.get() == null && map.size() == expectedLive) {
                return;
            }
            @SuppressWarnings("unused") final byte[] pressure = new byte[1 << 20];
            System.gc();
        }
        assertNull(weak.get());
        assertEquals(expectedLive, map.size());
    }

}
