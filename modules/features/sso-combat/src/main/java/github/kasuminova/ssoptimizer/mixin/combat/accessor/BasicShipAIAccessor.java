package github.kasuminova.ssoptimizer.mixin.combat.accessor;

import com.fs.starfarer.combat.entities.Ship;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = GameClassNames.BASIC_SHIP_AI)
public interface BasicShipAIAccessor {

    @Accessor(value = "ship", remap = false)
    Ship ssoptimizer$getShip();

}
