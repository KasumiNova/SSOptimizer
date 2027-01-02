package github.kasuminova.ssoptimizer.mixin.ai;

import com.fs.starfarer.combat.CollisionGridQuery;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.ai.FiringSolutionEval;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.systems.Weapon;
import com.fs.starfarer.combat.systems.WeaponGroup;
import com.fs.util.container.repo.ObjectRepository;
import github.kasuminova.ssoptimizer.common.combat.ai.AiPhaseCacheEpoch;
import github.kasuminova.ssoptimizer.common.combat.ai.CombatEngineAiGridAccess;
import github.kasuminova.ssoptimizer.common.combat.ai.SnapshotRetry;
import github.kasuminova.ssoptimizer.common.combat.ai.grid.CollisionGridBvh;
import github.kasuminova.ssoptimizer.common.combat.ai.grid.CollisionGridBvhAccess;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 优化 {@code FiringSolutionEval} 的来袭伤害与来袭武器威胁评估：
 * 1. {@code computeIncomingDamage} 改查仅含投射物/射线的专用网格 {@code incomingDamageGrid}；
 * 2. {@code computeIncomingWeaponDamage} 改用 {@code shipGrid} 加保守碰撞半径余量与平方距离粗筛，
 * 跳过对威胁系统临时创建自动开火插件，并在只读并行窗口内免除武器组/武器列表快照拷贝。
 */
@Mixin(targets = GameClassNames.FIRING_SOLUTION_EVAL)
public abstract class FiringSolutionEvalConcurrencyMixin {

    @Unique
    private static final ThreadLocal<ArrayList<Ship>> ssoptimizer$CANDIDATE_SHIPS = ThreadLocal.withInitial(() -> new ArrayList<>(32));

    @Unique
    private static final ThreadLocal<ObjectArrayList<@Nullable Object>> ssoptimizer$GRID_QUERY_SCRATCH = ThreadLocal
            .withInitial(() -> new ObjectArrayList<>(64));

    @Shadow(remap = false)
    private Ship ship;

    @Unique
    private float ssoptimizer$incomingWeaponRange;

    @Redirect(
            method = "computeIncomingDamage",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/combat/CombatEngine;getAiGrid()Lcom/fs/starfarer/combat/CollisionGridQuery;"
            ),
            remap = false
    )
    private CollisionGridQuery ssoptimizer$useIncomingDamageGrid(final CombatEngine engine) {
        if (engine instanceof CombatEngineAiGridAccess access) {
            final CollisionGridQuery dedicated = access.ssoptimizer$getIncomingDamageGrid();
            if (dedicated != null) {
                return dedicated;
            }
        }
        return engine.getAiGrid();
    }

    @Inject(method = "computeIncomingWeaponDamage", at = @At("HEAD"), remap = false)
    private void ssoptimizer$captureIncomingWeaponRange(final float arc,
                                                        final float facing,
                                                        final float range,
                                                        final FiringSolutionEval.WeaponDamageProfile profile,
                                                        final CallbackInfo ci) {
        this.ssoptimizer$incomingWeaponRange = range;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Redirect(
            method = "computeIncomingWeaponDamage",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/util/container/repo/ObjectRepository;getList(Ljava/lang/Class;)Ljava/util/List;"
            ),
            remap = false
    )
    private List ssoptimizer$queryNearbyEnemyShips(final ObjectRepository repo, final Class type) {
        final CombatEngine engine = CombatEngine.getInstance();
        final Ship self = this.ship;
        final float range = this.ssoptimizer$incomingWeaponRange;
        if (engine == null || self == null || !Float.isFinite(range) || range <= 0.0f) {
            return repo.getList(type);
        }
        final CollisionGridQuery shipGrid = engine.getShipGrid();
        if (shipGrid == null) {
            return repo.getList(type);
        }
        final float maxRadius = engine instanceof CombatEngineAiGridAccess access
                ? access.ssoptimizer$getMaxShipCollisionRadius()
                : 0.0f;
        final float searchRadius = range + (maxRadius > 0.0f ? maxRadius : 500.0f);
        final float searchBox = searchRadius * 2.0f;
        final Vector2f selfLoc = self.getLocation();
        final float sx = selfLoc.x;
        final float sy = selfLoc.y;
        final float rangeSq = range * range;
        final int owner = self.getOwner();

        final ArrayList<Ship> result = ssoptimizer$CANDIDATE_SHIPS.get();
        result.clear();
        final CollisionGridBvh bvh = shipGrid instanceof CollisionGridBvhAccess gridAccess
                ? gridAccess.ssoptimizer$getBvhOrNull()
                : null;
        if (bvh != null) {
            final ObjectArrayList<@Nullable Object> scratch = ssoptimizer$GRID_QUERY_SCRATCH.get();
            try {
                bvh.queryInto(sx, sy, searchBox, searchBox, scratch);
                final @Nullable Object[] elements = scratch.elements();
                for (int i = 0, n = scratch.size(); i < n; i++) {
                    final Object obj = elements[i];
                    if (!(obj instanceof Ship other) || other.isHulk() || other.getOwner() == owner) {
                        continue;
                    }
                    final Vector2f oLoc = other.getLocation();
                    final float dx = sx - oLoc.x;
                    final float dy = sy - oLoc.y;
                    if (dx * dx + dy * dy <= rangeSq) {
                        result.add(other);
                    }
                }
            } finally {
                scratch.clear();
            }
            return result;
        }
        final Iterator<Object> iter = shipGrid.getCheckIterator(selfLoc, searchBox, searchBox);
        while (iter.hasNext()) {
            final Object obj = iter.next();
            if (!(obj instanceof Ship other) || other.isHulk() || other.getOwner() == owner) {
                continue;
            }
            final Vector2f oLoc = other.getLocation();
            final float dx = sx - oLoc.x;
            final float dy = sy - oLoc.y;
            if (dx * dx + dy * dy <= rangeSq) {
                result.add(other);
            }
        }
        return result;
    }

    @Redirect(
            method = "computeIncomingWeaponDamage",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/combat/systems/WeaponGroup;addWeapon(Lcom/fs/starfarer/combat/systems/Weapon;)V"
            ),
            remap = false
    )
    private void ssoptimizer$addWeaponWithoutAutofirePlugin(final WeaponGroup tempGroup, final Weapon weapon) {
        // 威胁评估循环仅读取 tempGroup.getWeapons()，直接加入底层列表以跳过 ModManager.pickWeaponAIPlugin。
        tempGroup.getWeapons().add(weapon);
    }

    @Redirect(
            method = "computeIncomingWeaponDamage",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/combat/entities/Ship;getGroups()Ljava/util/List;"
            ),
            remap = false
    )
    private static List<WeaponGroup> ssoptimizer$snapshotWeaponGroups(final Ship ship) {
        if (AiPhaseCacheEpoch.isReadOnlyWindowActive()) {
            return ship.getGroups();
        }
        return SnapshotRetry.snapshotWithRetry(ship::getGroups, "敌船武器组");
    }

    @Redirect(
            method = "computeIncomingWeaponDamage",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/combat/systems/WeaponGroup;getWeapons()Ljava/util/List;"
            ),
            remap = false
    )
    private static List<Weapon> ssoptimizer$snapshotWeapons(final WeaponGroup group) {
        if (AiPhaseCacheEpoch.isReadOnlyWindowActive()) {
            return group.getWeapons();
        }
        return SnapshotRetry.snapshotWithRetry(group::getWeapons, "武器组武器");
    }

}
