package github.kasuminova.ssoptimizer.mixin.ai;

import com.fs.profiler.Profiler;
import com.fs.starfarer.combat.Bounds;
import com.fs.starfarer.combat.CollisionEntity;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.systems.Shield;
import com.fs.starfarer.prototype.Utils;
import com.fs.util.VectorMathUtils;
import github.kasuminova.ssoptimizer.common.combat.ai.BlockingShipsSnapshot;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 并行 AI 窗口内直接读取主线程预构建的不可变 {@code Ship[]} 阻塞舰船数组，
 * 用平方距离与线段 AABB 先拒跳过远处残骸，保持与原版 {@code areHulksInTheWay} 等价的遮挡判定。
 */
@Mixin(targets = GameClassNames.AI_UTILS_DOTTED)
public abstract class AiUtilsHulksInWayMixin {

    @Shadow(remap = false)
    public static Vector2f getClosestPointOnBounds(final Vector2f from, final Vector2f to, final Bounds bounds) {
        throw new AssertionError();
    }

    @Inject(
            method = "areHulksInTheWay(Lcom/fs/starfarer/combat/entities/Ship;Lcom/fs/starfarer/combat/CollisionEntity;Lorg/lwjgl/util/vector/Vector2f;Lorg/lwjgl/util/vector/Vector2f;Z)Z",
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private static void ssoptimizer$fastAreHulksInTheWay(final Ship ship,
                                                         final CollisionEntity target,
                                                         final Vector2f from,
                                                         final Vector2f to,
                                                         final boolean smallerRadius,
                                                         final CallbackInfoReturnable<Boolean> cir) {
        final @Nullable Ship[] blockingShips = BlockingShipsSnapshot.currentBuffer();
        if (blockingShips == null) {
            return;
        }
        final int blockingCount = BlockingShipsSnapshot.currentLength();
        Profiler.begin("Checking if ship hulks are in the way");
        try {
            if (blockingCount == 0) {
                cir.setReturnValue(false);
                return;
            }
            final Vector2f targetLoc = target.getLocation();
            final float distToTarget = Utils.getDistance(from, targetLoc);
            final float fromX = from.x;
            final float fromY = from.y;
            final float segMinX = Math.min(fromX, to.x);
            final float segMaxX = Math.max(fromX, to.x);
            final float segMinY = Math.min(fromY, to.y);
            final float segMaxY = Math.max(fromY, to.y);
            final Ship shipParent = ship.getParentStation();
            final Bounds targetBounds = target.getExactBounds();

            float maxBlock = 0.0f;
            for (int i = 0, n = blockingCount; i < n; i++) {
                final Ship other = blockingShips[i];
                if (other == null) {
                    continue;
                }
                final Ship otherParent = other.getParentStation();
                if (otherParent != null && otherParent == shipParent) {
                    continue;
                }
                if (shipParent == other || otherParent == ship || other == ship || other.isFighter() || other == target) {
                    continue;
                }

                final Vector2f otherLoc = other.getLocation();
                final float otherRadius = other.getCollisionRadius();
                final float maxCheckDist = distToTarget + otherRadius;
                final float dx = fromX - otherLoc.x;
                final float dy = fromY - otherLoc.y;
                final float distSq = dx * dx + dy * dy;
                if (distSq > maxCheckDist * maxCheckDist) {
                    continue;
                }
                if (otherParent != null && other.getStationSlot() != null) {
                    continue;
                }

                float effRadius = otherRadius;
                final Shield shield = other.getShield();
                if (shield == null || !shield.isOn()) {
                    effRadius *= 0.8f;
                }
                if (smallerRadius) {
                    effRadius *= 0.5f;
                }

                // 线段 AABB 扩充 effRadius 后若仍不包含阻挡船中心，则到线段距离必 >= effRadius，直接跳过。
                if (otherLoc.x < segMinX - effRadius || otherLoc.x > segMaxX + effRadius
                        || otherLoc.y < segMinY - effRadius || otherLoc.y > segMaxY + effRadius) {
                    continue;
                }

                final float distToSeg = VectorMathUtils.distanceToSegment(from, to, otherLoc);
                if (distToSeg >= effRadius) {
                    continue;
                }

                final Bounds otherBounds = other.getExactBounds();
                if (targetBounds != null && otherBounds != null) {
                    otherBounds.rotateAndTranslate(other.getFacing(), otherLoc);
                    targetBounds.rotateAndTranslate(target.getFacing(), targetLoc);
                    final Vector2f closestOther = getClosestPointOnBounds(from, targetLoc, otherBounds);
                    final Vector2f closestTarget = getClosestPointOnBounds(from, targetLoc, targetBounds);
                    if (closestOther == null || closestTarget == null) {
                        continue;
                    }
                    final float dOther = Utils.getDistance(from, closestOther);
                    final float dTarget = Utils.getDistance(from, closestTarget);
                    if (dOther < dTarget - target.getCollisionRadius()) {
                        cir.setReturnValue(true);
                        return;
                    }
                }

                final float dist = (float) Math.sqrt(distSq);
                if (dist > distToTarget) {
                    continue;
                }
                final float block = 1.0f - distToSeg / effRadius;
                if (block > maxBlock) {
                    maxBlock = block;
                }
                if (block > 0.1f) {
                    cir.setReturnValue(true);
                    return;
                }
            }
            cir.setReturnValue(maxBlock > 0.1f);
        } finally {
            Profiler.end();
        }
    }

}
