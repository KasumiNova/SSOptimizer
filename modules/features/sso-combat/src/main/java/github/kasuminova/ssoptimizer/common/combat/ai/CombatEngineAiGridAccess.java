package github.kasuminova.ssoptimizer.common.combat.ai;

import com.fs.starfarer.combat.CollisionGridQuery;
import org.jspecify.annotations.Nullable;

/**
 * 暴露 {@code CombatEngine} 上由 Mixin 维护的专用投射物/射线网格与舰船最大碰撞半径。
 */
public interface CombatEngineAiGridAccess {

    /**
     * 返回仅包含导弹、弹道投射物、等离子弹与光束射线的专用网格；尚未构建时触发重建。
     */
    @Nullable
    CollisionGridQuery ssoptimizer$getIncomingDamageGrid();

    /**
     * 返回本帧战场上全部舰船的最大碰撞半径，供 {@code shipGrid} 查询扩充保守搜索范围。
     */
    float ssoptimizer$getMaxShipCollisionRadius();

    /**
     * 主线程在并行 AI 启动前预构建全部只读网格的扩展钩子。
     * 待碰撞分支为 {@code CollisionGridQuery} 提供 {@code ensureBuilt()} 接口后，
     * 在此处对 5 个网格统一触发主线程预构建即可消除 Worker 首次查询时的建树锁竞争。
     */
    void ssoptimizer$prebuildAiGrids();

}
