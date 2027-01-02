package github.kasuminova.ssoptimizer.common.render.entity;

import com.fs.starfarer.combat.systems.EmpSystem;

/**
 * 供 {@code EmpArcVisual} 与 {@code EmpArcEntity} 共用的并行电弧数据视图。
 * 端点坐标与透明度由主线程在 {@link #ssoptimizer$prepareMainThreadVisibility} 中提前解析，
 * 避免工作线程访问外部锚点对象或分配临时向量。
 */
public interface EmpArcModernEntity extends ModernParallelEntity {

    EmpSystem.EmpArcGraphic ssoptimizer$empArcGraphic();

    float ssoptimizer$empArcFromX();

    float ssoptimizer$empArcFromY();

    float ssoptimizer$empArcToX();

    float ssoptimizer$empArcToY();

    float ssoptimizer$empArcAlphaMult();

    int ssoptimizer$empArcEstimatedWeight();

}
