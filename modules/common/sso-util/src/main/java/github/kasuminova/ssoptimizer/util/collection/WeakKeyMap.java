package github.kasuminova.ssoptimizer.util.collection;

import org.jspecify.annotations.Nullable;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.BiConsumer;

/**
 * 弱引用键映射表，按对象相等语义查找键。
 * 所有公开操作均以自身监视器同步；失效键不在每次读取时清理，而由写操作、遍历、计数及定期读取抽样批量回收。
 */
public final class WeakKeyMap<K, V extends @Nullable Object> {

    private static final int DEFAULT_INITIAL_CAPACITY = 16;
    private static final int MAXIMUM_CAPACITY         = 1 << 30;

    private static final float LOAD_FACTOR        = 0.75f;
    private static final int   GET_SWEEP_INTERVAL = 4096;

    private @Nullable Entry<K, V>[] table;

    private int size;
    private int threshold;
    private int getCount;

    private final ReferenceQueue<K> queue = new ReferenceQueue<>();

    public WeakKeyMap() {
        this.table = newTable(DEFAULT_INITIAL_CAPACITY);
        this.threshold = (int) (DEFAULT_INITIAL_CAPACITY * LOAD_FACTOR);
    }

    public synchronized @Nullable V get(final K key) {
        Objects.requireNonNull(key, "key");
        if ((++getCount & (GET_SWEEP_INTERVAL - 1)) == 0) {
            expungeStaleEntries();
        }
        final int hash = hash(key);
        final int index = indexFor(hash, table.length);
        for (Entry<K, V> e = table[index]; e != null; e = e.next) {
            if (e.hash == hash && eq(key, e.get())) {
                return e.value;
            }
        }
        return null;
    }

    public synchronized @Nullable V put(final K key, final V value) {
        Objects.requireNonNull(key, "key");
        expungeStaleEntries();
        final int hash = hash(key);
        final int index = indexFor(hash, table.length);
        for (Entry<K, V> e = table[index]; e != null; e = e.next) {
            if (e.hash == hash && eq(key, e.get())) {
                final V old = e.value;
                e.value = value;
                return old;
            }
        }
        table[index] = new Entry<>(key, value, queue, hash, table[index]);
        size++;
        if (size >= threshold) {
            resize();
        }
        return null;
    }

    public synchronized @Nullable V remove(final K key) {
        Objects.requireNonNull(key, "key");
        expungeStaleEntries();
        final int hash = hash(key);
        final int index = indexFor(hash, table.length);
        Entry<K, V> prev = null;
        Entry<K, V> e = table[index];
        while (e != null) {
            final Entry<K, V> next = e.next;
            if (e.hash == hash && eq(key, e.get())) {
                size--;
                if (prev == null) {
                    table[index] = next;
                } else {
                    prev.next = next;
                }
                return e.value;
            }
            prev = e;
            e = next;
        }
        return null;
    }

    public synchronized void clear() {
        Arrays.fill(table, null);
        size = 0;
        while (queue.poll() != null) {
        }
    }

    public synchronized int size() {
        if (size == 0) {
            return 0;
        }
        expungeStaleEntries();
        return size;
    }

    public synchronized boolean isEmpty() {
        return size() == 0;
    }

    public synchronized void forEach(final BiConsumer<K, V> action) {
        Objects.requireNonNull(action, "action");
        expungeStaleEntries();
        for (final Entry<K, V> entry : table) {
            for (Entry<K, V> e = entry; e != null; e = e.next) {
                final K key = e.get();
                if (key != null) {
                    action.accept(key, e.value);
                }
            }
        }
    }

    private void expungeStaleEntries() {
        for (Object x; (x = queue.poll()) != null;) {
            @SuppressWarnings("unchecked") final Entry<K, V> entry = (Entry<K, V>) x;
            final int index = indexFor(entry.hash, table.length);
            Entry<K, V> prev = null;
            Entry<K, V> e = table[index];
            while (e != null) {
                final Entry<K, V> next = e.next;
                if (e == entry) {
                    size--;
                    if (prev == null) {
                        table[index] = next;
                    } else {
                        prev.next = next;
                    }
                    break;
                }
                prev = e;
                e = next;
            }
        }
    }

    private void resize() {
        final @Nullable Entry<K, V>[] oldTable = table;
        final int oldCapacity = oldTable.length;
        if (oldCapacity >= MAXIMUM_CAPACITY) {
            threshold = Integer.MAX_VALUE;
            return;
        }
        final int newCapacity = oldCapacity << 1;
        final @Nullable Entry<K, V>[] newTable = newTable(newCapacity);
        for (final Entry<K, V> entry : oldTable) {
            for (Entry<K, V> e = entry; e != null;) {
                final Entry<K, V> next = e.next;
                final int index = indexFor(e.hash, newCapacity);
                e.next = newTable[index];
                newTable[index] = e;
                e = next;
            }
        }
        table = newTable;
        threshold = (int) (newCapacity * LOAD_FACTOR);
    }

    private static int hash(final Object key) {
        final int h = key.hashCode();
        return h ^ (h >>> 16);
    }

    private static boolean eq(final Object x, final @Nullable Object y) {
        return x == y || x.equals(y);
    }

    private static int indexFor(final int hash, final int length) {
        return hash & (length - 1);
    }

    @SuppressWarnings("unchecked")
    private static <K, V extends @Nullable Object> @Nullable Entry<K, V>[] newTable(final int capacity) {
        return (@Nullable Entry<K, V>[]) new @Nullable Entry<?, ?>[capacity];
    }

    private static final class Entry<K, V extends @Nullable Object> extends WeakReference<K> {

        final int   hash;
        V           value;
        @Nullable
        Entry<K, V> next;

        Entry(final K key, final V value, final ReferenceQueue<K> queue,
              final int hash, final @Nullable Entry<K, V> next) {
            super(key, queue);
            this.value = value;
            this.hash = hash;
            this.next = next;
        }

    }

}
