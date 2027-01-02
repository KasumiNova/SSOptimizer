package github.kasuminova.ssoptimizer.common.campaign;

import com.fs.starfarer.api.util.TimeoutTrackerMap;
import org.jspecify.annotations.Nullable;

import java.util.Iterator;
import java.util.Map;

public final class TimeoutTrackerClockOps {

    public static final double SWEEP_INTERVAL = 0.5;

    private TimeoutTrackerClockOps() {
    }

    public static <K extends @Nullable Object, V extends @Nullable Object> double flush(
            final @Nullable Map<K, TimeoutTrackerMap.ItemData<K, V>> map,
            final double clock) {
        if (map == null || map.isEmpty() || clock == 0.0) {
            return 0.0;
        }
        final Iterator<TimeoutTrackerMap.ItemData<K, V>> iterator = map.values().iterator();
        while (iterator.hasNext()) {
            final TimeoutTrackerMap.ItemData<K, V> data = iterator.next();
            final float nextRemaining = (float) (data.remaining - clock);
            if (nextRemaining <= 0.0F) {
                iterator.remove();
            } else {
                data.remaining = nextRemaining;
            }
        }
        return 0.0;
    }

    public static <K extends @Nullable Object, V extends @Nullable Object> double advance(
            final @Nullable Map<K, TimeoutTrackerMap.ItemData<K, V>> map,
            final double clock,
            final float amount) {
        if (map == null || map.isEmpty()) {
            return 0.0;
        }
        if (amount < 0.0F) {
            final Iterator<TimeoutTrackerMap.ItemData<K, V>> iterator = map.values().iterator();
            while (iterator.hasNext()) {
                final TimeoutTrackerMap.ItemData<K, V> data = iterator.next();
                // 已按正向时钟过期的条目不可因负向时间回退复活。
                if (data.remaining <= clock) {
                    iterator.remove();
                    continue;
                }
                final float nextRemaining = (float) (data.remaining - clock - amount);
                if (nextRemaining <= 0.0F) {
                    iterator.remove();
                } else {
                    data.remaining = nextRemaining;
                }
            }
            return 0.0;
        }
        if (amount == 0.0F) {
            return clock;
        }
        final double nextClock = clock + amount;
        if (nextClock < SWEEP_INTERVAL) {
            return nextClock;
        }
        return flush(map, nextClock);
    }

    public static <K extends @Nullable Object, V extends @Nullable Object> boolean contains(
            final @Nullable Map<K, TimeoutTrackerMap.ItemData<K, V>> map,
            final double clock,
            final K key) {
        if (map == null) {
            return false;
        }
        final TimeoutTrackerMap.ItemData<K, V> data = map.get(key);
        if (data == null) {
            return false;
        }
        if (data.remaining <= clock) {
            map.remove(key);
            return false;
        }
        return true;
    }

    public static <K extends @Nullable Object, V extends @Nullable Object> @Nullable V getItem(
                                                                                               final @Nullable Map<K, TimeoutTrackerMap.ItemData<K, V>> map,
                                                                                               final double clock,
                                                                                               final K key) {
        if (map == null) {
            return null;
        }
        final TimeoutTrackerMap.ItemData<K, V> data = map.get(key);
        if (data == null) {
            return null;
        }
        if (data.remaining <= clock) {
            map.remove(key);
            return null;
        }
        return data.item;
    }

    public static <K extends @Nullable Object, V extends @Nullable Object> float getRemaining(
            final @Nullable Map<K, TimeoutTrackerMap.ItemData<K, V>> map,
            final double clock,
            final K key) {
        if (map == null) {
            return 0.0F;
        }
        final TimeoutTrackerMap.ItemData<K, V> data = map.get(key);
        if (data == null) {
            return 0.0F;
        }
        if (data.remaining <= clock) {
            map.remove(key);
            return 0.0F;
        }
        return (float) (data.remaining - clock);
    }

    public static <K extends @Nullable Object, V extends @Nullable Object> void set(
            final @Nullable Map<K, TimeoutTrackerMap.ItemData<K, V>> map,
            final double clock,
            final K key,
            final V item,
            final float time) {
        if (map == null) {
            return;
        }
        if (time <= 0.0F) {
            map.remove(key);
            return;
        }
        TimeoutTrackerMap.ItemData<K, V> data = map.get(key);
        if (data == null) {
            data = new TimeoutTrackerMap.ItemData<>();
            data.key = key;
            data.item = item;
            map.put(key, data);
        } else if (data.remaining <= clock) {
            data.item = item;
        }
        data.remaining = (float) (clock + time);
    }

    public static <K extends @Nullable Object, V extends @Nullable Object> void add(
            final @Nullable Map<K, TimeoutTrackerMap.ItemData<K, V>> map,
            final double clock,
            final K key,
            final V item,
            final float time) {
        if (map == null) {
            return;
        }
        TimeoutTrackerMap.ItemData<K, V> data = map.get(key);
        final boolean expired = data != null && data.remaining <= clock;
        final double effective = (data == null || expired) ? 0.0 : (data.remaining - clock);
        final double nextEffective = effective + time;
        if (nextEffective <= 0.0) {
            if (data != null) {
                map.remove(key);
            }
            return;
        }
        if (data == null) {
            data = new TimeoutTrackerMap.ItemData<>();
            data.key = key;
            data.item = item;
            map.put(key, data);
        } else if (expired) {
            data.item = item;
        }
        data.remaining = (float) (clock + nextEffective);
    }

    public static <K extends @Nullable Object, V extends @Nullable Object> void add(
            final @Nullable Map<K, TimeoutTrackerMap.ItemData<K, V>> map,
            final double clock,
            final K key,
            final V item,
            final float time,
            final float limit) {
        if (map == null) {
            return;
        }
        TimeoutTrackerMap.ItemData<K, V> data = map.get(key);
        final boolean expired = data != null && data.remaining <= clock;
        final float effective = (data == null || expired) ? 0.0F : (float) (data.remaining - clock);
        float delta = time;
        if (delta > 0.0F && effective + delta > limit) {
            delta = Math.max(0.0F, limit - effective);
        }
        final float nextEffective = effective + delta;
        if (nextEffective <= 0.0F) {
            if (data != null) {
                map.remove(key);
            }
            return;
        }
        if (data == null) {
            data = new TimeoutTrackerMap.ItemData<>();
            data.key = key;
            data.item = item;
            map.put(key, data);
        } else if (expired) {
            data.item = item;
        }
        data.remaining = (float) (clock + nextEffective);
    }

    public static <K extends @Nullable Object, V extends @Nullable Object> void remove(
            final @Nullable Map<K, TimeoutTrackerMap.ItemData<K, V>> map,
            final K key) {
        if (map == null) {
            return;
        }
        map.remove(key);
    }

    public static <K extends @Nullable Object, V extends @Nullable Object> double clear(
            final @Nullable Map<K, TimeoutTrackerMap.ItemData<K, V>> map) {
        if (map != null) {
            map.clear();
        }
        return 0.0;
    }

}
