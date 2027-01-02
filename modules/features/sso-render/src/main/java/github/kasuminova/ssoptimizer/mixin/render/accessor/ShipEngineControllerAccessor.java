package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.starfarer.combat.entities.Engine;
import com.fs.starfarer.combat.entities.ship.ShipEngineController;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = GameClassNames.SHIP_ENGINE_CONTROLLER_DOTTED)
public interface ShipEngineControllerAccessor {

    @Accessor(value = "state", remap = false)
    ShipEngineController.EngineControllerState ssoptimizer$getState();

    @Accessor(value = "engineGlow", remap = false)
    Engine ssoptimizer$getEngineGlow();

}
