package github.kasuminova.ssoptimizer.common.combat.stat;

import com.fs.starfarer.api.combat.MutableStat;

import java.util.AbstractCollection;
import java.util.AbstractSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * 兼容 {@code MutableStat.get*Mods()} 与 {@code StatBonus.get*Bonuses()} 公开 {@link HashMap} 签名的代理视图。
 * 仅在外部调用时按需创建且不回存宿主；只读访问空槽时不分配底层存储，写操作（含集合视图写操作）均同步到底层映射并标脏宿主。
 */
public final class CompactStatModHashMapView extends HashMap<String, MutableStat.StatMod> {

    private static final Object[] EMPTY_SNAPSHOT = new Object[0];

    private final CompactStatMapOwner owner;

    private final int slot;

    public CompactStatModHashMapView(final CompactStatMapOwner owner, final int slot) {
        super(0);
        this.owner = owner;
        this.slot = slot;
    }

    private CompactStatModMap readSlot() {
        return owner.ssoptimizer$getMapSlot(slot, false);
    }

    private CompactStatModMap writeSlot() {
        return owner.ssoptimizer$getMapSlot(slot, true);
    }

    private Object[] readSnapshot() {
        final CompactStatModMap map = readSlot();
        return map == null ? EMPTY_SNAPSHOT : map.snapshotEntries();
    }

    @Override
    public int size() {
        final CompactStatModMap map = readSlot();
        return map == null ? 0 : map.size();
    }

    @Override
    public boolean isEmpty() {
        final CompactStatModMap map = readSlot();
        return map == null || map.isEmpty();
    }

    @Override
    public MutableStat.StatMod get(final Object key) {
        final CompactStatModMap map = readSlot();
        return map == null ? null : map.get(key);
    }

    @Override
    public MutableStat.StatMod getOrDefault(final Object key, final MutableStat.StatMod defaultValue) {
        final CompactStatModMap map = readSlot();
        return map == null ? defaultValue : map.getOrDefault(key, defaultValue);
    }

    @Override
    public boolean containsKey(final Object key) {
        final CompactStatModMap map = readSlot();
        return map != null && map.containsKey(key);
    }

    @Override
    public boolean containsValue(final Object value) {
        final CompactStatModMap map = readSlot();
        return map != null && map.containsValue(value);
    }

    @Override
    public MutableStat.StatMod put(final String key, final MutableStat.StatMod value) {
        final MutableStat.StatMod prev = writeSlot().put(key, value);
        owner.ssoptimizer$markDirtyFromMapView();
        return prev;
    }

    @Override
    public MutableStat.StatMod putIfAbsent(final String key, final MutableStat.StatMod value) {
        return writeSlot().putIfAbsent(key, value, owner);
    }

    @Override
    public void putAll(final Map<? extends String, ? extends MutableStat.StatMod> m) {
        if (m == null || m.isEmpty()) {
            return;
        }
        writeSlot().putAll(m);
        owner.ssoptimizer$markDirtyFromMapView();
    }

    @Override
    public MutableStat.StatMod remove(final Object key) {
        final CompactStatModMap map = readSlot();
        return map == null ? null : map.remove(key, owner);
    }

    @Override
    public boolean remove(final Object key, final Object value) {
        final CompactStatModMap map = readSlot();
        if (map != null && map.remove(key, value)) {
            owner.ssoptimizer$markDirtyFromMapView();
            return true;
        }
        return false;
    }

    @Override
    public boolean replace(final String key, final MutableStat.StatMod oldValue, final MutableStat.StatMod newValue) {
        final CompactStatModMap map = readSlot();
        if (map != null && map.replace(key, oldValue, newValue)) {
            owner.ssoptimizer$markDirtyFromMapView();
            return true;
        }
        return false;
    }

    @Override
    public MutableStat.StatMod replace(final String key, final MutableStat.StatMod value) {
        final CompactStatModMap map = readSlot();
        return map == null ? null : map.replace(key, value, owner);
    }

    @Override
    public MutableStat.StatMod computeIfAbsent(
            final String key,
            final Function<? super String, ? extends MutableStat.StatMod> mappingFunction) {
        Objects.requireNonNull(mappingFunction, "mappingFunction");
        return writeSlot().computeIfAbsent(key, mappingFunction, owner);
    }

    @Override
    public MutableStat.StatMod computeIfPresent(
            final String key,
            final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction) {
        Objects.requireNonNull(remappingFunction, "remappingFunction");
        final CompactStatModMap map = readSlot();
        return map == null ? null : map.computeIfPresent(key, remappingFunction, owner);
    }

    @Override
    public MutableStat.StatMod compute(
            final String key,
            final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction) {
        Objects.requireNonNull(remappingFunction, "remappingFunction");
        return writeSlot().compute(key, remappingFunction, owner);
    }

    @Override
    public MutableStat.StatMod merge(
            final String key,
            final MutableStat.StatMod value,
            final BiFunction<? super MutableStat.StatMod, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction) {
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(remappingFunction, "remappingFunction");
        return writeSlot().merge(key, value, remappingFunction, owner);
    }

    @Override
    public void replaceAll(final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> function) {
        Objects.requireNonNull(function, "function");
        final CompactStatModMap map = readSlot();
        if (map != null) {
            map.replaceAll(function, owner);
        }
    }

    @Override
    public void clear() {
        final CompactStatModMap map = readSlot();
        if (map != null && map.clearIfNonEmpty()) {
            owner.ssoptimizer$markDirtyFromMapView();
        }
    }

    @Override
    public Set<String> keySet() {
        return new ViewKeySet();
    }

    @Override
    public Collection<MutableStat.StatMod> values() {
        return new ViewValues();
    }

    @Override
    public Set<Entry<String, MutableStat.StatMod>> entrySet() {
        return new ViewEntrySet();
    }

    @Override
    public void forEach(final BiConsumer<? super String, ? super MutableStat.StatMod> action) {
        Objects.requireNonNull(action, "action");
        final CompactStatModMap map = readSlot();
        if (map != null) {
            map.forEach(action);
        }
    }

    @Override
    public boolean equals(final Object o) {
        if (o == this) {
            return true;
        }
        if (!(o instanceof Map<?, ?> other)) {
            return false;
        }
        final CompactStatModMap map = readSlot();
        return map == null ? other.isEmpty() : map.equals(other);
    }

    @Override
    public int hashCode() {
        final CompactStatModMap map = readSlot();
        return map == null ? 0 : map.hashCode();
    }

    @Override
    public String toString() {
        final CompactStatModMap map = readSlot();
        return map == null ? "{}" : map.toString();
    }

    @Override
    public Object clone() {
        final CompactStatModMap map = readSlot();
        return map == null ? new LinkedHashMap<>() : new LinkedHashMap<>(map);
    }

    private abstract class SnapshotIterator<E> implements Iterator<E> {

        private final Object[] snap = readSnapshot();

        private int     index;
        private String  lastKey;
        private boolean canRemove;

        @Override
        public boolean hasNext() {
            return index < snap.length;
        }

        @Override
        public E next() {
            if (index >= snap.length) {
                throw new NoSuchElementException();
            }
            final String key = (String) snap[index];
            final MutableStat.StatMod val = (MutableStat.StatMod) snap[index + 1];
            index += 2;
            lastKey = key;
            canRemove = true;
            return element(key, val);
        }

        @Override
        public void remove() {
            if (!canRemove) {
                throw new IllegalStateException();
            }
            canRemove = false;
            CompactStatModHashMapView.this.remove(lastKey);
        }

        protected abstract E element(String key, MutableStat.StatMod value);

    }

    private final class ViewKeySet extends AbstractSet<String> {

        @Override
        public int size() {
            return CompactStatModHashMapView.this.size();
        }

        @Override
        public boolean contains(final Object o) {
            return CompactStatModHashMapView.this.containsKey(o);
        }

        @Override
        public boolean remove(final Object o) {
            final int before = CompactStatModHashMapView.this.size();
            CompactStatModHashMapView.this.remove(o);
            return CompactStatModHashMapView.this.size() != before;
        }

        @Override
        public void clear() {
            CompactStatModHashMapView.this.clear();
        }

        @Override
        public Iterator<String> iterator() {
            return new SnapshotIterator<>() {

                @Override
                protected String element(final String key, final MutableStat.StatMod value) {
                    return key;
                }

            };
        }

    }

    private final class ViewValues extends AbstractCollection<MutableStat.StatMod> {

        @Override
        public int size() {
            return CompactStatModHashMapView.this.size();
        }

        @Override
        public boolean contains(final Object o) {
            return CompactStatModHashMapView.this.containsValue(o);
        }

        @Override
        public void clear() {
            CompactStatModHashMapView.this.clear();
        }

        @Override
        public Iterator<MutableStat.StatMod> iterator() {
            return new SnapshotIterator<>() {

                @Override
                protected MutableStat.StatMod element(final String key, final MutableStat.StatMod value) {
                    return value;
                }

            };
        }

    }

    private final class ViewEntrySet extends AbstractSet<Entry<String, MutableStat.StatMod>> {

        @Override
        public int size() {
            return CompactStatModHashMapView.this.size();
        }

        @Override
        public boolean contains(final Object o) {
            if (!(o instanceof Entry<?, ?> entry)) {
                return false;
            }
            final Object key = entry.getKey();
            return CompactStatModHashMapView.this.containsKey(key)
                    && Objects.equals(CompactStatModHashMapView.this.get(key), entry.getValue());
        }

        @Override
        public boolean remove(final Object o) {
            return o instanceof Entry<?, ?> entry
                    && CompactStatModHashMapView.this.remove(entry.getKey(), entry.getValue());
        }

        @Override
        public void clear() {
            CompactStatModHashMapView.this.clear();
        }

        @Override
        public Iterator<Entry<String, MutableStat.StatMod>> iterator() {
            return new SnapshotIterator<>() {

                @Override
                protected Entry<String, MutableStat.StatMod> element(final String key, final MutableStat.StatMod value) {
                    return new ViewEntry(key);
                }

            };
        }

    }

    private final class ViewEntry implements Entry<String, MutableStat.StatMod> {

        private final String key;

        ViewEntry(final String key) {
            this.key = key;
        }

        @Override
        public String getKey() {
            return key;
        }

        @Override
        public MutableStat.StatMod getValue() {
            return CompactStatModHashMapView.this.get(key);
        }

        @Override
        public MutableStat.StatMod setValue(final MutableStat.StatMod value) {
            return CompactStatModHashMapView.this.put(key, value);
        }

        @Override
        public boolean equals(final Object o) {
            return o instanceof Entry<?, ?> other
                    && Objects.equals(key, other.getKey())
                    && Objects.equals(getValue(), other.getValue());
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(key) ^ Objects.hashCode(getValue());
        }

    }

}
