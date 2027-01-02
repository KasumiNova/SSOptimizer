package github.kasuminova.ssoptimizer.common.combat.ai;

/**
 * 由 {@code Ship} 通过 Mixin 实现，按当前朝向角度缓存 {@code cos} 与 {@code sin}，
 * 供 {@code WeaponSlot.computePosition} 复用，避免每门武器每帧重复计算三角函数。
 */
public interface ShipFacingTrigCache {

    float ssoptimizer$getFacingCos(float facing);

    float ssoptimizer$getFacingSin(float facing);

}
