package github.kasuminova.ssoptimizer.common.combat;

import com.fs.starfarer.api.combat.HullModEffect;
import github.kasuminova.ssoptimizer.common.util.MethodOverrideClassifier;

public final class CombatHullModClassifier {

    private static final String BASE_HULL_MOD_INTERNAL = "com/fs/starfarer/api/combat/BaseHullMod";
    private static final String ADVANCE_IN_COMBAT_NAME = "advanceInCombat";
    private static final String ADVANCE_IN_COMBAT_DESC = "(Lcom/fs/starfarer/api/combat/ShipAPI;F)V";

    private static final ClassValue<Boolean> HAS_COMBAT_ADVANCE = new ClassValue<>() {

        @Override
        protected Boolean computeValue(final Class<?> type) {
            return MethodOverrideClassifier.hasNonEmptyOverride(
                    type, BASE_HULL_MOD_INTERNAL, ADVANCE_IN_COMBAT_NAME, ADVANCE_IN_COMBAT_DESC);
        }

    };

    private CombatHullModClassifier() {
    }

    public static boolean hasShipCombatAdvance(final HullModEffect effect) {
        return effect != null && HAS_COMBAT_ADVANCE.get(effect.getClass());
    }

}
