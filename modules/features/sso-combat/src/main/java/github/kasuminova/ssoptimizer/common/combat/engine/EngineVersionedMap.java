package github.kasuminova.ssoptimizer.common.combat.engine;

import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;

public final class EngineVersionedMap<K, V> extends HashMap<K, V> {

    private int version;

    public EngineVersionedMap() {
        super();
    }

    public EngineVersionedMap(final Map<? extends K, ? extends V> source) {
        super(source);
    }

    public int version() {
        return this.version;
    }

    @Override
    public @Nullable V put(final K key, final V value) {
        this.version++;
        return super.put(key, value);
    }

    @Override
    public void putAll(final Map<? extends K, ? extends V> m) {
        if (!m.isEmpty()) {
            this.version++;
        }
        super.putAll(m);
    }

    @Override
    public @Nullable V putIfAbsent(final K key, final V value) {
        final int prevSize = size();
        final V prev = super.putIfAbsent(key, value);
        if (size() != prevSize || prev == null) {
            this.version++;
        }
        return prev;
    }

    @Override
    public @Nullable V remove(final @Nullable Object key) {
        final int prevSize = size();
        final V prev = super.remove(key);
        if (size() != prevSize) {
            this.version++;
        }
        return prev;
    }

    @Override
    public boolean remove(final @Nullable Object key, final @Nullable Object value) {
        final boolean removed = super.remove(key, value);
        if (removed) {
            this.version++;
        }
        return removed;
    }

    @Override
    public void clear() {
        if (!isEmpty()) {
            this.version++;
        }
        super.clear();
    }

    @Override
    public @Nullable V replace(final K key, final V value) {
        final boolean existed = containsKey(key);
        final V prev = super.replace(key, value);
        if (existed) {
            this.version++;
        }
        return prev;
    }

    @Override
    public boolean replace(final K key, final @Nullable V oldValue, final V newValue) {
        final boolean replaced = super.replace(key, oldValue, newValue);
        if (replaced) {
            this.version++;
        }
        return replaced;
    }

    @Override
    public void replaceAll(final BiFunction<? super K, ? super V, ? extends V> function) {
        if (!isEmpty()) {
            this.version++;
        }
        super.replaceAll(function);
    }

    @Override
    public V computeIfAbsent(final K key, final Function<? super K, ? extends V> mappingFunction) {
        this.version++;
        return super.computeIfAbsent(key, mappingFunction);
    }

    @Override
    public @Nullable V computeIfPresent(final K key, final BiFunction<? super K, ? super V, ? extends V> remappingFunction) {
        this.version++;
        return super.computeIfPresent(key, remappingFunction);
    }

    @Override
    public @Nullable V compute(final K key, final BiFunction<? super K, ? super V, ? extends V> remappingFunction) {
        this.version++;
        return super.compute(key, remappingFunction);
    }

    @Override
    public @Nullable V merge(final K key, final V value, final BiFunction<? super V, ? super V, ? extends V> remappingFunction) {
        this.version++;
        return super.merge(key, value, remappingFunction);
    }

}
