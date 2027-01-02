package github.kasuminova.ssoptimizer.common.combat.stat;

import com.fs.starfarer.api.combat.MutableStat;
import org.jspecify.annotations.Nullable;

import java.util.AbstractCollection;
import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Collection;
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
 * 面向 {@code MutableStat} 与 {@code StatBonus} 的极紧凑有序映射，保留插入顺序并支持空键与空值。
 * 三态自适应存储：{@code size == 1} 内联在对象字段内（仅 24B），{@code 2..8} 使用交错扁平数组，
 * 超过 8 项时自动升级为 {@link LinkedHashMap}。
 */
public class CompactStatModMap implements Map<String, MutableStat.StatMod> {

    private static final Object NULL_KEY          = new Object();
    private static final int    MAX_ARRAY_ENTRIES = 8;

    private @Nullable Object primary;
    private @Nullable Object singleValue;

    private int size;

    public CompactStatModMap() {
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
        final int n = size;
        if (n == 0) {
            return false;
        }
        if (n == 1) {
            return keyEquals(unmaskNullKey(primary), key);
        }
        if (primary instanceof @Nullable Object[] arr) {
            return indexOfKey(arr, n, key) >= 0;
        }
        return asOverflowMap().containsKey(key);
    }

    @Override
    public boolean containsValue(final @Nullable Object value) {
        final int n = size;
        if (n == 0) {
            return false;
        }
        if (n == 1) {
            return Objects.equals(singleValue, value);
        }
        if (primary instanceof @Nullable Object[] arr) {
            for (int i = 0, limit = n << 1; i < limit; i += 2) {
                if (Objects.equals(arr[i + 1], value)) {
                    return true;
                }
            }
            return false;
        }
        return asOverflowMap().containsValue(value);
    }

    @Override
    public MutableStat.@Nullable StatMod get(final @Nullable Object key) {
        final int n = size;
        if (n == 0) {
            return null;
        }
        if (n == 1) {
            return keyEquals(unmaskNullKey(primary), key) ? (MutableStat.StatMod) singleValue : null;
        }
        if (primary instanceof @Nullable Object[] arr) {
            final int idx = indexOfKey(arr, n, key);
            return idx >= 0 ? (MutableStat.StatMod) arr[idx + 1] : null;
        }
        return asOverflowMap().get(key);
    }

    @Override
    public MutableStat.@Nullable StatMod put(final @Nullable String key, final MutableStat.@Nullable StatMod value) {
        final int n = size;
        if (n == 0) {
            primary = maskNullKey(key);
            singleValue = value;
            size = 1;
            return null;
        }
        if (n == 1) {
            final String existingKey = unmaskNullKey(primary);
            if (keyEquals(existingKey, key)) {
                final MutableStat.StatMod prev = (MutableStat.StatMod) singleValue;
                singleValue = value;
                return prev;
            }
            final @Nullable Object[] arr = new @Nullable Object[4];
            arr[0] = existingKey;
            arr[1] = singleValue;
            arr[2] = key;
            arr[3] = value;
            primary = arr;
            singleValue = null;
            size = 2;
            return null;
        }
        if (primary instanceof @Nullable Object[] arr) {
            final int idx = indexOfKey(arr, n, key);
            if (idx >= 0) {
                final MutableStat.StatMod prev = (MutableStat.StatMod) arr[idx + 1];
                arr[idx + 1] = value;
                return prev;
            }
            if (n < MAX_ARRAY_ENTRIES) {
                final int needed = (n + 1) << 1;
                @Nullable Object[] target = arr;
                if (needed > arr.length) {
                    final int newLen = Math.min(arr.length << 1, MAX_ARRAY_ENTRIES << 1);
                    target = Arrays.copyOf(arr, newLen);
                    primary = target;
                }
                final int pos = n << 1;
                target[pos] = key;
                target[pos + 1] = value;
                size = n + 1;
                return null;
            }
            final LinkedHashMap<@Nullable String, MutableStat.@Nullable StatMod> map = new LinkedHashMap<>(16);
            for (int i = 0, limit = n << 1; i < limit; i += 2) {
                map.put((String) arr[i], (MutableStat.StatMod) arr[i + 1]);
            }
            map.put(key, value);
            primary = map;
            size = map.size();
            return null;
        }
        final LinkedHashMap<@Nullable String, MutableStat.@Nullable StatMod> map = asOverflowMap();
        final MutableStat.StatMod prev = map.put(key, value);
        size = map.size();
        return prev;
    }

    @Override
    public MutableStat.@Nullable StatMod remove(final @Nullable Object key) {
        final int n = size;
        if (n == 0) {
            return null;
        }
        if (n == 1) {
            if (keyEquals(unmaskNullKey(primary), key)) {
                final MutableStat.StatMod prev = (MutableStat.StatMod) singleValue;
                primary = null;
                singleValue = null;
                size = 0;
                return prev;
            }
            return null;
        }
        if (primary instanceof @Nullable Object[] arr) {
            final int idx = indexOfKey(arr, n, key);
            if (idx < 0) {
                return null;
            }
            final MutableStat.StatMod prev = (MutableStat.StatMod) arr[idx + 1];
            removeArrayEntryAt(arr, n, idx);
            return prev;
        }
        final LinkedHashMap<@Nullable String, MutableStat.@Nullable StatMod> map = asOverflowMap();
        final MutableStat.StatMod prev = map.remove(key);
        syncAfterOverflowRemove(map);
        return prev;
    }

    @Override
    public void putAll(final @Nullable Map<? extends String, ? extends MutableStat.StatMod> m) {
        if (m == null || m.isEmpty() || m == this) {
            return;
        }
        if (m instanceof CompactStatModMap compact) {
            compact.copyInto(this);
            return;
        }
        for (final Entry<? extends String, ? extends MutableStat.StatMod> entry : m.entrySet()) {
            put(entry.getKey(), entry.getValue());
        }
    }

    @Override
    public void clear() {
        primary = null;
        singleValue = null;
        size = 0;
    }

    @Override
    public MutableStat.@Nullable StatMod getOrDefault(final @Nullable Object key,
                                                      final MutableStat.@Nullable StatMod defaultValue) {
        return containsKey(key) ? get(key) : defaultValue;
    }

    @Override
    public MutableStat.@Nullable StatMod putIfAbsent(final @Nullable String key,
                                                     final MutableStat.@Nullable StatMod value) {
        return putIfAbsent(key, value, null);
    }

    MutableStat.@Nullable StatMod putIfAbsent(final @Nullable String key,
                                              final MutableStat.@Nullable StatMod value,
                                              final @Nullable CompactStatMapOwner dirtyTarget) {
        final MutableStat.StatMod cur = get(key);
        if (cur != null) {
            return cur;
        }
        final MutableStat.StatMod prev = put(key, value);
        notifyDirty(dirtyTarget);
        return prev;
    }

    MutableStat.@Nullable StatMod remove(final @Nullable Object key,
                                         final @Nullable CompactStatMapOwner dirtyTarget) {
        final int before = size;
        if (before == 0) {
            return null;
        }
        final MutableStat.StatMod prev = remove(key);
        if (size != before) {
            notifyDirty(dirtyTarget);
        }
        return prev;
    }

    @Override
    public boolean remove(final @Nullable Object key, final @Nullable Object value) {
        if (!containsKey(key) || !Objects.equals(get(key), value)) {
            return false;
        }
        remove(key);
        return true;
    }

    @Override
    public boolean replace(final @Nullable String key,
                           final MutableStat.@Nullable StatMod oldValue,
                           final MutableStat.@Nullable StatMod newValue) {
        if (!containsKey(key) || !Objects.equals(get(key), oldValue)) {
            return false;
        }
        put(key, newValue);
        return true;
    }

    @Override
    public MutableStat.@Nullable StatMod replace(final @Nullable String key,
                                                 final MutableStat.@Nullable StatMod value) {
        return replace(key, value, (CompactStatMapOwner) null);
    }

    MutableStat.@Nullable StatMod replace(final @Nullable String key,
                                          final MutableStat.@Nullable StatMod value,
                                          final @Nullable CompactStatMapOwner dirtyTarget) {
        if (!containsKey(key)) {
            return null;
        }
        final MutableStat.StatMod prev = put(key, value);
        notifyDirty(dirtyTarget);
        return prev;
    }

    @Override
    public MutableStat.@Nullable StatMod computeIfAbsent(
                                                         final @Nullable String key,
                                                         final Function<? super String, ? extends MutableStat.StatMod> mappingFunction) {
        return computeIfAbsent(key, mappingFunction, null);
    }

    @SuppressWarnings("NullAway") // 需兼容调用方对 null 键调用 computeIfAbsent 的原版 HashMap 语义
    MutableStat.@Nullable StatMod computeIfAbsent(
                                                  final @Nullable String key,
                                                  final Function<? super String, ? extends MutableStat.StatMod> mappingFunction,
                                                  final @Nullable CompactStatMapOwner dirtyTarget) {
        Objects.requireNonNull(mappingFunction, "mappingFunction");
        final MutableStat.StatMod current = get(key);
        if (current != null) {
            return current;
        }
        final MutableStat.StatMod created = mappingFunction.apply(key);
        if (created != null) {
            put(key, created);
            notifyDirty(dirtyTarget);
        }
        return created;
    }

    @Override
    public MutableStat.@Nullable StatMod computeIfPresent(
                                                          final @Nullable String key,
                                                          final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction) {
        return computeIfPresent(key, remappingFunction, null);
    }

    @SuppressWarnings("NullAway") // 需兼容调用方对 null 键调用 computeIfPresent 的原版 HashMap 语义
    MutableStat.@Nullable StatMod computeIfPresent(
                                                   final @Nullable String key,
                                                   final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction,
                                                   final @Nullable CompactStatMapOwner dirtyTarget) {
        Objects.requireNonNull(remappingFunction, "remappingFunction");
        final MutableStat.StatMod current = get(key);
        if (current == null) {
            return null;
        }
        final MutableStat.StatMod next = remappingFunction.apply(key, current);
        if (next != null) {
            put(key, next);
        } else {
            remove(key);
        }
        notifyDirty(dirtyTarget);
        return next;
    }

    @Override
    public MutableStat.@Nullable StatMod compute(
                                                 final @Nullable String key,
                                                 final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction) {
        return compute(key, remappingFunction, null);
    }

    @SuppressWarnings("NullAway") // 需兼容调用方对 null 键或空当前值调用 compute 的原版 HashMap 语义
    MutableStat.@Nullable StatMod compute(
                                          final @Nullable String key,
                                          final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction,
                                          final @Nullable CompactStatMapOwner dirtyTarget) {
        Objects.requireNonNull(remappingFunction, "remappingFunction");
        final MutableStat.StatMod current = get(key);
        final MutableStat.StatMod next = remappingFunction.apply(key, current);
        if (next == null) {
            if (current != null || containsKey(key)) {
                remove(key);
                notifyDirty(dirtyTarget);
            }
            return null;
        }
        put(key, next);
        notifyDirty(dirtyTarget);
        return next;
    }

    @Override
    public MutableStat.@Nullable StatMod merge(
                                               final @Nullable String key,
                                               final MutableStat.StatMod value,
                                               final BiFunction<? super MutableStat.StatMod, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction) {
        return merge(key, value, remappingFunction, null);
    }

    MutableStat.@Nullable StatMod merge(
                                        final @Nullable String key,
                                        final MutableStat.StatMod value,
                                        final BiFunction<? super MutableStat.StatMod, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction,
                                        final @Nullable CompactStatMapOwner dirtyTarget) {
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(remappingFunction, "remappingFunction");
        final MutableStat.StatMod current = get(key);
        final MutableStat.StatMod next = current == null ? value : remappingFunction.apply(current, value);
        if (next == null) {
            remove(key);
        } else {
            put(key, next);
        }
        notifyDirty(dirtyTarget);
        return next;
    }

    @Override
    public void replaceAll(final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> function) {
        replaceAll(function, null);
    }

    @SuppressWarnings("NullAway") // 需兼容映射内已存 null 键或 null 值的 replaceAll 回调
    void replaceAll(
                    final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> function,
                    final @Nullable CompactStatMapOwner dirtyTarget) {
        Objects.requireNonNull(function, "function");
        final @Nullable Object[] snap = snapshotEntries();
        if (snap.length == 0) {
            return;
        }
        for (int i = 0; i < snap.length; i += 2) {
            final String k = (String) snap[i];
            final MutableStat.StatMod v = (MutableStat.StatMod) snap[i + 1];
            put(k, function.apply(k, v));
        }
        notifyDirty(dirtyTarget);
    }

    boolean clearIfNonEmpty() {
        if (size == 0) {
            return false;
        }
        clear();
        return true;
    }

    private static void notifyDirty(final @Nullable CompactStatMapOwner dirtyTarget) {
        if (dirtyTarget != null) {
            dirtyTarget.ssoptimizer$markDirtyFromMapView();
        }
    }

    public float sumValues() {
        final int n = size;
        if (n == 0) {
            return 0.0F;
        }
        if (n == 1) {
            final MutableStat.StatMod mod = (MutableStat.StatMod) singleValue;
            return mod != null ? mod.value : 0.0F;
        }
        if (primary instanceof Object[] arr) {
            float sum = 0.0F;
            for (int i = 0, limit = n << 1; i < limit; i += 2) {
                final MutableStat.StatMod mod = (MutableStat.StatMod) arr[i + 1];
                if (mod != null) {
                    sum += mod.value;
                }
            }
            return sum;
        }
        float sum = 0.0F;
        for (final MutableStat.StatMod mod : asOverflowMap().values()) {
            if (mod != null) {
                sum += mod.value;
            }
        }
        return sum;
    }

    public float multiplyValues() {
        final int n = size;
        if (n == 0) {
            return 1.0F;
        }
        if (n == 1) {
            final MutableStat.StatMod mod = (MutableStat.StatMod) singleValue;
            return mod != null ? mod.value : 1.0F;
        }
        if (primary instanceof Object[] arr) {
            float mult = 1.0F;
            for (int i = 0, limit = n << 1; i < limit; i += 2) {
                final MutableStat.StatMod mod = (MutableStat.StatMod) arr[i + 1];
                if (mod != null) {
                    mult *= mod.value;
                }
            }
            return mult;
        }
        float mult = 1.0F;
        for (final MutableStat.StatMod mod : asOverflowMap().values()) {
            if (mod != null) {
                mult *= mod.value;
            }
        }
        return mult;
    }

    /**
     * 将当前映射的全部条目按插入顺序写入目标映射；避免经 entrySet 分配中间集合。
     */
    public void copyInto(final CompactStatModMap target) {
        if (target == this || size == 0) {
            return;
        }
        final int n = size;
        if (n == 1) {
            target.put(unmaskNullKey(primary), (MutableStat.StatMod) singleValue);
            return;
        }
        if (primary instanceof @Nullable Object[] arr) {
            for (int i = 0, limit = n << 1; i < limit; i += 2) {
                target.put((String) arr[i], (MutableStat.StatMod) arr[i + 1]);
            }
            return;
        }
        for (final Entry<@Nullable String, MutableStat.@Nullable StatMod> entry : asOverflowMap().entrySet()) {
            target.put(entry.getKey(), entry.getValue());
        }
    }

    /**
     * 保持原版比较 {@code source} 与 {@code value} 位模式的语义。
     */
    public static boolean statModsEqual(final @Nullable CompactStatModMap a, final @Nullable CompactStatModMap b) {
        if (a == b) {
            return true;
        }
        if (a == null || a.isEmpty()) {
            return b == null || b.isEmpty();
        }
        if (b == null || b.isEmpty()) {
            return false;
        }
        final @Nullable Object[] snapA = a.snapshotEntries();
        final @Nullable Object[] snapB = b.snapshotEntries();
        if (snapA.length != snapB.length) {
            return false;
        }
        for (int i = 0; i < snapA.length; i += 2) {
            final String key = (String) snapA[i];
            final MutableStat.StatMod modA = (MutableStat.StatMod) snapA[i + 1];
            final int bIdx = findInSnapshot(snapB, key);
            if (bIdx < 0) {
                return false;
            }
            final MutableStat.StatMod modB = (MutableStat.StatMod) snapB[bIdx + 1];
            if (!statModValuesEqual(modA, modB)) {
                return false;
            }
        }
        return true;
    }

    protected final @Nullable String singleKeyUnsafe() {
        return unmaskNullKey(primary);
    }

    protected final MutableStat.@Nullable StatMod singleValueUnsafe() {
        return (MutableStat.StatMod) singleValue;
    }

    protected @Nullable Object[] snapshotEntries() {
        final int n = size;
        if (n == 0) {
            return EMPTY_ARRAY;
        }
        if (n == 1) {
            return new @Nullable Object[] {unmaskNullKey(primary), singleValue};
        }
        if (primary instanceof @Nullable Object[] arr) {
            return Arrays.copyOf(arr, n << 1);
        }
        final LinkedHashMap<@Nullable String, MutableStat.@Nullable StatMod> map = asOverflowMap();
        final @Nullable Object[] out = new @Nullable Object[map.size() << 1];
        int i = 0;
        for (final Entry<@Nullable String, MutableStat.@Nullable StatMod> entry : map.entrySet()) {
            out[i++] = entry.getKey();
            out[i++] = entry.getValue();
        }
        return out;
    }

    @Override
    @SuppressWarnings("NullAway") // 需兼容映射内已存 null 键或 null 值的 forEach 回调
    public void forEach(final BiConsumer<? super String, ? super MutableStat.StatMod> action) {
        Objects.requireNonNull(action, "action");
        final int n = size;
        if (n == 0) {
            return;
        }
        if (n == 1) {
            action.accept(unmaskNullKey(primary), (MutableStat.StatMod) singleValue);
            return;
        }
        if (primary instanceof @Nullable Object[] arr) {
            for (int i = 0, limit = n << 1; i < limit; i += 2) {
                action.accept((String) arr[i], (MutableStat.StatMod) arr[i + 1]);
            }
            return;
        }
        asOverflowMap().forEach(action);
    }

    @Override
    public Set<String> keySet() {
        return new AbstractSet<>() {

            @Override
            public int size() {
                return CompactStatModMap.this.size;
            }

            @Override
            public boolean contains(final Object o) {
                return CompactStatModMap.this.containsKey(o);
            }

            @Override
            public boolean remove(final Object o) {
                final int before = CompactStatModMap.this.size;
                CompactStatModMap.this.remove(o);
                return CompactStatModMap.this.size != before;
            }

            @Override
            public void clear() {
                CompactStatModMap.this.clear();
            }

            @Override
            public Iterator<String> iterator() {
                return new KeyIterator();
            }

        };
    }

    @Override
    public Collection<MutableStat.StatMod> values() {
        return new AbstractCollection<>() {

            @Override
            public int size() {
                return CompactStatModMap.this.size;
            }

            @Override
            public boolean contains(final Object o) {
                return CompactStatModMap.this.containsValue(o);
            }

            @Override
            public void clear() {
                CompactStatModMap.this.clear();
            }

            @Override
            public Iterator<MutableStat.StatMod> iterator() {
                return new ValueIterator();
            }

        };
    }

    @Override
    public Set<Entry<String, MutableStat.StatMod>> entrySet() {
        return new AbstractSet<>() {

            @Override
            public int size() {
                return CompactStatModMap.this.size;
            }

            @Override
            public boolean contains(final Object o) {
                if (!(o instanceof Entry<?, ?> entry)) {
                    return false;
                }
                final Object k = entry.getKey();
                if (!CompactStatModMap.this.containsKey(k)) {
                    return false;
                }
                return Objects.equals(CompactStatModMap.this.get(k), entry.getValue());
            }

            @Override
            public boolean remove(final Object o) {
                if (!(o instanceof Entry<?, ?> entry)) {
                    return false;
                }
                final Object k = entry.getKey();
                if (!CompactStatModMap.this.containsKey(k)) {
                    return false;
                }
                if (!Objects.equals(CompactStatModMap.this.get(k), entry.getValue())) {
                    return false;
                }
                CompactStatModMap.this.remove(k);
                return true;
            }

            @Override
            public void clear() {
                CompactStatModMap.this.clear();
            }

            @Override
            public Iterator<Entry<String, MutableStat.StatMod>> iterator() {
                return new EntryIterator();
            }

        };
    }

    @Override
    public boolean equals(final @Nullable Object obj) {
        if (obj == this) {
            return true;
        }
        if (!(obj instanceof Map<?, ?> other) || other.size() != size) {
            return false;
        }
        final int n = size;
        if (n == 0) {
            return true;
        }
        if (n == 1) {
            final String k = unmaskNullKey(primary);
            final Object v = singleValue;
            if (v == null) {
                return other.get(k) == null && other.containsKey(k);
            }
            return v.equals(other.get(k));
        }
        if (primary instanceof Object[] arr) {
            for (int i = 0, limit = n << 1; i < limit; i += 2) {
                final Object k = arr[i];
                final Object v = arr[i + 1];
                if (v == null) {
                    if (!(other.get(k) == null && other.containsKey(k))) {
                        return false;
                    }
                } else if (!v.equals(other.get(k))) {
                    return false;
                }
            }
            return true;
        }
        return asOverflowMap().equals(other);
    }

    @Override
    public int hashCode() {
        final int n = size;
        if (n == 0) {
            return 0;
        }
        if (n == 1) {
            final String k = unmaskNullKey(primary);
            return Objects.hashCode(k) ^ Objects.hashCode(singleValue);
        }
        if (primary instanceof Object[] arr) {
            int h = 0;
            for (int i = 0, limit = n << 1; i < limit; i += 2) {
                h += Objects.hashCode(arr[i]) ^ Objects.hashCode(arr[i + 1]);
            }
            return h;
        }
        return asOverflowMap().hashCode();
    }

    @Override
    public String toString() {
        final int n = size;
        if (n == 0) {
            return "{}";
        }
        if (n == 1) {
            return "{" + unmaskNullKey(primary) + "=" + singleValue + "}";
        }
        if (primary instanceof Object[] arr) {
            final StringBuilder sb = new StringBuilder().append('{');
            for (int i = 0, limit = n << 1; i < limit; i += 2) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(arr[i]).append('=').append(arr[i + 1]);
            }
            return sb.append('}').toString();
        }
        return asOverflowMap().toString();
    }

    private void removeArrayEntryAt(final @Nullable Object[] arr, final int n, final int idx) {
        final int newSize = n - 1;
        final int tail = (newSize << 1) - idx;
        if (tail > 0) {
            System.arraycopy(arr, idx + 2, arr, idx, tail);
        }
        final int lastPos = newSize << 1;
        arr[lastPos] = null;
        arr[lastPos + 1] = null;
        size = newSize;
        if (newSize == 1) {
            primary = maskNullKey((String) arr[0]);
            singleValue = arr[1];
        }
    }

    private void removeBySlotIndex(final int entryIndex) {
        final int n = size;
        if (n == 1) {
            primary = null;
            singleValue = null;
            size = 0;
            return;
        }
        if (primary instanceof @Nullable Object[] arr) {
            removeArrayEntryAt(arr, n, entryIndex << 1);
        }
    }

    private @Nullable String keyAt(final int entryIndex) {
        if (size == 1) {
            return unmaskNullKey(primary);
        }
        return primary instanceof @Nullable Object[] arr ? (String) arr[entryIndex << 1] : null;
    }

    private MutableStat.@Nullable StatMod valueAt(final int entryIndex) {
        if (size == 1) {
            return (MutableStat.StatMod) singleValue;
        }
        return primary instanceof @Nullable Object[] arr ? (MutableStat.StatMod) arr[(entryIndex << 1) + 1] : null;
    }

    private void syncAfterOverflowRemove(final LinkedHashMap<@Nullable String, MutableStat.@Nullable StatMod> map) {
        final int n = map.size();
        size = n;
        if (n == 0) {
            primary = null;
            singleValue = null;
        } else if (n == 1) {
            final Entry<@Nullable String, MutableStat.@Nullable StatMod> only = map.entrySet().iterator().next();
            primary = maskNullKey(only.getKey());
            singleValue = only.getValue();
        }
    }

    @SuppressWarnings("unchecked")
    private LinkedHashMap<@Nullable String, MutableStat.@Nullable StatMod> asOverflowMap() {
        if (primary == null) {
            throw new IllegalStateException("Overflow map expected when size > 1");
        }
        return (LinkedHashMap<@Nullable String, MutableStat.@Nullable StatMod>) primary;
    }

    private static final @Nullable Object[] EMPTY_ARRAY = new @Nullable Object[0];

    private static Object maskNullKey(final @Nullable String key) {
        return key == null ? NULL_KEY : key;
    }

    private static @Nullable String unmaskNullKey(final @Nullable Object masked) {
        return masked == NULL_KEY ? null : (String) masked;
    }

    private static boolean keyEquals(final @Nullable String existing, final @Nullable Object target) {
        return existing == target || (existing != null && existing.equals(target));
    }

    private static int indexOfKey(final @Nullable Object[] arr, final int count, final @Nullable Object key) {
        for (int i = 0, limit = count << 1; i < limit; i += 2) {
            if (keyEquals((String) arr[i], key)) {
                return i;
            }
        }
        return -1;
    }

    private static int findInSnapshot(final @Nullable Object[] snap, final @Nullable String key) {
        for (int i = 0; i < snap.length; i += 2) {
            if (keyEquals((String) snap[i], key)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean statModValuesEqual(final MutableStat.@Nullable StatMod a, final MutableStat.@Nullable StatMod b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return Objects.equals(a.source, b.source)
                && Float.floatToIntBits(a.value) == Float.floatToIntBits(b.value);
    }

    private abstract class BaseIterator<T extends @Nullable Object> implements Iterator<T> {

        private @Nullable LinkedHashMap<@Nullable String, MutableStat.@Nullable StatMod>   overflowMap;
        private @Nullable Iterator<Entry<@Nullable String, MutableStat.@Nullable StatMod>> overflowIterator;

        private int cursor;
        private int lastReturned = -1;

        BaseIterator() {
            if (size > 1 && !(primary instanceof Object[])) {
                final LinkedHashMap<@Nullable String, MutableStat.@Nullable StatMod> map = asOverflowMap();
                this.overflowMap = map;
                this.overflowIterator = map.entrySet().iterator();
            } else {
                this.overflowMap = null;
                this.overflowIterator = null;
            }
        }

        @Override
        public boolean hasNext() {
            if (overflowIterator != null) {
                return overflowIterator.hasNext();
            }
            return cursor < size;
        }

        @Override
        public T next() {
            if (overflowIterator != null) {
                return fromOverflowEntry(overflowIterator.next());
            }
            if (cursor >= size) {
                throw new NoSuchElementException();
            }
            lastReturned = cursor++;
            return fromInlineIndex(lastReturned);
        }

        @Override
        public void remove() {
            if (overflowIterator != null) {
                overflowIterator.remove();
                final boolean hadMore = overflowIterator.hasNext();
                final LinkedHashMap<@Nullable String, MutableStat.@Nullable StatMod> map = overflowMap;
                if (map != null) {
                    if (primary == map) {
                        syncAfterOverflowRemove(map);
                    } else {
                        size = map.size();
                    }
                }
                if (size <= 1) {
                    overflowIterator = null;
                    overflowMap = null;
                    cursor = hadMore ? 0 : size;
                    lastReturned = -1;
                }
                return;
            }
            if (lastReturned < 0) {
                throw new IllegalStateException();
            }
            removeBySlotIndex(lastReturned);
            cursor = lastReturned;
            lastReturned = -1;
        }

        protected abstract T fromInlineIndex(int index);

        protected abstract T fromOverflowEntry(Entry<@Nullable String, MutableStat.@Nullable StatMod> entry);

    }

    private final class KeyIterator extends BaseIterator<String> {

        @Override
        @SuppressWarnings("NullAway") // 需兼容映射内已存 null 键的迭代器返回
        protected String fromInlineIndex(final int index) {
            return keyAt(index);
        }

        @Override
        @SuppressWarnings("NullAway") // 需兼容映射内已存 null 键的迭代器返回
        protected String fromOverflowEntry(final Entry<@Nullable String, MutableStat.@Nullable StatMod> entry) {
            return entry.getKey();
        }

    }

    private final class ValueIterator extends BaseIterator<MutableStat.StatMod> {

        @Override
        @SuppressWarnings("NullAway") // 需兼容映射内已存 null 值的迭代器返回
        protected MutableStat.StatMod fromInlineIndex(final int index) {
            return valueAt(index);
        }

        @Override
        @SuppressWarnings("NullAway") // 需兼容映射内已存 null 值的迭代器返回
        protected MutableStat.StatMod fromOverflowEntry(final Entry<@Nullable String, MutableStat.@Nullable StatMod> entry) {
            return entry.getValue();
        }

    }

    private final class EntryIterator extends BaseIterator<Entry<String, MutableStat.StatMod>> {

        @Override
        protected Entry<String, MutableStat.StatMod> fromInlineIndex(final int index) {
            final String k = keyAt(index);
            return new Entry<>() {

                @Override
                @SuppressWarnings("NullAway") // 需兼容映射内已存 null 键的 Entry.getKey
                public String getKey() {
                    return k;
                }

                @Override
                @SuppressWarnings("NullAway") // 需兼容映射内已存 null 值的 Entry.getValue
                public MutableStat.StatMod getValue() {
                    return CompactStatModMap.this.get(k);
                }

                @Override
                @SuppressWarnings("NullAway") // 需兼容映射内已存 null 值的 Entry.setValue
                public MutableStat.StatMod setValue(final MutableStat.@Nullable StatMod value) {
                    return CompactStatModMap.this.put(k, value);
                }

                @Override
                public boolean equals(final @Nullable Object o) {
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
        @SuppressWarnings({"unchecked", "rawtypes"})
        protected Entry<String, MutableStat.StatMod> fromOverflowEntry(final Entry<@Nullable String, MutableStat.@Nullable StatMod> entry) {
            return (Entry) entry;
        }

    }

}
