package github.kasuminova.ssoptimizer.common.combat.ai;

import com.fs.starfarer.combat.entities.Ship;
import org.jspecify.annotations.Nullable;

public final class ShipAiWrapperState {

    private static final ClassValue<Boolean> IS_MOD_SHIP_AI = new ClassValue<>() {

        @Override
        protected Boolean computeValue(final Class<?> type) {
            return !type.getName().startsWith("com.fs.starfarer.");
        }

    };

    public @Nullable Ship ownerShip;

    public static boolean isModShipAi(final Class<?> aiClass) {
        return IS_MOD_SHIP_AI.get(aiClass);
    }

}
