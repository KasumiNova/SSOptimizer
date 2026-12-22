package github.kasuminova.ssoptimizer.mixin.combat.accessor;

import com.fs.starfarer.combat.entities.Ship;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "com.fs.starfarer.combat.ai.system.drones.DroneAI")
public interface DroneAIAccessor {
    @Accessor(value = "ship", remap = false)
    Ship ssoptimizer$getShip();
}
