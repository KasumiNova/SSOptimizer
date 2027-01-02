package github.kasuminova.ssoptimizer.util.collection;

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

/**
 * 基于共享 {@link StringKeySchema} 的紧凑 {@link Map} 实现。
 * 常规写入模式内键时只占用单个 {@code Object[]} 数组，支持通过 {@link #setAtSlot(int, Object)} 零哈希写入；
 * 一旦写入不在模式中的新键（包括 {@code null} 键），自动升格为 {@link StringMap}，对外保持完整 {@link Map} 语义。
 * 本类非线程安全。
 */
public final class SchemaStringMap<V> extends AbstractMap<String, V> {

    private static final Object UNSET = new Object();

    private final StringKeySchema schema;

    private Object[]     values;
    private int          presentCount;
    private int          modCount;
    private StringMap<V> overflow;

    public SchemaStringMap(final StringKeySchema schema) {
        this.schema = Objects.requireNonNull(schema, "schema");
        this.values = new Object[schema.slotCount()];
        Arrays.fill(this.values, UNSET);
    }

    /**
     * 所属共享键模式。
     */
    public StringKeySchema schema() {
        return schema;
    }

    /**
     * 按模式槽位下标直接写入值（零哈希、无键查找）。
     * 若本实例尚未升格，直接写入槽位数组；已升格时退回常规键写入。
     */
    public V setAtSlot(final int slot, final V value) {
        if (overflow != null) {
            return overflow.put(schema.keyAt(slot), value);
        }
        final Object prev = values[slot];
        values[slot] = value;
        if (prev == UNSET) {
            presentCount++;
            modCount++;
            return null;
        }
        return cast(prev);
    }

    @Override
    public int size() {
        return overflow != null ? overflow.size() : presentCount;
    }

    @Override
    public boolean isEmpty() {
        return size() == 0;
    }

    @Override
    public boolean containsKey(final Object key) {
        if (overflow != null) {
            return overflow.containsKey(key);
        }
        return key instanceof String s && containsKey(s);
    }

    /**
     * 强类型 {@link String} 键存在性查询。
     */
    public boolean containsKey(final String key) {
        if (overflow != null) {
            return overflow.containsKey(key);
        }
        final int slot = schema.indexOf(key);
        return slot >= 0 && values[slot] != UNSET;
    }

    @Override
    public V get(final Object key) {
        if (overflow != null) {
            return overflow.get(key);
        }
        return key instanceof String s ? get(s) : null;
    }

    /**
     * 强类型 {@link String} 键查询。
     */
    public V get(final String key) {
        if (overflow != null) {
            return overflow.get(key);
        }
        final int slot = schema.indexOf(key);
        if (slot < 0) {
            return null;
        }
        final Object val = values[slot];
        return val == UNSET ? null : cast(val);
    }

    @Override
    public V getOrDefault(final Object key, final V defaultValue) {
        if (overflow != null) {
            return overflow.getOrDefault(key, defaultValue);
        }
        return key instanceof String s ? getOrDefault(s, defaultValue) : defaultValue;
    }

    /**
     * 强类型 {@link String} 键缺省查询。
     */
    public V getOrDefault(final String key, final V defaultValue) {
        if (overflow != null) {
            return overflow.getOrDefault(key, defaultValue);
        }
        final int slot = schema.indexOf(key);
        if (slot < 0) {
            return defaultValue;
        }
        final Object val = values[slot];
        return val == UNSET ? defaultValue : cast(val);
    }

    @Override
    public V put(final String key, final V value) {
        if (overflow != null) {
            return overflow.put(key, value);
        }
        final int slot = schema.indexOf(key);
        if (slot >= 0) {
            return setAtSlot(slot, value);
        }
        return promote().put(key, value);
    }

    @Override
    public V remove(final Object key) {
        if (overflow != null) {
            return overflow.remove(key);
        }
        return key instanceof String s ? remove(s) : null;
    }

    /**
     * 强类型 {@link String} 键删除。
     */
    public V remove(final String key) {
        if (overflow != null) {
            return overflow.remove(key);
        }
        final int slot = schema.indexOf(key);
        if (slot < 0) {
            return null;
        }
        final Object prev = values[slot];
        if (prev == UNSET) {
            return null;
        }
        values[slot] = UNSET;
        presentCount--;
        modCount++;
        return cast(prev);
    }

    @Override
    public void clear() {
        if (overflow != null) {
            overflow.clear();
            return;
        }
        if (presentCount > 0) {
            Arrays.fill(values, UNSET);
            presentCount = 0;
            modCount++;
        }
    }

    @Override
    public void forEach(final BiConsumer<? super String, ? super V> action) {
        Objects.requireNonNull(action, "action");
        if (overflow != null) {
            overflow.forEach(action);
            return;
        }
        if (presentCount == 0) {
            return;
        }
        final int expectedMod = modCount;
        final Object[] vs = values;
        for (int i = 0; i < vs.length; i++) {
            final Object v = vs[i];
            if (v != UNSET) {
                action.accept(schema.keyAt(i), cast(v));
                if (overflow != null || modCount != expectedMod) {
                    throw new ConcurrentModificationException();
                }
            }
        }
    }

    /**
     * 返回全部已赋值的非空键数组。
     */
    public String[] nonNullKeysArray() {
        if (overflow != null) {
            return overflow.nonNullKeysArray();
        }
        if (presentCount == 0) {
            return new String[0];
        }
        final String[] out = new String[presentCount];
        final Object[] vs = values;
        int dst = 0;
        for (int i = 0; i < vs.length; i++) {
            if (vs[i] != UNSET) {
                out[dst++] = schema.keyAt(i);
            }
        }
        return out;
    }

    /**
     * 按字典序返回全部已赋值的非空键数组。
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
        return overflow != null ? overflow.keySet() : new KeySetView();
    }

    @Override
    public Collection<V> values() {
        return overflow != null ? overflow.values() : new ValuesView();
    }

    @Override
    public Set<Entry<String, V>> entrySet() {
        return overflow != null ? overflow.entrySet() : new EntrySetView();
    }

    private StringMap<V> promote() {
        final StringMap<V> map = new StringMap<>(presentCount + 4);
        final Object[] vs = values;
        for (int i = 0; i < vs.length; i++) {
            final Object v = vs[i];
            if (v != UNSET) {
                map.put(schema.keyAt(i), cast(v));
            }
        }
        this.overflow = map;
        this.values = null;
        this.presentCount = 0;
        this.modCount++;
        return map;
    }

    @SuppressWarnings("unchecked")
    private static <V> V cast(final Object value) {
        return (V) value;
    }

    private abstract class SlotIterator<T> implements Iterator<T> {

        private int expectedMod = modCount;
        private int cursor;
        private int lastSlot    = -1;

        SlotIterator() {
            advance();
        }

        private void advance() {
            final Object[] vs = values;
            if (vs == null) {
                return;
            }
            while (cursor < vs.length && vs[cursor] == UNSET) {
                cursor++;
            }
        }

        @Override
        public boolean hasNext() {
            return overflow != null || (values != null && cursor < values.length);
        }

        protected int nextSlot() {
            if (overflow != null || modCount != expectedMod) {
                throw new ConcurrentModificationException();
            }
            if (cursor >= values.length) {
                throw new NoSuchElementException();
            }
            lastSlot = cursor;
            cursor++;
            advance();
            return lastSlot;
        }

        @Override
        public void remove() {
            if (lastSlot < 0) {
                throw new IllegalStateException();
            }
            if (overflow != null || modCount != expectedMod) {
                throw new ConcurrentModificationException();
            }
            values[lastSlot] = UNSET;
            presentCount--;
            modCount++;
            expectedMod = modCount;
            lastSlot = -1;
        }

    }

    private final class SchemaEntry implements Entry<String, V> {

        private final int    slot;
        private final String key;

        SchemaEntry(final int slot) {
            this.slot = slot;
            this.key = schema.keyAt(slot);
        }

        @Override
        public String getKey() {
            return key;
        }

        @Override
        public V getValue() {
            if (overflow != null) {
                return overflow.get(key);
            }
            final Object v = values[slot];
            return v == UNSET ? null : cast(v);
        }

        @Override
        public V setValue(final V value) {
            if (overflow != null) {
                return overflow.put(key, value);
            }
            final Object prev = values[slot];
            values[slot] = value;
            if (prev == UNSET) {
                presentCount++;
                modCount++;
                return null;
            }
            return cast(prev);
        }

        @Override
        public boolean equals(final Object o) {
            if (!(o instanceof Entry<?, ?> other)) {
                return false;
            }
            return Objects.equals(key, other.getKey()) && Objects.equals(getValue(), other.getValue());
        }

        @Override
        public int hashCode() {
            return key.hashCode() ^ Objects.hashCode(getValue());
        }

    }

    private final class KeySetView extends AbstractSet<String> {

        @Override
        public int size() {
            return SchemaStringMap.this.size();
        }

        @Override
        public boolean contains(final Object o) {
            return containsKey(o);
        }

        @Override
        public boolean remove(final Object o) {
            if (!containsKey(o)) {
                return false;
            }
            SchemaStringMap.this.remove(o);
            return true;
        }

        @Override
        public void clear() {
            SchemaStringMap.this.clear();
        }

        @Override
        public Iterator<String> iterator() {
            if (overflow != null) {
                return overflow.keySet().iterator();
            }
            return new SlotIterator<>() {

                @Override
                public String next() {
                    return schema.keyAt(nextSlot());
                }

            };
        }

    }

    private final class ValuesView extends AbstractCollection<V> {

        @Override
        public int size() {
            return SchemaStringMap.this.size();
        }

        @Override
        public void clear() {
            SchemaStringMap.this.clear();
        }

        @Override
        public Iterator<V> iterator() {
            if (overflow != null) {
                return overflow.values().iterator();
            }
            return new SlotIterator<>() {

                @Override
                public V next() {
                    return cast(values[nextSlot()]);
                }

            };
        }

    }

    private final class EntrySetView extends AbstractSet<Entry<String, V>> {

        @Override
        public int size() {
            return SchemaStringMap.this.size();
        }

        @Override
        public boolean contains(final Object o) {
            if (!(o instanceof Entry<?, ?> entry)) {
                return false;
            }
            final Object k = entry.getKey();
            return containsKey(k) && Objects.equals(get(k), entry.getValue());
        }

        @Override
        public boolean remove(final Object o) {
            if (!(o instanceof Entry<?, ?> entry)) {
                return false;
            }
            final Object k = entry.getKey();
            if (!containsKey(k) || !Objects.equals(get(k), entry.getValue())) {
                return false;
            }
            SchemaStringMap.this.remove(k);
            return true;
        }

        @Override
        public void clear() {
            SchemaStringMap.this.clear();
        }

        @Override
        public Iterator<Entry<String, V>> iterator() {
            if (overflow != null) {
                return overflow.entrySet().iterator();
            }
            return new SlotIterator<>() {

                @Override
                public Entry<String, V> next() {
                    return new SchemaEntry(nextSlot());
                }

            };
        }

    }

}
