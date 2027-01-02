package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.util.TimeoutTrackerMap;
import github.kasuminova.ssoptimizer.common.campaign.TimeoutTrackerClockOps;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.util.Map;

@Mixin(targets = GameClassNames.TIMEOUT_TRACKER_MAP_DOTTED, remap = false)
public abstract class TimeoutTrackerMapAdvanceMixin {

    @Shadow
    private @Nullable Map<@Nullable Object, TimeoutTrackerMap.ItemData<@Nullable Object, @Nullable Object>> items;

    @Unique
    private transient double ssoptimizer$clock;

    @Overwrite(remap = false)
    public void advance(final float amount) {
        final Map<@Nullable Object, TimeoutTrackerMap.ItemData<@Nullable Object, @Nullable Object>> map = this.items;
        if (map == null) {
            this.ssoptimizer$clock = 0.0;
            return;
        }
        synchronized (map) {
            this.ssoptimizer$clock = TimeoutTrackerClockOps.advance(map, this.ssoptimizer$clock, amount);
        }
    }

    @Overwrite(remap = false)
    public boolean contains(final @Nullable Object key) {
        final Map<@Nullable Object, TimeoutTrackerMap.ItemData<@Nullable Object, @Nullable Object>> map = this.items;
        if (map == null) {
            return false;
        }
        synchronized (map) {
            return TimeoutTrackerClockOps.contains(map, this.ssoptimizer$clock, key);
        }
    }

    @Overwrite(remap = false)
    public @Nullable Object getItem(final @Nullable Object key) {
        final Map<@Nullable Object, TimeoutTrackerMap.ItemData<@Nullable Object, @Nullable Object>> map = this.items;
        if (map == null) {
            return null;
        }
        synchronized (map) {
            return TimeoutTrackerClockOps.getItem(map, this.ssoptimizer$clock, key);
        }
    }

    @Overwrite(remap = false)
    public float getRemaining(final @Nullable Object key) {
        final Map<@Nullable Object, TimeoutTrackerMap.ItemData<@Nullable Object, @Nullable Object>> map = this.items;
        if (map == null) {
            return 0.0F;
        }
        synchronized (map) {
            return TimeoutTrackerClockOps.getRemaining(map, this.ssoptimizer$clock, key);
        }
    }

    @Overwrite(remap = false)
    public void set(final @Nullable Object key, final @Nullable Object item, final float time) {
        final Map<@Nullable Object, TimeoutTrackerMap.ItemData<@Nullable Object, @Nullable Object>> map = this.items;
        if (map == null) {
            return;
        }
        synchronized (map) {
            TimeoutTrackerClockOps.set(map, this.ssoptimizer$clock, key, item, time);
        }
    }

    @Overwrite(remap = false)
    public void add(final @Nullable Object key, final @Nullable Object item, final float time) {
        final Map<@Nullable Object, TimeoutTrackerMap.ItemData<@Nullable Object, @Nullable Object>> map = this.items;
        if (map == null) {
            return;
        }
        synchronized (map) {
            TimeoutTrackerClockOps.add(map, this.ssoptimizer$clock, key, item, time);
        }
    }

    @Overwrite(remap = false)
    public void add(final @Nullable Object key, final @Nullable Object item, final float time, final float limit) {
        final Map<@Nullable Object, TimeoutTrackerMap.ItemData<@Nullable Object, @Nullable Object>> map = this.items;
        if (map == null) {
            return;
        }
        synchronized (map) {
            TimeoutTrackerClockOps.add(map, this.ssoptimizer$clock, key, item, time, limit);
        }
    }

    @Overwrite(remap = false)
    public void remove(final @Nullable Object key) {
        final Map<@Nullable Object, TimeoutTrackerMap.ItemData<@Nullable Object, @Nullable Object>> map = this.items;
        if (map == null) {
            return;
        }
        synchronized (map) {
            TimeoutTrackerClockOps.remove(map, key);
        }
    }

    @Overwrite(remap = false)
    public void clear() {
        final Map<@Nullable Object, TimeoutTrackerMap.ItemData<@Nullable Object, @Nullable Object>> map = this.items;
        if (map == null) {
            this.ssoptimizer$clock = 0.0;
            return;
        }
        synchronized (map) {
            this.ssoptimizer$clock = TimeoutTrackerClockOps.clear(map);
        }
    }

    private Object writeReplace() {
        final Map<@Nullable Object, TimeoutTrackerMap.ItemData<@Nullable Object, @Nullable Object>> map = this.items;
        if (map != null && this.ssoptimizer$clock != 0.0) {
            synchronized (map) {
                this.ssoptimizer$clock = TimeoutTrackerClockOps.flush(map, this.ssoptimizer$clock);
            }
        }
        return this;
    }

}
