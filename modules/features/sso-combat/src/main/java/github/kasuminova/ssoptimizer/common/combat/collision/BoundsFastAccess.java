package github.kasuminova.ssoptimizer.common.combat.collision;

/**
 * 挂接在 {@code com.fs.starfarer.combat.Bounds} 上的内部访问接口，
 * 提供扁平世界线段数组与世界 AABB 的直接读取，并允许外部在直接调用静态几何接口前按需同步缓存。
 */
public interface BoundsFastAccess {

    /**
     * 返回世界坐标下的连续线段数组（每条 4 个 float：x1, y1, x2, y2），有效长度为 {@code segCount * 4}。
     */
    float[] ssoptimizer$getWorldSegs();

    int ssoptimizer$getWorldSegCount();

    float ssoptimizer$getWorldMinX();

    float ssoptimizer$getWorldMinY();

    float ssoptimizer$getWorldMaxX();

    float ssoptimizer$getWorldMaxY();

    /**
     * 确保 {@code worldSegs} 与世界 AABB 反映当前 {@code segments} 内容。
     * 若此前已通过 {@code rotateAndTranslate} 命中或构建缓存，则 O(1) 直接返回；
     * 否则从 {@code segments} 同步一次。无有效线段时返回 {@code false}。
     */
    boolean ssoptimizer$ensureWorldSegsReady();

    /**
     * 线段集合或原始线段坐标被修改时调用，使当前位姿缓存失效。
     */
    void ssoptimizer$invalidate();

}
