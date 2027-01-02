package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import com.fs.graphics.TextureObject;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * TextureManager 自身调用 internal* 方法绕过回调以保持懒加载；外部按键读取时按需上传，外部替换或移除条目时通知解绑托管状态。
 * 全表视图（values/entrySet/forEach）不触发强制上传，避免诊断遍历把未使用的延迟贴图批量上传到显存。
 */
public final class ResidencyAwareTextureMap extends HashMap<String, TextureObject> {

    private final Consumer<TextureObject> onExternalRead;
    private final Consumer<TextureObject> onExternalReplace;

    public ResidencyAwareTextureMap(final Consumer<TextureObject> onExternalRead,
                                    final Consumer<TextureObject> onExternalReplace) {
        this.onExternalRead = Objects.requireNonNull(onExternalRead, "onExternalRead");
        this.onExternalReplace = Objects.requireNonNull(onExternalReplace, "onExternalReplace");
    }

    public static ResidencyAwareTextureMap wrap(final @Nullable Map<String, TextureObject> existing,
                                                final Consumer<TextureObject> onExternalRead,
                                                final Consumer<TextureObject> onExternalReplace) {
        if (existing instanceof ResidencyAwareTextureMap alreadyWrapped) {
            return alreadyWrapped;
        }
        final ResidencyAwareTextureMap map = new ResidencyAwareTextureMap(onExternalRead, onExternalReplace);
        if (existing != null && !existing.isEmpty()) {
            for (final Map.Entry<String, TextureObject> entry : existing.entrySet()) {
                map.internalPutValue(entry.getKey(), entry.getValue());
            }
        }
        return map;
    }

    public static @Nullable TextureObject internalGet(final Map<String, TextureObject> map, final Object key) {
        if (map instanceof ResidencyAwareTextureMap aware) {
            return aware.internalGetValue(key);
        }
        return map.get(key);
    }

    public static @Nullable TextureObject internalPut(final Map<String, TextureObject> map,
                                                      final String key,
                                                      final TextureObject value) {
        if (map instanceof ResidencyAwareTextureMap aware) {
            return aware.internalPutValue(key, value);
        }
        return map.put(key, value);
    }

    public static @Nullable TextureObject internalRemove(final Map<String, TextureObject> map, final Object key) {
        if (map instanceof ResidencyAwareTextureMap aware) {
            return aware.internalRemoveValue(key);
        }
        return map.remove(key);
    }

    public static void internalClear(final Map<String, TextureObject> map) {
        if (map instanceof ResidencyAwareTextureMap aware) {
            aware.internalClearValues();
            return;
        }
        map.clear();
    }

    public @Nullable TextureObject internalGetValue(final Object key) {
        return super.get(key);
    }

    public @Nullable TextureObject internalPutValue(final String key, final TextureObject value) {
        return super.put(key, value);
    }

    public @Nullable TextureObject internalRemoveValue(final Object key) {
        return super.remove(key);
    }

    public void internalClearValues() {
        super.clear();
    }

    @Override
    public @Nullable TextureObject get(final Object key) {
        final TextureObject value = super.get(key);
        if (value != null) {
            onExternalRead.accept(value);
        }
        return value;
    }

    @Override
    public @Nullable TextureObject getOrDefault(final Object key, final @Nullable TextureObject defaultValue) {
        final TextureObject value = super.get(key);
        if (value != null) {
            onExternalRead.accept(value);
            return value;
        }
        return super.containsKey(key) ? null : defaultValue;
    }

    @Override
    public @Nullable TextureObject put(final String key, final TextureObject value) {
        final TextureObject previous = super.put(key, value);
        notifyReplaced(previous, value);
        return previous;
    }

    @Override
    public void putAll(final Map<? extends String, ? extends TextureObject> m) {
        for (final Map.Entry<? extends String, ? extends TextureObject> entry : m.entrySet()) {
            put(entry.getKey(), entry.getValue());
        }
    }

    @Override
    public @Nullable TextureObject putIfAbsent(final String key, final TextureObject value) {
        final TextureObject existing = super.get(key);
        if (existing != null) {
            onExternalRead.accept(existing);
            return existing;
        }
        return super.putIfAbsent(key, value);
    }

    @Override
    public @Nullable TextureObject remove(final Object key) {
        final TextureObject removed = super.remove(key);
        notifyReplaced(removed, null);
        return removed;
    }

    @Override
    public boolean remove(final Object key, final Object value) {
        final boolean removed = super.remove(key, value);
        if (removed && value instanceof TextureObject texture) {
            notifyReplaced(texture, null);
        }
        return removed;
    }

    @Override
    public void clear() {
        if (!super.isEmpty()) {
            for (final TextureObject existing : super.values()) {
                notifyReplaced(existing, null);
            }
        }
        super.clear();
    }

    @Override
    public @Nullable TextureObject replace(final String key, final TextureObject value) {
        final TextureObject previous = super.replace(key, value);
        notifyReplaced(previous, value);
        return previous;
    }

    @Override
    public boolean replace(final String key, final TextureObject oldValue, final TextureObject newValue) {
        final boolean replaced = super.replace(key, oldValue, newValue);
        if (replaced) {
            notifyReplaced(oldValue, newValue);
        }
        return replaced;
    }

    @Override
    public void replaceAll(final BiFunction<? super String, ? super TextureObject, ? extends TextureObject> function) {
        for (final Map.Entry<String, TextureObject> entry : super.entrySet()) {
            final TextureObject previous = entry.getValue();
            final TextureObject updated = function.apply(entry.getKey(), previous);
            entry.setValue(updated);
            notifyReplaced(previous, updated);
        }
    }

    @Override
    public TextureObject computeIfAbsent(final String key,
                                         final Function<? super String, ? extends TextureObject> mappingFunction) {
        final TextureObject existing = super.get(key);
        if (existing != null) {
            onExternalRead.accept(existing);
            return existing;
        }
        return super.computeIfAbsent(key, mappingFunction);
    }

    @Override
    public @Nullable TextureObject computeIfPresent(final String key,
                                                    final BiFunction<? super String, ? super TextureObject, ? extends @Nullable TextureObject> remappingFunction) {
        final TextureObject previous = super.get(key);
        final TextureObject updated = super.computeIfPresent(key, remappingFunction);
        notifyReplaced(previous, updated);
        return updated;
    }

    @Override
    public @Nullable TextureObject compute(final String key,
                                           final BiFunction<? super String, ? super @Nullable TextureObject, ? extends @Nullable TextureObject> remappingFunction) {
        final TextureObject previous = super.get(key);
        final TextureObject updated = super.compute(key, remappingFunction);
        notifyReplaced(previous, updated);
        return updated;
    }

    @Override
    public @Nullable TextureObject merge(final String key,
                                         final TextureObject value,
                                         final BiFunction<? super TextureObject, ? super TextureObject, ? extends @Nullable TextureObject> remappingFunction) {
        final TextureObject previous = super.get(key);
        final TextureObject updated = super.merge(key, value, remappingFunction);
        notifyReplaced(previous, updated);
        return updated;
    }

    private void notifyReplaced(final @Nullable TextureObject previous, final @Nullable TextureObject current) {
        if (previous != null && previous != current) {
            onExternalReplace.accept(previous);
        }
    }

}
