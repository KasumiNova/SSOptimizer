package github.kasuminova.ssoptimizer.common.combat.ai;

import com.fs.starfarer.combat.entities.Ship;
import org.jspecify.annotations.Nullable;

public interface ShipAiWrapperOwnerAccess {

    @Nullable
    Ship ssoptimizer$getOwnerShip();

    void ssoptimizer$setOwnerShip(@Nullable Ship ship);

}
