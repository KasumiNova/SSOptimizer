package github.kasuminova.ssoptimizer.common.combat.ai.grid;

import org.jspecify.annotations.Nullable;

/**
 * 挂接在 {@code CollisionGridQuery} 上的内部访问接口，用于在 BVH 启用时直接获取底层
 * {@link CollisionGridBvh} 或主动预构建只读查询树。
 */
public interface CollisionGridBvhAccess {

    /**
     * BVH 启用时返回底层实例，关闭时返回 {@code null}。
     */
    @Nullable
    CollisionGridBvh ssoptimizer$getBvhOrNull();

    /**
     * BVH 启用时在当前线程预构建只读树，关闭时无操作。
     */
    void ssoptimizer$ensureBuilt();

    /**
     * BVH 启用时原地更新对象包围盒（不存在时插入）并返回 {@code true}；
     * BVH 关闭时不执行任何操作并返回 {@code false}。
     */
    boolean ssoptimizer$updateObjectIfBvh(@Nullable Object object, float centerX, float centerY, float width, float height);

    /**
     * 帧末归还底层 BVH 缓冲到当前线程复用池并安全清空旧实例，避免后续帧重复分配底层数组与紧凑树快照。
     * 仅允许在战斗主线程且所有并发只读查询结束后调用（例如 {@code CombatEngine.resetAiGrids}）。
     */
    void ssoptimizer$recycleForReuse();

}
