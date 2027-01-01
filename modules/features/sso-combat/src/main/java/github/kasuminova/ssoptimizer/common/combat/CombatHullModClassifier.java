package github.kasuminova.ssoptimizer.common.combat;

import com.fs.starfarer.api.combat.BaseHullMod;
import com.fs.starfarer.api.combat.HullModEffect;
import com.fs.starfarer.api.combat.ShipAPI;

/**
 * 基于 {@link ClassValue} 缓存 {@link HullModEffect} 实现类是否覆盖了 {@link BaseHullMod#advanceInCombat(ShipAPI, float)}。
 * 未覆盖（直接继承空实现）的船插在战斗每帧推进中可直接跳过，保守异常路径一律返回 {@code true}。
 */
public final class CombatHullModClassifier {
    private static final ClassValue<Boolean> HAS_COMBAT_ADVANCE = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            try {
                final Class<?> declaring = type.getMethod("advanceInCombat", ShipAPI.class, float.class).getDeclaringClass();
                return declaring != BaseHullMod.class;
            } catch (NoSuchMethodException | LinkageError | SecurityException e) {
                return Boolean.TRUE;
            }
        }
    };

    private CombatHullModClassifier() {
    }

    public static boolean hasShipCombatAdvance(final HullModEffect effect) {
        return effect != null && HAS_COMBAT_ADVANCE.get(effect.getClass());
    }
}
