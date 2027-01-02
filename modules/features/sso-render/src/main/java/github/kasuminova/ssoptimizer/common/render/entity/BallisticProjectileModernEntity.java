package github.kasuminova.ssoptimizer.common.render.entity;

import com.fs.starfarer.combat.entities.TrailExtender;
import com.fs.starfarer.loading.specs.ProjectileSpec;
import com.fs.starfarer.renderers.ProjectileRenderer;
import com.fs.starfarer.renderers.ShineRenderer;
import org.lwjgl.util.vector.Vector2f;

/**
 * 暴露给 {@link BallisticProjectileEncoder} 批量合批的只读弹丸渲染快照接口，由 {@code BallisticProjectileModernMixin} 实现。
 */
public interface BallisticProjectileModernEntity extends ModernParallelEntity {

    ProjectileSpec ssoptimizer$ballisticSpec();

    ProjectileRenderer.ProjectileAnimator ssoptimizer$ballisticAnimator();

    TrailExtender ssoptimizer$ballisticTrailExtender();

    ShineRenderer ssoptimizer$ballisticShine();

    Vector2f ssoptimizer$ballisticLocation();

    Vector2f ssoptimizer$ballisticVelocity();

}
