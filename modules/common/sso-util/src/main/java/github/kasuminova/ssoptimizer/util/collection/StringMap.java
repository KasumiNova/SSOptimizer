package github.kasuminova.ssoptimizer.util.collection;

import org.jspecify.annotations.Nullable;

import java.util.AbstractCollection;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Collection;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * 面向 {@link String} 键的高性能开放寻址 {@link Map} 实现。
 * <ul>
 * <li>单数组交错存储 {@code [k0, v0, k1, v1, ...]}，键与值位于相邻槽位共享同一缓存行，无 {@code HashMap$Node} 节点分配；</li>
 * <li>空表共享静态哨兵数组，读路径无需判空或模式分支，首槽直接检查引用相等与空槽；</li>
 * <li>采用零乘法偶数掩码哈希与 0.5 负载因子，配合无墓碑后移回填删除；</li>
 * <li>提供强类型 {@link String} 查询与删除重载，完整兼容 {@link Map} 对 {@code null} 键与 {@code null} 值的语义。</li>
 * </ul>
 * 本类非线程安全；若需多线程并发修改，需由调用方外部同步。
 */
public final class StringMap<V extends @Nullable Object> extends AbstractMap<String, V> {

    private static final int DEFAULT_CAPACITY = 16;
    private static final int MIN_CAPACITY     = 8;
    // table 长度为 2 * capacity，最大槽位数 1 << 29 对应 table.length = 1 << 30。
    private static final int MAX_CAPACITY = 1 << 29;

    private static final @Nullable Object[] EMPTY_TABLE = new @Nullable Object[2];
    private static final String[]           EMPTY_KEYS  = new String[0];

    private @Nullable Object[] table;
    private @Nullable Object   nullValue;

    // 偶数位掩码：table.length - 2（空表时为 0，配合 EMPTY_TABLE 使所有查找直接命中 null）。
    private int     mask;
    private int     size;
    private int     resizeThreshold;
    private int     modCount;
    private boolean hasNullKey;

    public StringMap() {
        this.table = EMPTY_TABLE;
        this.mask = 0;
        this.resizeThreshold = 0;
    }

    public StringMap(final int expectedSize) {
        if (expectedSize < 0) {
            throw new IllegalArgumentException("expectedSize must be >= 0: " + expectedSize);
        }
        if (expectedSize == 0) {
            this.table = EMPTY_TABLE;
            this.mask = 0;
            this.resizeThreshold = 0;
        } else {
            final int cap = capacityFor(expectedSize);
            this.table = new @Nullable Object[cap << 1];
            this.mask = (cap - 1) << 1;
            this.resizeThreshold = cap >>> 1;
        }
    }

    public StringMap(final @Nullable Map<? extends String, ? extends V> source) {
        this(source == null ? 0 : source.size());
        if (source != null) {
            putAll(source);
        }
    }

    /**
     * 复制当前映射内容并返回独立的新实例。
     */
    public StringMap<V> copy() {
        final StringMap<V> copy = new StringMap<>();
        copy.size = this.size;
        copy.mask = this.mask;
        copy.resizeThreshold = this.resizeThreshold;
        copy.hasNullKey = this.hasNullKey;
        copy.nullValue = this.nullValue;
        copy.table = this.table == EMPTY_TABLE ? EMPTY_TABLE : this.table.clone();
        return copy;
    }

    @Override
    public int size() {
        return size;
    }

    @Override
    public boolean isEmpty() {
        return size == 0;
    }

    @Override
    public boolean containsKey(final @Nullable Object key) {
        if (key == null) {
            return hasNullKey;
        }
        return key instanceof String s && containsKey(s);
    }

    /**
     * 强类型 {@link String} 键存在性查询。
     */
    public boolean containsKey(final @Nullable String key) {
        if (key == null) {
            return hasNullKey;
        }
        final @Nullable Object[] t = table;
        final int m = mask;
        final int h = key.hashCode();
        int idx = slotIndex(h, m);
        for (;;) {
            final String k = (String) t[idx];
            if (k == key) {
                return true;
            }
            if (k == null) {
                return false;
            }
            if (k.hashCode() == h && key.equals(k)) {
                return true;
            }
            idx = (idx + 2) & m;
        }
    }

    @Override
    public boolean containsValue(final @Nullable Object value) {
        if (size == 0) {
            return false;
        }
        if (hasNullKey && Objects.equals(nullValue, value)) {
            return true;
        }
        final @Nullable Object[] t = table;
        for (int i = 0; i < t.length; i += 2) {
            if (t[i] != null && Objects.equals(t[i + 1], value)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public @Nullable V get(final @Nullable Object key) {
        if (key == null) {
            return hasNullKey ? cast(nullValue) : null;
        }
        return key instanceof String s ? get(s) : null;
    }

    /**
     * 强类型 {@link String} 键查询。
     */
    public @Nullable V get(final @Nullable String key) {
        if (key == null) {
            return hasNullKey ? cast(nullValue) : null;
        }
        final @Nullable Object[] t = table;
        final int m = mask;
        final int h = key.hashCode();
        int idx = slotIndex(h, m);
        for (;;) {
            final String k = (String) t[idx];
            if (k == key) {
                return cast(t[idx + 1]);
            }
            if (k == null) {
                return null;
            }
            if (k.hashCode() == h && key.equals(k)) {
                return cast(t[idx + 1]);
            }
            idx = (idx + 2) & m;
        }
    }

    @Override
    public V getOrDefault(final @Nullable Object key, final V defaultValue) {
        if (key == null) {
            return hasNullKey ? cast(nullValue) : defaultValue;
        }
        return key instanceof String s ? getOrDefault(s, defaultValue) : defaultValue;
    }

    /**
     * 强类型 {@link String} 键缺省查询，区分键缺失与显式 {@code null} 值。
     */
    public V getOrDefault(final @Nullable String key, final V defaultValue) {
        if (key == null) {
            return hasNullKey ? cast(nullValue) : defaultValue;
        }
        final @Nullable Object[] t = table;
        final int m = mask;
        final int h = key.hashCode();
        int idx = slotIndex(h, m);
        for (;;) {
            final String k = (String) t[idx];
            if (k == key) {
                return cast(t[idx + 1]);
            }
            if (k == null) {
                return defaultValue;
            }
            if (k.hashCode() == h && key.equals(k)) {
                return cast(t[idx + 1]);
            }
            idx = (idx + 2) & m;
        }
    }

    @Override
    public @Nullable V put(final @Nullable String key, final V value) {
        if (key == null) {
            final V old = hasNullKey ? cast(nullValue) : null;
            nullValue = value;
            if (!hasNullKey) {
                hasNullKey = true;
                size++;
                modCount++;
            }
            return old;
        }
        @Nullable Object[] t = table;
        if (t == EMPTY_TABLE) {
            t = initDefaultTable();
        }
        final int m = mask;
        final int h = key.hashCode();
        int idx = slotIndex(h, m);
        while (true) {
            final String k = (String) t[idx];
            if (k == null) {
                t[idx] = key;
                t[idx + 1] = value;
                size++;
                modCount++;
                final int nonNullCount = hasNullKey ? size - 1 : size;
                if (nonNullCount > resizeThreshold) {
                    rehash(t.length);
                }
                return null;
            }
            if (k == key || (k.hashCode() == h && key.equals(k))) {
                final V old = cast(t[idx + 1]);
                t[idx + 1] = value;
                return old;
            }
            idx = (idx + 2) & m;
        }
    }

    @Override
    public @Nullable V putIfAbsent(final @Nullable String key, final V value) {
        if (key == null) {
            if (!hasNullKey || nullValue == null) {
                final V old = hasNullKey ? cast(nullValue) : null;
                nullValue = value;
                if (!hasNullKey) {
                    hasNullKey = true;
                    size++;
                    modCount++;
                }
                return old;
            }
            return cast(nullValue);
        }
        @Nullable Object[] t = table;
        if (t == EMPTY_TABLE) {
            t = initDefaultTable();
        }
        final int m = mask;
        final int h = key.hashCode();
        int idx = slotIndex(h, m);
        while (true) {
            final Object k = t[idx];
            if (k == null) {
                t[idx] = key;
                t[idx + 1] = value;
                size++;
                modCount++;
                final int nonNullCount = hasNullKey ? size - 1 : size;
                if (nonNullCount > resizeThreshold) {
                    rehash(t.length);
                }
                return null;
            }
            if (k == key || (k.hashCode() == h && k.equals(key))) {
                final V existing = cast(t[idx + 1]);
                if (existing != null) {
                    return existing;
                }
                t[idx + 1] = value;
                return null;
            }
            idx = (idx + 2) & m;
        }
    }

    @Override
    public @Nullable V computeIfAbsent(final @Nullable String key, final Function<? super String, ? extends V> mappingFunction) {
        Objects.requireNonNull(mappingFunction, "mappingFunction");
        final V current = get(key);
        if (current != null) {
            return current;
        }
        final int beforeMod = modCount;
        final V computed = key == null ? applyNullKey(mappingFunction) : mappingFunction.apply(key);
        if (modCount != beforeMod) {
            throw new ConcurrentModificationException();
        }
        if (computed != null) {
            put(key, computed);
        }
        return computed;
    }

    @Override
    public void putAll(final Map<? extends String, ? extends V> source) {
        final int incoming = source.size();
        if (incoming == 0) {
            return;
        }
        ensureCapacityFor(size + incoming);
        if (source instanceof StringMap<?> other) {
            if (other.hasNullKey) {
                put(null, cast(other.nullValue));
            }
            final @Nullable Object[] ot = other.table;
            for (int i = 0; i < ot.length; i += 2) {
                final Object k = ot[i];
                if (k != null) {
                    put((String) k, cast(ot[i + 1]));
                }
            }
            return;
        }
        for (final Entry<? extends String, ? extends V> entry : source.entrySet()) {
            put(entry.getKey(), entry.getValue());
        }
    }

    @Override
    public @Nullable V remove(final @Nullable Object key) {
        if (key == null) {
            return removeNullKey();
        }
        return key instanceof String s ? remove(s) : null;
    }

    /**
     * 强类型 {@link String} 键删除。
     */
    public @Nullable V remove(final @Nullable String key) {
        if (key == null) {
            return removeNullKey();
        }
        final @Nullable Object[] t = table;
        final int m = mask;
        final int h = key.hashCode();
        final int idx = slotIndex(h, m);
        final Object k = t[idx];
        final int slot;
        if (k == key) {
            slot = idx;
        } else if (k == null) {
            return null;
        } else {
            slot = findSlotSlow(t, m, idx, key, h, k);
            if (slot < 0) {
                return null;
            }
        }
        final V old = cast(t[slot + 1]);
        backwardShiftDelete(t, m, slot);
        size--;
        modCount++;
        return old;
    }

    @Override
    public void clear() {
        if (size == 0) {
            return;
        }
        modCount++;
        if (table != EMPTY_TABLE) {
            Arrays.fill(table, null);
        }
        hasNullKey = false;
        nullValue = null;
        size = 0;
    }

    @Override
    public void forEach(final BiConsumer<? super String, ? super V> action) {
        Objects.requireNonNull(action, "action");
        if (size == 0) {
            return;
        }
        final int expectedMod = modCount;
        if (hasNullKey) {
            acceptNullKey(action, cast(nullValue));
            if (modCount != expectedMod) {
                throw new ConcurrentModificationException();
            }
        }
        final @Nullable Object[] t = table;
        for (int i = 0; i < t.length; i += 2) {
            final Object k = t[i];
            if (k != null) {
                action.accept((String) k, cast(t[i + 1]));
                if (modCount != expectedMod) {
                    throw new ConcurrentModificationException();
                }
            }
        }
    }

    @Override
    public void replaceAll(final BiFunction<? super String, ? super V, ? extends V> function) {
        Objects.requireNonNull(function, "function");
        if (size == 0) {
            return;
        }
        final int expectedMod = modCount;
        if (hasNullKey) {
            nullValue = applyNullKey(function, cast(nullValue));
            if (modCount != expectedMod) {
                throw new ConcurrentModificationException();
            }
        }
        final @Nullable Object[] t = table;
        for (int i = 0; i < t.length; i += 2) {
            final Object k = t[i];
            if (k != null) {
                t[i + 1] = function.apply((String) k, cast(t[i + 1]));
                if (modCount != expectedMod) {
                    throw new ConcurrentModificationException();
                }
            }
        }
    }

    // 兼容 Map 允许 null 键的语义，同时对外保持 Map<String, V> 类型签名不破坏调用方泛型约束。
    @SuppressWarnings("NullAway")
    private static <V extends @Nullable Object> void acceptNullKey(final BiConsumer<? super String, ? super V> action, final V value) {
        action.accept(null, value);
    }

    @SuppressWarnings("NullAway")
    private static <V extends @Nullable Object> V applyNullKey(final Function<? super String, ? extends V> function) {
        return function.apply(null);
    }

    @SuppressWarnings("NullAway")
    private static <V extends @Nullable Object> V applyNullKey(final BiFunction<? super String, ? super V, ? extends V> function,
                                                               final V value) {
        return function.apply(null, value);
    }

    /**
     * 将全部非空键拷贝到新数组（不含 {@code null} 键），若不存在非空键则返回空数组。
     */
    public String[] nonNullKeysArray() {
        final int nonNullCount = hasNullKey ? size - 1 : size;
        if (nonNullCount == 0) {
            return EMPTY_KEYS;
        }
        final String[] out = new String[nonNullCount];
        final @Nullable Object[] t = table;
        int dst = 0;
        for (int i = 0; i < t.length; i += 2) {
            final Object k = t[i];
            if (k != null) {
                out[dst++] = (String) k;
            }
        }
        return out;
    }

    /**
     * 按字典序返回所有非空键（不含 {@code null} 键）。
     */
    public String[] sortedNonNullKeysArray() {
        final String[] out = nonNullKeysArray();
        if (out.length > 1) {
            Arrays.sort(out);
        }
        return out;
    }

    @Override
    public Set<String> keySet() {
        return new KeySetView();
    }

    @Override
    public Collection<V> values() {
        return new ValuesView();
    }

    @Override
    public Set<Entry<String, V>> entrySet() {
        return new EntrySetView();
    }

    private @Nullable Object[] initDefaultTable() {
        final @Nullable Object[] t = new @Nullable Object[DEFAULT_CAPACITY << 1];
        this.table = t;
        this.mask = (DEFAULT_CAPACITY - 1) << 1;
        this.resizeThreshold = DEFAULT_CAPACITY >>> 1;
        return t;
    }

    private void ensureCapacityFor(final int targetCount) {
        if (targetCount <= resizeThreshold && table != EMPTY_TABLE) {
            return;
        }
        final int newCap = capacityFor(targetCount);
        if (table == EMPTY_TABLE) {
            this.table = new @Nullable Object[newCap << 1];
            this.mask = (newCap - 1) << 1;
            this.resizeThreshold = newCap >>> 1;
        } else {
            rehash(newCap);
        }
    }

    private void rehash(final int newCapacity) {
        final int curCap = table.length >>> 1;
        if (newCapacity > MAX_CAPACITY || newCapacity <= curCap) {
            final int nonNullCount = hasNullKey ? size - 1 : size;
            if (nonNullCount >= curCap - 1) {
                throw new IllegalStateException("StringMap capacity limit exceeded: " + curCap);
            }
            resizeThreshold = curCap - 2;
            return;
        }
        final @Nullable Object[] oldTable = table;
        final @Nullable Object[] newTable = new @Nullable Object[newCapacity << 1];
        final int newMask = (newCapacity - 1) << 1;
        for (int i = 0; i < oldTable.length; i += 2) {
            final Object k = oldTable[i];
            if (k != null) {
                int idx = slotIndex(k.hashCode(), newMask);
                while (newTable[idx] != null) {
                    idx = (idx + 2) & newMask;
                }
                newTable[idx] = k;
                newTable[idx + 1] = oldTable[i + 1];
            }
        }
        this.table = newTable;
        this.mask = newMask;
        this.resizeThreshold = newCapacity >>> 1;
    }

    private @Nullable V removeNullKey() {
        if (!hasNullKey) {
            return null;
        }
        final V old = cast(nullValue);
        hasNullKey = false;
        nullValue = null;
        size--;
        modCount++;
        return old;
    }

    private static int findSlotSlow(final @Nullable Object[] t,
                                    final int m,
                                    int idx,
                                    final String key,
                                    final int h,
                                    final Object first) {
        String k = (String) first;
        if (k.hashCode() == h && key.equals(k)) {
            return idx;
        }
        while (true) {
            idx = (idx + 2) & m;
            k = (String) t[idx];
            if (k == null) {
                return -1;
            }
            if (k == key || (k.hashCode() == h && key.equals(k))) {
                return idx;
            }
        }
    }

    private static void backwardShiftDelete(final @Nullable Object[] t, final int m, final int removedSlot) {
        int hole = removedSlot;
        int next = (hole + 2) & m;
        while (true) {
            final String k = (String) t[next];
            if (k == null) {
                t[hole] = null;
                t[hole + 1] = null;
                return;
            }
            final int ideal = slotIndex(k.hashCode(), m);
            if (((next - ideal) & m) >= ((next - hole) & m)) {
                t[hole] = k;
                t[hole + 1] = t[next + 1];
                hole = next;
            }
            next = (next + 2) & m;
        }
    }

    private static final int HASH_MIX_MULTIPLIER = 0x9E3779B9;

    /**
     * 高位 Fibonacci 偶数槽位映射：打散连续后缀字符串，同时直接对齐偶数槽位。
     */
    static int slotIndex(final int hash, final int evenMask) {
        final int mixed = hash * HASH_MIX_MULTIPLIER;
        return (mixed ^ (mixed >>> 15)) & evenMask;
    }

    static int mix(final int hash) {
        final int mixed = hash * HASH_MIX_MULTIPLIER;
        return mixed ^ (mixed >>> 16);
    }

    private static int capacityFor(final int expectedSize) {
        // 负载因子 0.5：需要 capacity >= 2 * expectedSize。
        final long minCap = (long) expectedSize << 1;
        if (minCap <= MIN_CAPACITY) {
            return MIN_CAPACITY;
        }
        if (minCap >= MAX_CAPACITY) {
            return MAX_CAPACITY;
        }
        return Integer.highestOneBit((int) minCap - 1) << 1;
    }

    // 从底层 Object[] 槽位恢复泛型值类型，调用方已保证槽位有效。
    @SuppressWarnings({"unchecked", "NullAway"})
    private static <V extends @Nullable Object> V cast(final @Nullable Object value) {
        return (V) value;
    }

    /**
     * 倒序槽位迭代器：配合顺时针后移回填删除，非回绕搬移只会把已访问元素留在已访问区；
     * 若回填跨表尾把尚未访问的槽位（{@code next < removedSlot}）搬入已访问区（{@code hole >= removedSlot}），
     * 则记录进 {@code wrappedKeys} 并在主扫描结束后补访，保证不漏不重。
     */
    private abstract class BaseIterator<T extends @Nullable Object> implements Iterator<T> {

        private static final int POS_NONE     = -2;
        private static final int POS_NULL_KEY = -1;

        private int     expectedModCount = modCount;
        private boolean nullPending      = hasNullKey;
        private int     cursor;
        private int     lastReturned     = POS_NONE;
        private int     wrappedIndex;
        private int     wrappedCount;

        private String @Nullable [] wrappedKeys;

        BaseIterator() {
            this.cursor = table.length - 2;
            advanceCursor();
        }

        private void advanceCursor() {
            final @Nullable Object[] t = table;
            while (cursor >= 0 && t[cursor] == null) {
                cursor -= 2;
            }
        }

        @Override
        public final boolean hasNext() {
            return nullPending || cursor >= 0 || wrappedIndex < wrappedCount;
        }

        protected final int nextPosition() {
            if (modCount != expectedModCount) {
                throw new ConcurrentModificationException();
            }
            if (nullPending) {
                nullPending = false;
                lastReturned = POS_NULL_KEY;
                return POS_NULL_KEY;
            }
            if (cursor >= 0) {
                lastReturned = cursor;
                cursor -= 2;
                advanceCursor();
                return lastReturned;
            }
            if (wrappedIndex < wrappedCount) {
                final String wk = Objects.requireNonNull(wrappedKeys)[wrappedIndex++];
                final @Nullable Object[] t = table;
                final int m = mask;
                final int h = wk.hashCode();
                final int idx = slotIndex(h, m);
                final Object k = t[idx];
                final int slot = k == wk ? idx : (k == null ? -1 : findSlotSlow(t, m, idx, wk, h, k));
                if (slot < 0) {
                    throw new ConcurrentModificationException();
                }
                lastReturned = slot;
                return slot;
            }
            throw new NoSuchElementException();
        }

        @Override
        public final void remove() {
            if (lastReturned == POS_NONE) {
                throw new IllegalStateException();
            }
            if (modCount != expectedModCount) {
                throw new ConcurrentModificationException();
            }
            final int pos = lastReturned;
            lastReturned = POS_NONE;
            if (pos == POS_NULL_KEY) {
                removeNullKey();
                expectedModCount = modCount;
                return;
            }
            final @Nullable Object[] t = table;
            final int m = mask;
            backwardShiftDeleteWithWrapCapture(t, m, pos);
            size--;
            modCount++;
            expectedModCount = modCount;
        }

        private void backwardShiftDeleteWithWrapCapture(final @Nullable Object[] t,
                                                        final int m,
                                                        final int removedSlot) {
            int hole = removedSlot;
            int next = (hole + 2) & m;
            while (true) {
                final Object k = t[next];
                if (k == null) {
                    t[hole] = null;
                    t[hole + 1] = null;
                    return;
                }
                final int ideal = slotIndex(k.hashCode(), m);
                if (((next - ideal) & m) >= ((next - hole) & m)) {
                    if (next <= cursor && hole > cursor) {
                        recordWrappedKey((String) k);
                    }
                    t[hole] = k;
                    t[hole + 1] = t[next + 1];
                    hole = next;
                }
                next = (next + 2) & m;
            }
        }

        private void recordWrappedKey(final String k) {
            if (wrappedKeys == null) {
                wrappedKeys = new String[4];
            } else if (wrappedCount == wrappedKeys.length) {
                wrappedKeys = Arrays.copyOf(wrappedKeys, wrappedKeys.length << 1);
            }
            wrappedKeys[wrappedCount++] = k;
        }

    }

    private final class MapEntry implements Entry<String, V> {

        private final @Nullable String key;

        private final boolean isNull;
        private int           hintSlot;

        MapEntry(final @Nullable String key, final boolean isNull, final int hintSlot) {
            this.key = key;
            this.isNull = isNull;
            this.hintSlot = hintSlot;
        }

        @Override
        @SuppressWarnings("NullAway") // 兼容 Map 允许 null 键。
        public String getKey() {
            return key;
        }

        @Override
        public @Nullable V getValue() {
            if (isNull) {
                return cast(nullValue);
            }
            final int slot = resolveSlot();
            return slot >= 0 ? cast(table[slot + 1]) : null;
        }

        @Override
        public @Nullable V setValue(final V value) {
            if (isNull) {
                final V old = cast(nullValue);
                nullValue = value;
                return old;
            }
            final int slot = resolveSlot();
            if (slot >= 0) {
                final V old = cast(table[slot + 1]);
                table[slot + 1] = value;
                return old;
            }
            return put(key, value);
        }

        private int resolveSlot() {
            final String nonNullKey = Objects.requireNonNull(key);
            final @Nullable Object[] t = table;
            final int hint = hintSlot;
            if (hint >= 0 && hint < t.length && t[hint] == nonNullKey) {
                return hint;
            }
            final int m = mask;
            final int h = nonNullKey.hashCode();
            final int idx = slotIndex(h, m);
            final Object k = t[idx];
            final int found = k == nonNullKey ? idx : (k == null ? -1 : findSlotSlow(t, m, idx, nonNullKey, h, k));
            hintSlot = found;
            return found;
        }

        @Override
        public boolean equals(final @Nullable Object o) {
            if (!(o instanceof Entry<?, ?> other)) {
                return false;
            }
            return Objects.equals(key, other.getKey()) && Objects.equals(getValue(), other.getValue());
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(key) ^ Objects.hashCode(getValue());
        }

        @Override
        public String toString() {
            return key + "=" + getValue();
        }

    }

    private final class KeySetView extends AbstractSet<String> {

        @Override
        public int size() {
            return size;
        }

        @Override
        public boolean contains(final @Nullable Object o) {
            return containsKey(o);
        }

        @Override
        public boolean remove(final @Nullable Object o) {
            if (!containsKey(o)) {
                return false;
            }
            StringMap.this.remove(o);
            return true;
        }

        @Override
        public void clear() {
            StringMap.this.clear();
        }

        @Override
        public Iterator<String> iterator() {
            return new BaseIterator<>() {

                @Override
                @SuppressWarnings("NullAway") // 兼容 Map 允许 null 键。
                public String next() {
                    final int pos = nextPosition();
                    return pos < 0 ? null : (String) Objects.requireNonNull(table[pos]);
                }

            };
        }

    }

    private final class ValuesView extends AbstractCollection<V> {

        @Override
        public int size() {
            return size;
        }

        @Override
        public boolean contains(final @Nullable Object o) {
            return containsValue(o);
        }

        @Override
        public void clear() {
            StringMap.this.clear();
        }

        @Override
        public Iterator<V> iterator() {
            return new BaseIterator<>() {

                @Override
                public V next() {
                    final int pos = nextPosition();
                    return cast(pos < 0 ? nullValue : table[pos + 1]);
                }

            };
        }

    }

    private final class EntrySetView extends AbstractSet<Entry<String, V>> {

        @Override
        public int size() {
            return size;
        }

        @Override
        public boolean contains(final @Nullable Object o) {
            if (!(o instanceof Entry<?, ?> entry)) {
                return false;
            }
            final Object k = entry.getKey();
            return containsKey(k) && Objects.equals(get(k), entry.getValue());
        }

        @Override
        public boolean remove(final @Nullable Object o) {
            if (!(o instanceof Entry<?, ?> entry)) {
                return false;
            }
            final Object k = entry.getKey();
            if (!containsKey(k) || !Objects.equals(get(k), entry.getValue())) {
                return false;
            }
            StringMap.this.remove(k);
            return true;
        }

        @Override
        public void clear() {
            StringMap.this.clear();
        }

        @Override
        public Iterator<Entry<String, V>> iterator() {
            return new BaseIterator<>() {

                @Override
                public Entry<String, V> next() {
                    final int pos = nextPosition();
                    return pos < 0 ? new MapEntry(null, true, -1) : new MapEntry((String) table[pos], false, pos);
                }

            };
        }

    }

}
