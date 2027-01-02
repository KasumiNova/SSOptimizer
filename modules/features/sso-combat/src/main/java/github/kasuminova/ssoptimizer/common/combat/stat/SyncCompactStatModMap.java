package github.kasuminova.ssoptimizer.common.combat.stat;

import com.fs.starfarer.api.combat.MutableStat;
import org.jspecify.annotations.Nullable;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * 面向 {@code StatBonus} 的线程安全紧凑映射，不增加额外实例字段（与 {@link CompactStatModMap} 同为 24B）。
 * 单操作在实例锁上同步，重算路径直接持锁聚合而不分配快照容器，集合视图返回独立快照避免并发迭代冲突。
 */
public final class SyncCompactStatModMap extends CompactStatModMap {

    public SyncCompactStatModMap() {
    }

    @Override
    public synchronized int size() {
        return super.size();
    }

    @Override
    public synchronized boolean isEmpty() {
        return super.isEmpty();
    }

    @Override
    public synchronized boolean containsKey(final @Nullable Object key) {
        return super.containsKey(key);
    }

    @Override
    public synchronized boolean containsValue(final @Nullable Object value) {
        return super.containsValue(value);
    }

    @Override
    public synchronized MutableStat.@Nullable StatMod get(final @Nullable Object key) {
        return super.get(key);
    }

    @Override
    public synchronized MutableStat.@Nullable StatMod put(final @Nullable String key,
                                                          final MutableStat.@Nullable StatMod value) {
        return super.put(key, value);
    }

    @Override
    public synchronized MutableStat.@Nullable StatMod remove(final @Nullable Object key) {
        return super.remove(key);
    }

    @Override
    public void putAll(final @Nullable Map<? extends String, ? extends MutableStat.StatMod> m) {
        if (m == null || m == this) {
            return;
        }
        // 在锁外先提取源条目快照，避免双向 putAll 时产生死锁。
        final @Nullable Object[] entries;
        if (m instanceof CompactStatModMap compact) {
            entries = compact.snapshotEntries();
        } else {
            final ArrayList<@Nullable Object> list = new ArrayList<>(m.size() * 2);
            for (final Entry<? extends String, ? extends MutableStat.StatMod> e : m.entrySet()) {
                list.add(e.getKey());
                list.add(e.getValue());
            }
            entries = list.toArray();
        }
        if (entries.length == 0) {
            return;
        }
        synchronized (this) {
            for (int i = 0; i < entries.length; i += 2) {
                super.put((String) entries[i], (MutableStat.StatMod) entries[i + 1]);
            }
        }
    }

    @Override
    public synchronized void clear() {
        super.clear();
    }

    @Override
    public synchronized MutableStat.@Nullable StatMod getOrDefault(final @Nullable Object key,
                                                                   final MutableStat.@Nullable StatMod defaultValue) {
        return super.getOrDefault(key, defaultValue);
    }

    @Override
    public synchronized MutableStat.@Nullable StatMod putIfAbsent(final @Nullable String key,
                                                                  final MutableStat.@Nullable StatMod value) {
        return super.putIfAbsent(key, value);
    }

    @Override
    synchronized MutableStat.@Nullable StatMod putIfAbsent(final @Nullable String key,
                                                           final MutableStat.@Nullable StatMod value,
                                                           final @Nullable CompactStatMapOwner dirtyTarget) {
        return super.putIfAbsent(key, value, dirtyTarget);
    }

    @Override
    synchronized MutableStat.@Nullable StatMod remove(final @Nullable Object key,
                                                      final @Nullable CompactStatMapOwner dirtyTarget) {
        return super.remove(key, dirtyTarget);
    }

    @Override
    public synchronized boolean remove(final @Nullable Object key, final @Nullable Object value) {
        return super.remove(key, value);
    }

    @Override
    public synchronized boolean replace(final @Nullable String key,
                                        final MutableStat.@Nullable StatMod oldValue,
                                        final MutableStat.@Nullable StatMod newValue) {
        return super.replace(key, oldValue, newValue);
    }

    @Override
    public synchronized MutableStat.@Nullable StatMod replace(final @Nullable String key,
                                                              final MutableStat.@Nullable StatMod value) {
        return super.replace(key, value);
    }

    @Override
    synchronized MutableStat.@Nullable StatMod replace(final @Nullable String key,
                                                       final MutableStat.@Nullable StatMod value,
                                                       final @Nullable CompactStatMapOwner dirtyTarget) {
        return super.replace(key, value, dirtyTarget);
    }

    @Override
    public synchronized MutableStat.@Nullable StatMod computeIfAbsent(
                                                                      final @Nullable String key,
                                                                      final Function<? super String, ? extends MutableStat.StatMod> mappingFunction) {
        return super.computeIfAbsent(key, mappingFunction);
    }

    @Override
    synchronized MutableStat.@Nullable StatMod computeIfAbsent(
                                                               final @Nullable String key,
                                                               final Function<? super String, ? extends MutableStat.StatMod> mappingFunction,
                                                               final @Nullable CompactStatMapOwner dirtyTarget) {
        return super.computeIfAbsent(key, mappingFunction, dirtyTarget);
    }

    @Override
    public synchronized MutableStat.@Nullable StatMod computeIfPresent(
                                                                       final @Nullable String key,
                                                                       final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction) {
        return super.computeIfPresent(key, remappingFunction);
    }

    @Override
    synchronized MutableStat.@Nullable StatMod computeIfPresent(
                                                                final @Nullable String key,
                                                                final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction,
                                                                final @Nullable CompactStatMapOwner dirtyTarget) {
        return super.computeIfPresent(key, remappingFunction, dirtyTarget);
    }

    @Override
    public synchronized MutableStat.@Nullable StatMod compute(
                                                              final @Nullable String key,
                                                              final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction) {
        return super.compute(key, remappingFunction);
    }

    @Override
    synchronized MutableStat.@Nullable StatMod compute(
                                                       final @Nullable String key,
                                                       final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction,
                                                       final @Nullable CompactStatMapOwner dirtyTarget) {
        return super.compute(key, remappingFunction, dirtyTarget);
    }

    @Override
    public synchronized MutableStat.@Nullable StatMod merge(
                                                            final @Nullable String key,
                                                            final MutableStat.StatMod value,
                                                            final BiFunction<? super MutableStat.StatMod, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction) {
        return super.merge(key, value, remappingFunction);
    }

    @Override
    synchronized MutableStat.@Nullable StatMod merge(
                                                     final @Nullable String key,
                                                     final MutableStat.StatMod value,
                                                     final BiFunction<? super MutableStat.StatMod, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> remappingFunction,
                                                     final @Nullable CompactStatMapOwner dirtyTarget) {
        return super.merge(key, value, remappingFunction, dirtyTarget);
    }

    @Override
    public synchronized void replaceAll(final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> function) {
        super.replaceAll(function);
    }

    @Override
    synchronized void replaceAll(final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> function,
                                 final @Nullable CompactStatMapOwner dirtyTarget) {
        super.replaceAll(function, dirtyTarget);
    }

    @Override
    synchronized boolean clearIfNonEmpty() {
        return super.clearIfNonEmpty();
    }

    @Override
    public synchronized float sumValues() {
        return super.sumValues();
    }

    @Override
    public synchronized float multiplyValues() {
        return super.multiplyValues();
    }

    @Override
    public void copyInto(final CompactStatModMap target) {
        if (target == this) {
            return;
        }
        // 单元素快路径零分配提取，多元素先拍快照再写目标，避免持有双锁。
        final @Nullable String singleKey;
        final MutableStat.@Nullable StatMod singleVal;
        final @Nullable Object @Nullable [] snap;
        synchronized (this) {
            final int n = super.size();
            if (n == 0) {
                return;
            }
            if (n == 1) {
                singleKey = singleKeyUnsafe();
                singleVal = singleValueUnsafe();
                snap = null;
            } else {
                singleKey = null;
                singleVal = null;
                snap = super.snapshotEntries();
            }
        }
        if (snap == null) {
            target.put(singleKey, singleVal);
            return;
        }
        if (target instanceof SyncCompactStatModMap syncTarget) {
            synchronized (syncTarget) {
                for (int i = 0; i < snap.length; i += 2) {
                    syncTarget.putInternal((String) snap[i], (MutableStat.StatMod) snap[i + 1]);
                }
            }
        } else {
            for (int i = 0; i < snap.length; i += 2) {
                target.put((String) snap[i], (MutableStat.StatMod) snap[i + 1]);
            }
        }
    }

    private void putInternal(final @Nullable String key, final MutableStat.@Nullable StatMod value) {
        super.put(key, value);
    }

    @Override
    protected synchronized @Nullable Object[] snapshotEntries() {
        return super.snapshotEntries();
    }

    @Override
    @SuppressWarnings("NullAway") // 需兼容映射内已存 null 键或 null 值的 forEach 回调
    public void forEach(final BiConsumer<? super String, ? super MutableStat.StatMod> action) {
        final @Nullable Object[] snap = snapshotEntries();
        for (int i = 0; i < snap.length; i += 2) {
            action.accept((String) snap[i], (MutableStat.StatMod) snap[i + 1]);
        }
    }

    @Override
    @SuppressWarnings("NullAway") // 需兼容映射内已存 null 键的 keySet 快照
    public Set<String> keySet() {
        final @Nullable Object[] snap = snapshotEntries();
        final Set<String> keys = new LinkedHashSet<>(Math.max(4, snap.length));
        for (int i = 0; i < snap.length; i += 2) {
            keys.add((String) snap[i]);
        }
        return keys;
    }

    @Override
    @SuppressWarnings("NullAway") // 需兼容映射内已存 null 值的 values 快照
    public Collection<MutableStat.StatMod> values() {
        final @Nullable Object[] snap = snapshotEntries();
        final ArrayList<MutableStat.StatMod> vals = new ArrayList<>(snap.length >> 1);
        for (int i = 0; i < snap.length; i += 2) {
            vals.add((MutableStat.StatMod) snap[i + 1]);
        }
        return vals;
    }

    @Override
    @SuppressWarnings("NullAway") // 需兼容映射内已存 null 键或 null 值的 entrySet 快照
    public Set<Entry<String, MutableStat.StatMod>> entrySet() {
        final @Nullable Object[] snap = snapshotEntries();
        final Set<Entry<String, MutableStat.StatMod>> entries = new LinkedHashSet<>(Math.max(4, snap.length));
        for (int i = 0; i < snap.length; i += 2) {
            entries.add(new AbstractMap.SimpleImmutableEntry<>(
                    (String) snap[i], (MutableStat.StatMod) snap[i + 1]));
        }
        return entries;
    }

    @Override
    public boolean equals(final @Nullable Object obj) {
        if (obj == this) {
            return true;
        }
        if (!(obj instanceof Map<?, ?> other)) {
            return false;
        }
        final @Nullable Object[] snap = snapshotEntries();
        if (other.size() != (snap.length >> 1)) {
            return false;
        }
        for (int i = 0; i < snap.length; i += 2) {
            final Object k = snap[i];
            final Object v = snap[i + 1];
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

    @Override
    public synchronized int hashCode() {
        return super.hashCode();
    }

    @Override
    public synchronized String toString() {
        return super.toString();
    }

}
