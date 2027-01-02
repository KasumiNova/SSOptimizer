package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.starfarer.combat.entities.ship.trackers.WeaponChargeTracker;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = GameClassNames.BURST_FIRE_TRACKER_DOTTED, remap = false)
public interface BurstFireTrackerAccessor {

    @Accessor("chargeTracker")
    WeaponChargeTracker ssoptimizer$getChargeTracker();

}
