package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.util.TimeoutTrackerMap;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

import java.util.Iterator;
import java.util.Map;

@Mixin(targets = GameClassNames.TIMEOUT_TRACKER_MAP_DOTTED, remap = false)
public abstract class TimeoutTrackerMapAdvanceMixin {
    @Shadow
    private Map<Object, TimeoutTrackerMap.ItemData<Object, Object>> items;

    @Overwrite(remap = false)
    public void advance(final float amount) {
        final Map<Object, TimeoutTrackerMap.ItemData<Object, Object>> map = this.items;
        if (map == null || map.isEmpty()) {
            return;
        }
        synchronized (map) {
            final Iterator<TimeoutTrackerMap.ItemData<Object, Object>> iterator = map.values().iterator();
            while (iterator.hasNext()) {
                final TimeoutTrackerMap.ItemData<Object, Object> data = iterator.next();
                data.remaining -= amount;
                if (data.remaining <= 0.0F) {
                    iterator.remove();
                }
            }
        }
    }
}
