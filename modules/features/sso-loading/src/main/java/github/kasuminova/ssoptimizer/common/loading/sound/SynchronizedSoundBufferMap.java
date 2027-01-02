package github.kasuminova.ssoptimizer.common.loading.sound;

import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

/**
 * 保持 {@link HashMap} 继承关系的线程安全音效缓冲区映射，避免多线程并发加载音频时破坏原版 {@code soundBufferMap}。
 */
public final class SynchronizedSoundBufferMap extends HashMap<String, Integer> {

    private final Object lock;

    public SynchronizedSoundBufferMap(final @Nullable Map<String, Integer> initialEntries, final Object lock) {
        super(initialEntries != null ? Math.max(16, initialEntries.size() * 2) : 64);
        this.lock = lock;
        if (initialEntries != null && !initialEntries.isEmpty()) {
            super.putAll(initialEntries);
        }
    }

    @Override
    public @Nullable Integer get(final Object key) {
        synchronized (lock) {
            return super.get(key);
        }
    }

    @Override
    public boolean containsKey(final Object key) {
        synchronized (lock) {
            return super.containsKey(key);
        }
    }

    @Override
    public @Nullable Integer put(final String key, final Integer value) {
        synchronized (lock) {
            return super.put(key, value);
        }
    }

    @Override
    public void putAll(final Map<? extends String, ? extends Integer> map) {
        synchronized (lock) {
            super.putAll(map);
        }
    }

    @Override
    public @Nullable Integer remove(final Object key) {
        synchronized (lock) {
            return super.remove(key);
        }
    }

    @Override
    public void clear() {
        synchronized (lock) {
            super.clear();
        }
    }

    @Override
    public int size() {
        synchronized (lock) {
            return super.size();
        }
    }

    @Override
    public boolean isEmpty() {
        synchronized (lock) {
            return super.isEmpty();
        }
    }

}
