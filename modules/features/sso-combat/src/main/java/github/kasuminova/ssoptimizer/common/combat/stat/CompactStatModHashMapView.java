package github.kasuminova.ssoptimizer.common.combat.stat;

import com.fs.starfarer.api.combat.MutableStat;

import java.util.AbstractCollection;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * 兼容 {@code MutableStat.get*Mods()} 与 {@code StatBonus.get*Bonuses()} 公开 {@link HashMap} 签名的实时代理视图。
 * 仅在外部调用上述公开方法时按需创建且不回存宿主；只读访问空槽时零底层分配，写操作（含集合视图写操作）均透传到底层紧凑映射并标脏宿主。
 */
public final class CompactStatModHashMapView extends HashMap<String, MutableStat.StatMod> {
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
        if (map == null) {
            return defaultValue;
        }
        if (map instanceof SyncCompactStatModMap) {
            synchronized (map) {
                return map.containsKey(key) ? map.get(key) : defaultValue;
            }
        }
        return map.containsKey(key) ? map.get(key) : defaultValue;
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
        final CompactStatModMap map = writeSlot();
        if (map instanceof SyncCompactStatModMap) {
            synchronized (map) {
                final MutableStat.StatMod cur = map.get(key);
                if (cur != null) {
                    return cur;
                }
                final MutableStat.StatMod prev = map.put(key, value);
                owner.ssoptimizer$markDirtyFromMapView();
                return prev;
            }
        }
        final MutableStat.StatMod cur = map.get(key);
        if (cur != null) {
            return cur;
        }
        final MutableStat.StatMod prev = map.put(key, value);
        owner.ssoptimizer$markDirtyFromMapView();
        return prev;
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
        if (map == null) {
            return null;
        }
        if (map instanceof SyncCompactStatModMap) {
            synchronized (map) {
                final int before = map.size();
                if (before == 0) {
                    return null;
                }
                final MutableStat.StatMod prev = map.remove(key);
                if (map.size() != before) {
                    owner.ssoptimizer$markDirtyFromMapView();
                }
                return prev;
            }
        }
        final int before = map.size();
        if (before == 0) {
            return null;
        }
        final MutableStat.StatMod prev = map.remove(key);
        if (map.size() != before) {
            owner.ssoptimizer$markDirtyFromMapView();
        }
        return prev;
    }

    @Override
    public boolean remove(final Object key, final Object value) {
        final CompactStatModMap map = readSlot();
        if (map == null) {
            return false;
        }
        if (map instanceof SyncCompactStatModMap) {
            synchronized (map) {
                return removeMatchingEntry(map, key, value);
            }
        }
        return removeMatchingEntry(map, key, value);
    }

    private boolean removeMatchingEntry(final CompactStatModMap map, final Object key, final Object value) {
        if (!map.containsKey(key) || !Objects.equals(map.get(key), value)) {
            return false;
        }
        map.remove(key);
        owner.ssoptimizer$markDirtyFromMapView();
        return true;
    }

    @Override
    public boolean replace(final String key, final MutableStat.StatMod oldValue, final MutableStat.StatMod newValue) {
        final CompactStatModMap map = readSlot();
        if (map == null) {
            return false;
        }
        if (map instanceof SyncCompactStatModMap) {
            synchronized (map) {
                return replaceMatchingEntry(map, key, oldValue, newValue);
            }
        }
        return replaceMatchingEntry(map, key, oldValue, newValue);
    }

    private boolean replaceMatchingEntry(final CompactStatModMap map, final String key,
                                         final MutableStat.StatMod oldValue, final MutableStat.StatMod newValue) {
        if (!map.containsKey(key) || !Objects.equals(map.get(key), oldValue)) {
            return false;
        }
        map.put(key, newValue);
        owner.ssoptimizer$markDirtyFromMapView();
        return true;
    }

    @Override
    public MutableStat.StatMod replace(final String key, final MutableStat.StatMod value) {
        final CompactStatModMap map = readSlot();
        if (map == null) {
            return null;
        }
        if (map instanceof SyncCompactStatModMap) {
            synchronized (map) {
                if (!map.containsKey(key)) {
                    return null;
                }
                final MutableStat.StatMod prev = map.put(key, value);
                owner.ssoptimizer$markDirtyFromMapView();
                return prev;
            }
        }
        if (!map.containsKey(key)) {
            return null;
        }
        final MutableStat.StatMod prev = map.put(key, value);
        owner.ssoptimizer$markDirtyFromMapView();
        return prev;
    }

    @Override
    public MutableStat.StatMod computeIfAbsent(final String key,
                                               final Function<? super String, ? extends MutableStat.StatMod> mappingFunction) {
        Objects.requireNonNull(mappingFunction, "mappingFunction");
        final CompactStatModMap map = writeSlot();
        if (map instanceof SyncCompactStatModMap) {
            synchronized (map) {
                return computeIfAbsentInternal(map, key, mappingFunction);
            }
        }
        return computeIfAbsentInternal(map, key, mappingFunction);
    }

    private MutableStat.StatMod computeIfAbsentInternal(
            final CompactStatModMap map,
            final String key,
            final Function<? super String, ? extends MutableStat.StatMod> mappingFunction) {
        final MutableStat.StatMod current = map.get(key);
        if (current != null) {
            return current;
        }
        final MutableStat.StatMod created = mappingFunction.apply(key);
        if (created != null) {
            map.put(key, created);
            owner.ssoptimizer$markDirtyFromMapView();
        }
        return created;
    }

    @Override
    public MutableStat.StatMod computeIfPresent(
            final String key,
            final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction) {
        Objects.requireNonNull(remappingFunction, "remappingFunction");
        final CompactStatModMap map = readSlot();
        if (map == null) {
            return null;
        }
        if (map instanceof SyncCompactStatModMap) {
            synchronized (map) {
                return computeIfPresentInternal(map, key, remappingFunction);
            }
        }
        return computeIfPresentInternal(map, key, remappingFunction);
    }

    private MutableStat.StatMod computeIfPresentInternal(
            final CompactStatModMap map,
            final String key,
            final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction) {
        final MutableStat.StatMod current = map.get(key);
        if (current == null) {
            return null;
        }
        final MutableStat.StatMod next = remappingFunction.apply(key, current);
        if (next != null) {
            map.put(key, next);
        } else {
            map.remove(key);
        }
        owner.ssoptimizer$markDirtyFromMapView();
        return next;
    }

    @Override
    public MutableStat.StatMod compute(
            final String key,
            final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction) {
        Objects.requireNonNull(remappingFunction, "remappingFunction");
        final CompactStatModMap map = writeSlot();
        if (map instanceof SyncCompactStatModMap) {
            synchronized (map) {
                return computeInternal(map, key, remappingFunction);
            }
        }
        return computeInternal(map, key, remappingFunction);
    }

    private MutableStat.StatMod computeInternal(
            final CompactStatModMap map,
            final String key,
            final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction) {
        final MutableStat.StatMod current = map.get(key);
        final MutableStat.StatMod next = remappingFunction.apply(key, current);
        if (next == null) {
            if (current != null || map.containsKey(key)) {
                map.remove(key);
                owner.ssoptimizer$markDirtyFromMapView();
            }
            return null;
        }
        map.put(key, next);
        owner.ssoptimizer$markDirtyFromMapView();
        return next;
    }

    @Override
    public MutableStat.StatMod merge(
            final String key,
            final MutableStat.StatMod value,
            final BiFunction<? super MutableStat.StatMod, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction) {
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(remappingFunction, "remappingFunction");
        final CompactStatModMap map = writeSlot();
        if (map instanceof SyncCompactStatModMap) {
            synchronized (map) {
                return mergeInternal(map, key, value, remappingFunction);
            }
        }
        return mergeInternal(map, key, value, remappingFunction);
    }

    private MutableStat.StatMod mergeInternal(
            final CompactStatModMap map,
            final String key,
            final MutableStat.StatMod value,
            final BiFunction<? super MutableStat.StatMod, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction) {
        final MutableStat.StatMod current = map.get(key);
        final MutableStat.StatMod next = current == null ? value : remappingFunction.apply(current, value);
        if (next == null) {
            map.remove(key);
        } else {
            map.put(key, next);
        }
        owner.ssoptimizer$markDirtyFromMapView();
        return next;
    }

    @Override
    public void replaceAll(final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> function) {
        Objects.requireNonNull(function, "function");
        final CompactStatModMap map = readSlot();
        if (map == null) {
            return;
        }
        if (map instanceof SyncCompactStatModMap) {
            synchronized (map) {
                replaceAllInternal(map, function);
            }
            return;
        }
        replaceAllInternal(map, function);
    }

    private void replaceAllInternal(
            final CompactStatModMap map,
            final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> function) {
        final Object[] snap = map.snapshotEntries();
        if (snap.length == 0) {
            return;
        }
        for (int i = 0; i < snap.length; i += 2) {
            final String k = (String) snap[i];
            final MutableStat.StatMod v = (MutableStat.StatMod) snap[i + 1];
            map.put(k, function.apply(k, v));
        }
        owner.ssoptimizer$markDirtyFromMapView();
    }

    @Override
    public void clear() {
        final CompactStatModMap map = readSlot();
        if (map == null) {
            return;
        }
        if (map instanceof SyncCompactStatModMap) {
            synchronized (map) {
                if (map.isEmpty()) {
                    return;
                }
                map.clear();
                owner.ssoptimizer$markDirtyFromMapView();
            }
            return;
        }
        if (map.isEmpty()) {
            return;
        }
        map.clear();
        owner.ssoptimizer$markDirtyFromMapView();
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
        if (map == null) {
            return other.isEmpty();
        }
        return map.equals(other);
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

    private List<String> snapshotKeys() {
        final CompactStatModMap map = readSlot();
        if (map == null) {
            return List.of();
        }
        final Object[] snap = map.snapshotEntries();
        if (snap.length == 0) {
            return List.of();
        }
        final List<String> keys = new ArrayList<>(snap.length >> 1);
        for (int i = 0; i < snap.length; i += 2) {
            keys.add((String) snap[i]);
        }
        return keys;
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
            final Iterator<String> it = snapshotKeys().iterator();
            return new Iterator<>() {
                private String lastKey;
                private boolean canRemove;

                @Override
                public boolean hasNext() {
                    return it.hasNext();
                }

                @Override
                public String next() {
                    lastKey = it.next();
                    canRemove = true;
                    return lastKey;
                }

                @Override
                public void remove() {
                    if (!canRemove) {
                        throw new IllegalStateException();
                    }
                    canRemove = false;
                    CompactStatModHashMapView.this.remove(lastKey);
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
            final CompactStatModMap map = readSlot();
            final Object[] snap = map == null ? EMPTY_SNAPSHOT : map.snapshotEntries();
            return new Iterator<>() {
                private int index;
                private String lastKey;
                private boolean canRemove;

                @Override
                public boolean hasNext() {
                    return index < snap.length;
                }

                @Override
                public MutableStat.StatMod next() {
                    if (index >= snap.length) {
                        throw new java.util.NoSuchElementException();
                    }
                    lastKey = (String) snap[index];
                    final MutableStat.StatMod val = (MutableStat.StatMod) snap[index + 1];
                    index += 2;
                    canRemove = true;
                    return val;
                }

                @Override
                public void remove() {
                    if (!canRemove) {
                        throw new IllegalStateException();
                    }
                    canRemove = false;
                    CompactStatModHashMapView.this.remove(lastKey);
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
            if (!(o instanceof Entry<?, ?> entry)) {
                return false;
            }
            return CompactStatModHashMapView.this.remove(entry.getKey(), entry.getValue());
        }

        @Override
        public void clear() {
            CompactStatModHashMapView.this.clear();
        }

        @Override
        public Iterator<Entry<String, MutableStat.StatMod>> iterator() {
            final Iterator<String> it = snapshotKeys().iterator();
            return new Iterator<>() {
                private String lastKey;
                private boolean canRemove;

                @Override
                public boolean hasNext() {
                    return it.hasNext();
                }

                @Override
                public Entry<String, MutableStat.StatMod> next() {
                    final String k = it.next();
                    lastKey = k;
                    canRemove = true;
                    return new Entry<>() {
                        @Override
                        public String getKey() {
                            return k;
                        }

                        @Override
                        public MutableStat.StatMod getValue() {
                            return CompactStatModHashMapView.this.get(k);
                        }

                        @Override
                        public MutableStat.StatMod setValue(final MutableStat.StatMod value) {
                            return CompactStatModHashMapView.this.put(k, value);
                        }

                        @Override
                        public boolean equals(final Object o) {
                            if (!(o instanceof Entry<?, ?> other)) {
                                return false;
                            }
                            return Objects.equals(k, other.getKey()) && Objects.equals(getValue(), other.getValue());
                        }

                        @Override
                        public int hashCode() {
                            return Objects.hashCode(k) ^ Objects.hashCode(getValue());
                        }
                    };
                }

                @Override
                public void remove() {
                    if (!canRemove) {
                        throw new IllegalStateException();
                    }
                    canRemove = false;
                    CompactStatModHashMapView.this.remove(lastKey);
                }
            };
        }
    }

    private static final Object[] EMPTY_SNAPSHOT = new Object[0];
}
