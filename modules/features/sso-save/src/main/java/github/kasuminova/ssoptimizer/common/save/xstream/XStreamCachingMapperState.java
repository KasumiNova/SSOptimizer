package github.kasuminova.ssoptimizer.common.save.xstream;

import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import org.jspecify.annotations.Nullable;

public final class XStreamCachingMapperState {

    public static final int INITIAL_CLASS_CACHE = 128;

    private volatile Reference2ObjectOpenHashMap<Class<?>, String> serializedClassCache = new Reference2ObjectOpenHashMap<>(INITIAL_CLASS_CACHE,
            0.5f);

    private volatile @Nullable String nullSerializedClass;

    private volatile boolean nullSerializedResolved;

    public boolean isNullSerializedResolved() {
        return this.nullSerializedResolved;
    }

    public @Nullable String getNullSerializedClass() {
        return this.nullSerializedClass;
    }

    public void setNullSerializedClass(final @Nullable String resolved) {
        this.nullSerializedClass = resolved;
        this.nullSerializedResolved = true;
    }

    public @Nullable String getCached(final Class<?> type) {
        final Reference2ObjectOpenHashMap<Class<?>, String> snapshot = this.serializedClassCache;
        return snapshot != null ? snapshot.get(type) : null;
    }

    public synchronized void putCached(final Class<?> type, final String resolved) {
        final Reference2ObjectOpenHashMap<Class<?>, String> snapshot = this.serializedClassCache;
        final Reference2ObjectOpenHashMap<Class<?>, String> updated = snapshot == null
                ? new Reference2ObjectOpenHashMap<>(INITIAL_CLASS_CACHE, 0.5f)
                : snapshot.clone();
        updated.put(type, resolved);
        this.serializedClassCache = updated;
    }

    public synchronized void clear() {
        this.serializedClassCache = new Reference2ObjectOpenHashMap<>(INITIAL_CLASS_CACHE, 0.5f);
        this.nullSerializedResolved = false;
        this.nullSerializedClass = null;
    }

}
