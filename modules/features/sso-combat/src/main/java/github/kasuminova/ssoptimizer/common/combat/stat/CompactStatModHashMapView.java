package github.kasuminova.ssoptimizer.common.combat.stat;

import com.fs.starfarer.api.combat.MutableStat;
import org.jspecify.annotations.Nullable;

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

    private static final @Nullable Object[] EMPTY_SNAPSHOT = new @Nullable Object[0];

    private final CompactStatMapOwner owner;

    private final int slot;

    public CompactStatModHashMapView(final CompactStatMapOwner owner, final int slot) {
        super(0);
        this.owner = owner;
        this.slot = slot;
    }

    private @Nullable CompactStatModMap readSlot() {
        return owner.ssoptimizer$getMapSlot(slot, false);
    }

    private CompactStatModMap writeSlot() {
        final CompactStatModMap map = owner.ssoptimizer$getMapSlot(slot, true);
        if (map == null) {
            throw new IllegalStateException("CompactStatMapOwner returned null when create=true: slot=" + slot);
        }
        return map;
    }

    private @Nullable Object[] readSnapshot() {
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
    public MutableStat.@Nullable StatMod get(final @Nullable Object key) {
        final CompactStatModMap map = readSlot();
        return map == null ? null : map.get(key);
    }

    @Override
    public MutableStat.@Nullable StatMod getOrDefault(final @Nullable Object key,
                                                      final MutableStat.@Nullable StatMod defaultValue) {
        final CompactStatModMap map = readSlot();
        return map == null ? defaultValue : map.getOrDefault(key, defaultValue);
    }

    @Override
    public boolean containsKey(final @Nullable Object key) {
        final CompactStatModMap map = readSlot();
        return map != null && map.containsKey(key);
    }

    @Override
    public boolean containsValue(final @Nullable Object value) {
        final CompactStatModMap map = readSlot();
        return map != null && map.containsValue(value);
    }

    @Override
    public MutableStat.@Nullable StatMod put(final @Nullable String key,
                                             final MutableStat.@Nullable StatMod value) {
        final MutableStat.StatMod prev = writeSlot().put(key, value);
        owner.ssoptimizer$markDirtyFromMapView();
        return prev;
    }

    @Override
    public MutableStat.@Nullable StatMod putIfAbsent(final @Nullable String key,
                                                     final MutableStat.@Nullable StatMod value) {
        return writeSlot().putIfAbsent(key, value, owner);
    }

    @Override
    public void putAll(final @Nullable Map<? extends String, ? extends MutableStat.StatMod> m) {
        if (m == null || m.isEmpty()) {
            return;
        }
        writeSlot().putAll(m);
        owner.ssoptimizer$markDirtyFromMapView();
    }

    @Override
    public MutableStat.@Nullable StatMod remove(final @Nullable Object key) {
        final CompactStatModMap map = readSlot();
        return map == null ? null : map.remove(key, owner);
    }

    @Override
    public boolean remove(final @Nullable Object key, final @Nullable Object value) {
        final CompactStatModMap map = readSlot();
        if (map != null && map.remove(key, value)) {
            owner.ssoptimizer$markDirtyFromMapView();
            return true;
        }
        return false;
    }

    @Override
    public boolean replace(final @Nullable String key,
                           final MutableStat.@Nullable StatMod oldValue,
                           final MutableStat.@Nullable StatMod newValue) {
        final CompactStatModMap map = readSlot();
        if (map != null && map.replace(key, oldValue, newValue)) {
            owner.ssoptimizer$markDirtyFromMapView();
            return true;
        }
        return false;
    }

    @Override
    public MutableStat.@Nullable StatMod replace(final @Nullable String key,
                                                 final MutableStat.@Nullable StatMod value) {
        final CompactStatModMap map = readSlot();
        return map == null ? null : map.replace(key, value, owner);
    }

    @Override
    public MutableStat.@Nullable StatMod computeIfAbsent(
                                                         final @Nullable String key,
                                                         final Function<? super String, ? extends MutableStat.StatMod> mappingFunction) {
        Objects.requireNonNull(mappingFunction, "mappingFunction");
        return writeSlot().computeIfAbsent(key, mappingFunction, owner);
    }

    @Override
    public MutableStat.@Nullable StatMod computeIfPresent(
                                                          final @Nullable String key,
                                                          final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction) {
        Objects.requireNonNull(remappingFunction, "remappingFunction");
        final CompactStatModMap map = readSlot();
        return map == null ? null : map.computeIfPresent(key, remappingFunction, owner);
    }

    @Override
    public MutableStat.@Nullable StatMod compute(
                                                 final @Nullable String key,
                                                 final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction) {
        Objects.requireNonNull(remappingFunction, "remappingFunction");
        return writeSlot().compute(key, remappingFunction, owner);
    }

    @Override
    public MutableStat.@Nullable StatMod merge(
                                               final @Nullable String key,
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
    public boolean equals(final @Nullable Object o) {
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

    private abstract class SnapshotIterator<E extends @Nullable Object> implements Iterator<E> {

        private final @Nullable Object[] snap = readSnapshot();

        private @Nullable String lastKey;

        private int     index;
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

        protected abstract E element(@Nullable String key, MutableStat.@Nullable StatMod value);

    }

    private final class ViewKeySet extends AbstractSet<String> {

        @Override
        public int size() {
            return CompactStatModHashMapView.this.size();
        }

        @Override
        public boolean contains(final @Nullable Object o) {
            return CompactStatModHashMapView.this.containsKey(o);
        }

        @Override
        public boolean remove(final @Nullable Object o) {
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
                @SuppressWarnings("NullAway") // 需兼容映射内已存 null 键的视图迭代
                protected String element(final @Nullable String key, final MutableStat.@Nullable StatMod value) {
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
        public boolean contains(final @Nullable Object o) {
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
                @SuppressWarnings("NullAway") // 需兼容映射内已存 null 值的视图迭代
                protected MutableStat.StatMod element(final @Nullable String key, final MutableStat.@Nullable StatMod value) {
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
        public boolean contains(final @Nullable Object o) {
            if (!(o instanceof Entry<?, ?> entry)) {
                return false;
            }
            final Object key = entry.getKey();
            return CompactStatModHashMapView.this.containsKey(key)
                    && Objects.equals(CompactStatModHashMapView.this.get(key), entry.getValue());
        }

        @Override
        public boolean remove(final @Nullable Object o) {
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
                protected Entry<String, MutableStat.StatMod> element(final @Nullable String key,
                                                                     final MutableStat.@Nullable StatMod value) {
                    return new ViewEntry(key);
                }

            };
        }

    }

    private final class ViewEntry implements Entry<String, MutableStat.StatMod> {

        private final @Nullable String key;

        ViewEntry(final @Nullable String key) {
            this.key = key;
        }

        @Override
        @SuppressWarnings("NullAway") // 需兼容映射内已存 null 键的 Entry.getKey
        public String getKey() {
            return key;
        }

        @Override
        @SuppressWarnings("NullAway") // 需兼容映射内已存 null 值的 Entry.getValue
        public MutableStat.StatMod getValue() {
            return CompactStatModHashMapView.this.get(key);
        }

        @Override
        @SuppressWarnings("NullAway") // 需兼容映射内已存 null 值的 Entry.setValue
        public MutableStat.StatMod setValue(final MutableStat.@Nullable StatMod value) {
            return CompactStatModHashMapView.this.put(key, value);
        }

        @Override
        public boolean equals(final @Nullable Object o) {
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
