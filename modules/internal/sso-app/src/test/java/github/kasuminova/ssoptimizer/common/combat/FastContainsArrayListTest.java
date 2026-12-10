package github.kasuminova.ssoptimizer.common.combat;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FastContainsArrayListTest {

    @Test
    void duplicatesNullAndValueEqualityMaintainExactCounts() {
        final FastContainsArrayList<ValueKey> list = new FastContainsArrayList<>();
        final ValueKey a1 = new ValueKey(1);
        final ValueKey a2 = new ValueKey(1);
        final ValueKey b = new ValueKey(2);

        assertFalse(list.contains(a1));
        assertFalse(list.contains(null));

        list.add(a1);
        list.add(a2);
        list.add(null);
        list.add(null);
        list.add(1, b);

        assertTrue(list.contains(new ValueKey(1)));
        assertTrue(list.contains(b));
        assertTrue(list.contains(null));

        assertTrue(list.remove(a1));
        assertTrue(list.contains(a2));
        assertTrue(list.remove(a2));
        assertFalse(list.contains(new ValueKey(1)));
        assertFalse(list.remove(a1));

        assertTrue(list.remove(null));
        assertTrue(list.contains(null));
        assertTrue(list.remove(null));
        assertFalse(list.contains(null));

        assertEquals(b, list.set(0, a1));
        assertFalse(list.contains(b));
        assertTrue(list.contains(a1));
    }

    @Test
    void bulkOperationsIteratorsAndSubListStaySynchronized() {
        final FastContainsArrayList<String> list = new FastContainsArrayList<>(Arrays.asList("a", "b", "c", "b", "d"));
        list.addAll(Arrays.asList("e", null));
        list.addAll(2, Arrays.asList("x", "y"));
        assertTrue(list.contains("x"));
        assertTrue(list.contains(null));

        final Iterator<String> it = list.iterator();
        while (it.hasNext()) {
            if ("x".equals(it.next())) {
                it.remove();
            }
        }
        assertFalse(list.contains("x"));

        final ListIterator<String> lit = list.listIterator(1);
        assertEquals("b", lit.next());
        lit.set("B");
        lit.add("z");
        assertTrue(list.contains("B"));
        assertTrue(list.contains("z"));
        assertTrue(list.contains("b"));

        final List<String> sub = list.subList(1, 5);
        sub.add("subAdded");
        assertTrue(list.contains("subAdded"));
        assertTrue(sub.remove("subAdded"));
        assertFalse(list.contains("subAdded"));
        sub.set(0, "subSet");
        assertTrue(list.contains("subSet"));
        assertFalse(list.contains("B"));

        final Iterator<String> subIt = sub.iterator();
        assertEquals("subSet", subIt.next());
        subIt.remove();
        assertFalse(list.contains("subSet"));

        final List<String> nested = sub.subList(0, 2);
        nested.clear();
        assertAllContainsMatchReference(list, new ArrayList<>(list), Arrays.asList("a", "b", "B", "c", "d", "e", "x", "y", "z", "subSet", "subAdded", null));

        list.replaceAll(s -> s == null ? "NULL" : s + "_1");
        assertFalse(list.contains(null));
        assertTrue(list.contains("NULL"));

        list.removeIf(s -> s.startsWith("b"));
        assertFalse(list.contains("b_1"));

        list.retainAll(Arrays.asList("a_1", "NULL"));
        assertTrue(list.contains("a_1"));
        assertTrue(list.contains("NULL"));
        assertFalse(list.contains("e_1"));

        list.removeAll(List.of("a_1"));
        assertFalse(list.contains("a_1"));
        assertTrue(list.contains("NULL"));

        list.clear();
        assertFalse(list.contains("NULL"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void cloneAndSerializationPreserveIndependentCounts() throws Exception {
        final FastContainsArrayList<String> original = new FastContainsArrayList<>(Arrays.asList("k1", null, "k2"));
        final FastContainsArrayList<String> cloned = (FastContainsArrayList<String>) original.clone();
        cloned.remove("k1");
        assertTrue(original.contains("k1"));
        assertFalse(cloned.contains("k1"));
        assertTrue(cloned.contains(null));

        final ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(original);
        }
        final FastContainsArrayList<String> restored;
        try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(baos.toByteArray()))) {
            restored = (FastContainsArrayList<String>) ois.readObject();
        }
        assertEquals(original, restored);
        assertTrue(restored.contains("k1"));
        assertTrue(restored.contains(null));
        assertTrue(restored.contains("k2"));
        assertFalse(restored.contains("missing"));
    }

    @Test
    void randomizedMutationsMatchArrayListReference() {
        final Random rng = new Random(20261211L);
        final List<Integer> pool = Arrays.asList(null, 0, 1, 2, 3, 4, 5, 6, 7);
        final ArrayList<Integer> ref = new ArrayList<>();
        final FastContainsArrayList<Integer> actual = new FastContainsArrayList<>();

        for (int step = 0; step < 3000; step++) {
            final int op = rng.nextInt(12);
            final Integer val = pool.get(rng.nextInt(pool.size()));
            switch (op) {
                case 0 -> {
                    ref.add(val);
                    actual.add(val);
                }
                case 1 -> {
                    final int idx = rng.nextInt(ref.size() + 1);
                    ref.add(idx, val);
                    actual.add(idx, val);
                }
                case 2 -> {
                    if (!ref.isEmpty()) {
                        final int idx = rng.nextInt(ref.size());
                        assertEquals(ref.set(idx, val), actual.set(idx, val));
                    }
                }
                case 3 -> {
                    if (!ref.isEmpty()) {
                        final int idx = rng.nextInt(ref.size());
                        assertEquals(ref.remove(idx), actual.remove(idx));
                    }
                }
                case 4 -> assertEquals(ref.remove(val), actual.remove(val));
                case 5 -> {
                    final List<Integer> batch = Arrays.asList(pool.get(rng.nextInt(pool.size())), pool.get(rng.nextInt(pool.size())));
                    final int idx = rng.nextInt(ref.size() + 1);
                    ref.addAll(idx, batch);
                    actual.addAll(idx, batch);
                }
                case 6 -> {
                    final Integer target = pool.get(rng.nextInt(pool.size()));
                    assertEquals(ref.removeIf(x -> Objects.equals(x, target)), actual.removeIf(x -> Objects.equals(x, target)));
                }
                case 7 -> {
                    ref.replaceAll(x -> x == null ? 0 : (x + 1) % 8);
                    actual.replaceAll(x -> x == null ? 0 : (x + 1) % 8);
                }
                case 8 -> {
                    if (ref.size() >= 2) {
                        final int a = rng.nextInt(ref.size());
                        final int b = a + rng.nextInt(ref.size() - a + 1);
                        ref.subList(a, b).clear();
                        actual.subList(a, b).clear();
                    }
                }
                case 9 -> {
                    if (!ref.isEmpty()) {
                        final int idx = rng.nextInt(ref.size());
                        final ListIterator<Integer> refIt = ref.listIterator(idx);
                        final ListIterator<Integer> actIt = actual.listIterator(idx);
                        if (refIt.hasNext()) {
                            assertEquals(refIt.next(), actIt.next());
                            if (rng.nextBoolean()) {
                                refIt.remove();
                                actIt.remove();
                            } else {
                                refIt.set(val);
                                actIt.set(val);
                            }
                        }
                    }
                }
                case 10 -> {
                    final List<Integer> subset = Arrays.asList(pool.get(rng.nextInt(pool.size())), pool.get(rng.nextInt(pool.size())));
                    assertEquals(ref.removeAll(subset), actual.removeAll(subset));
                }
                default -> {
                    if (rng.nextInt(15) == 0) {
                        ref.clear();
                        actual.clear();
                    }
                }
            }
            assertEquals(ref, actual, "step=" + step);
            assertAllContainsMatchReference(actual, ref, pool);
        }
    }

    @Test
    void concurrentContainsReadsUnderFrequentMutationsThrowNoExceptions() throws Exception {
        final FastContainsArrayList<Integer> list = new FastContainsArrayList<>();
        final AtomicBoolean running = new AtomicBoolean(true);
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final int readerCount = 4;
        final CountDownLatch started = new CountDownLatch(readerCount);
        final Thread[] readers = new Thread[readerCount];
        for (int t = 0; t < readerCount; t++) {
            final int seed = t + 101;
            readers[t] = new Thread(() -> {
                started.countDown();
                final Random rng = new Random(seed);
                try {
                    while (running.get()) {
                        final int key = rng.nextInt(128);
                        list.contains(key == 0 ? null : key);
                    }
                } catch (final Throwable ex) {
                    failure.compareAndSet(null, ex);
                }
            }, "fast-contains-reader-" + t);
            readers[t].start();
        }
        started.await();
        try {
            final Random writerRng = new Random(2026121109L);
            for (int step = 0; step < 6000; step++) {
                final int op = writerRng.nextInt(7);
                final Integer key = writerRng.nextInt(64);
                final Integer val = key == 0 ? null : key;
                switch (op) {
                    case 0, 1 -> list.add(val);
                    case 2 -> list.remove(val);
                    case 3 -> list.removeIf(v -> v != null && (v & 3) == 0);
                    case 4 -> list.replaceAll(v -> v == null ? 1 : (v + 1) % 64);
                    case 5 -> {
                        if (list.size() >= 4) {
                            list.subList(1, 3).clear();
                        }
                    }
                    default -> {
                        if (writerRng.nextInt(12) == 0) {
                            list.clear();
                        }
                    }
                }
            }
        } finally {
            running.set(false);
            for (final Thread reader : readers) {
                reader.join(5000L);
            }
        }
        assertNull(failure.get(), () -> "并发读发生异常: " + failure.get());
        final List<Integer> snapshot = new ArrayList<>(list);
        assertEquals(snapshot.contains(null), list.contains(null));
        for (int k = 1; k < 64; k++) {
            assertEquals(snapshot.contains(k), list.contains(k), "key=" + k);
        }
    }

    private static <T> void assertAllContainsMatchReference(final FastContainsArrayList<T> actual,
                                                            final List<T> reference,
                                                            final List<T> probes) {
        for (final T probe : probes) {
            assertEquals(reference.contains(probe), actual.contains(probe), "probe=" + probe);
        }
    }

    private static final class ValueKey {
        private final int id;

        ValueKey(final int id) {
            this.id = id;
        }

        @Override
        public boolean equals(final Object o) {
            return o instanceof ValueKey other && this.id == other.id;
        }

        @Override
        public int hashCode() {
            return Integer.hashCode(id);
        }
    }
}
