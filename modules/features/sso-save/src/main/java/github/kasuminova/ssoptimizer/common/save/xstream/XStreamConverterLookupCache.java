package github.kasuminova.ssoptimizer.common.save.xstream;

import com.thoughtworks.xstream.converters.Converter;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import org.jspecify.annotations.Nullable;

/**
 * 转换器注册表变化或 XStream 主缓存清空时必须同步清空此缓存。
 */
public final class XStreamConverterLookupCache {

    private static final int INITIAL_CAPACITY = 64;

    private volatile Reference2ObjectOpenHashMap<Class<?>, Converter> snapshot = newSnapshot(INITIAL_CAPACITY);

    private volatile int version;

    public @Nullable Converter lookup(final @Nullable Class<?> type) {
        if (type == null) {
            return null;
        }
        return snapshot.get(type);
    }

    public int version() {
        return version;
    }

    public synchronized void remember(final @Nullable Class<?> type, final @Nullable Converter converter) {
        if (type == null || converter == null) {
            return;
        }
        final Reference2ObjectOpenHashMap<Class<?>, Converter> current = snapshot;
        if (current.get(type) == converter) {
            return;
        }
        final Reference2ObjectOpenHashMap<Class<?>, Converter> updated = current.clone();
        updated.put(type, converter);
        snapshot = updated;
    }

    public synchronized void clear() {
        snapshot = newSnapshot(INITIAL_CAPACITY);
        version++;
    }

    private static Reference2ObjectOpenHashMap<Class<?>, Converter> newSnapshot(final int capacity) {
        return new Reference2ObjectOpenHashMap<>(capacity, 0.5f);
    }

}
