package github.kasuminova.ssoptimizer.common.combat.ai.grid;

/**
 * 挂接在 {@code CollisionGridQuery} 上的内部访问接口，用于在 BVH 启用时直接获取底层
 * {@link CollisionGridBvh} 或主动预构建只读查询树。
 */
public interface CollisionGridBvhAccess {
    /** BVH 启用时返回底层实例，关闭时返回 {@code null}。 */
    CollisionGridBvh ssoptimizer$getBvhOrNull();

    /** BVH 启用时在当前线程预构建只读树，关闭时无操作。 */
    void ssoptimizer$ensureBuilt();
}
