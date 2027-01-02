package github.kasuminova.ssoptimizer.mixin.combat;

import github.kasuminova.ssoptimizer.common.combat.engine.IntervalTrackerFastBridge;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(targets = GameClassNames.INTERVAL_TRACKER_DOTTED, remap = false)
public abstract class IntervalTrackerFastMixin implements IntervalTrackerFastBridge {

    @Shadow
    private float currInterval;

    @Shadow
    private float elapsed;

    @Shadow
    private boolean intervalElapsed;

    @Override
    public boolean ssoptimizer$tryAdvanceWithinInterval(final float amount) {
        if (!this.intervalElapsed) {
            final float next = this.elapsed + amount;
            if (next < this.currInterval) {
                this.elapsed = next;
                return true;
            }
        }
        return false;
    }

}
