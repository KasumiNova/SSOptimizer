package github.kasuminova.ssoptimizer.common.runtime;

/**
 * 暴露 {@code WeaponDamageEffect} 内部私有 {@code DamageStage glowEffect} 是否处于活跃状态。
 * 由 {@code WeaponDamageEffectFastAdvanceMixin} 通过拦截字段写入同步维护，避免跨包引用包私有内部类。
 */
public interface WeaponDamageEffectGlowState {
    boolean ssoptimizer$isGlowActive();
}
