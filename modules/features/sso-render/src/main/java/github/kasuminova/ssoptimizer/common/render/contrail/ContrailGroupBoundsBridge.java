package github.kasuminova.ssoptimizer.common.render.contrail;

/**
 * 战斗尾迹组的增量世界空间包围盒桥接，由 {@code ContrailGroupMixin} 实现。
 */
public interface ContrailGroupBoundsBridge {

    boolean ssoptimizer$isBoundsValid();

    float ssoptimizer$getBoundsMinX();

    float ssoptimizer$getBoundsMinY();

    float ssoptimizer$getBoundsMaxX();

    float ssoptimizer$getBoundsMaxY();

    float ssoptimizer$getBoundsMaxHalfWidth();

    void ssoptimizer$setBounds(float minX, float minY, float maxX, float maxY, float maxHalfWidth);

    void ssoptimizer$expandBounds(float x, float y, float halfWidth);

    void ssoptimizer$invalidateBounds();
}
