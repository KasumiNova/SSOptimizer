package github.kasuminova.ssoptimizer.mixin.ai;

import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.combat.DamagingProjectileAPI;
import com.fs.starfarer.api.combat.EmpArcEntityAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.combat.Bounds;
import com.fs.starfarer.combat.CollisionEngine;
import com.fs.starfarer.combat.CollisionGridQuery;
import com.fs.starfarer.combat.CollisionHandlerImpl;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatMap;
import com.fs.starfarer.combat.ai.AI;
import com.fs.starfarer.combat.entities.BallisticProjectile;
import com.fs.starfarer.combat.entities.Missile;
import com.fs.starfarer.combat.entities.MovingRay;
import com.fs.starfarer.combat.entities.PlasmaShot;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.systems.WeaponGroup;
import com.fs.starfarer.util.InputEventList;
import github.kasuminova.ssoptimizer.common.combat.ai.AiPhaseCacheEpoch;
import github.kasuminova.ssoptimizer.common.combat.ai.AutofireBatchRunner;
import github.kasuminova.ssoptimizer.common.combat.ai.BlockingShipsSnapshot;
import github.kasuminova.ssoptimizer.common.combat.ai.CombatEngineAiGridAccess;
import github.kasuminova.ssoptimizer.common.combat.ai.CombatEngineAiState;
import github.kasuminova.ssoptimizer.common.combat.ai.ModAiParallelBridge;
import github.kasuminova.ssoptimizer.common.combat.ai.ParallelAiDispatcher;
import github.kasuminova.ssoptimizer.common.combat.ai.grid.CollisionGridBvh;
import github.kasuminova.ssoptimizer.common.combat.ai.grid.CollisionGridBvhAccess;
import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 并行调度主 AI 循环与 fast-time 切片（AI + 自动开火），
 * 并在 {@code recreateAiGridsIfNeeded} 中顺带维护仅含投射物/射线的专用网格 {@code incomingDamageGrid}。
 * {@code customData} 使用同步 {@link LinkedHashMap}，保留模组依赖的空键和空值语义。
 */
@Mixin(targets = GameClassNames.COMBAT_ENGINE_DOTTED)
public abstract class CombatEngineAiParallelMixin implements CombatEngineAiGridAccess {

    @Shadow(remap = false)
    private Map<String, Object> customData;

    @Shadow(remap = false)
    private CombatMap combatMap;

    @Shadow(remap = false)
    private CollisionGridQuery allObjectGrid;

    @Shadow(remap = false)
    private CollisionGridQuery shipGrid;

    @Shadow(remap = false)
    private CollisionGridQuery missileGrid;

    @Shadow(remap = false)
    private CollisionGridQuery asteroidGrid;

    @Shadow(remap = false)
    private CollisionEngine collisionChecker;

    @Shadow(remap = false)
    protected abstract void recreateAiGridsIfNeeded();

    @Shadow(remap = false)
    public abstract void setInFastTimeAdvance(boolean inFastTimeAdvance);

    @Shadow(remap = false)
    public abstract Ship getPlayerShip();

    @Shadow(remap = false)
    public abstract void updateStationModuleLocations(ShipAPI ship);

    @Shadow(remap = false)
    public abstract void removeObject(Object object);

    @Unique
    private final CombatEngineAiState ssoptimizer$aiState = new CombatEngineAiState();

    @Inject(method = "<init>", at = @At("RETURN"), remap = false)
    private void ssoptimizer$concurrentCustomData(final CallbackInfo ci) {
        this.customData = Collections.synchronizedMap(new LinkedHashMap<>(this.customData));
    }

    @Inject(method = "resetAiGrids", at = @At("HEAD"), remap = false)
    private void ssoptimizer$recycleAiGridsBeforeReset(final CallbackInfo ci) {
        ssoptimizer$recycleGridIfBvh(this.allObjectGrid);
        ssoptimizer$recycleGridIfBvh(this.shipGrid);
        ssoptimizer$recycleGridIfBvh(this.ssoptimizer$aiState.incomingDamageGrid);
        ssoptimizer$recycleGridIfBvh(this.missileGrid);
        ssoptimizer$recycleGridIfBvh(this.asteroidGrid);
    }

    @Inject(method = "resetAiGrids", at = @At("RETURN"), remap = false)
    private void ssoptimizer$resetIncomingDamageGrid(final CallbackInfo ci) {
        final CombatEngineAiState state = this.ssoptimizer$aiState;
        state.incomingDamageGrid = null;
        state.maxShipCollisionRadius = 0.0f;
    }

    @Inject(method = "destroyInstance", at = @At("RETURN"), remap = false)
    private static void ssoptimizer$clearBvhStoragePoolOnDestroy(final CallbackInfo ci) {
        CollisionGridBvh.clearThreadLocalPool();
    }

    @Unique
    private static void ssoptimizer$recycleGridIfBvh(final @Nullable CollisionGridQuery grid) {
        if (grid instanceof CollisionGridBvhAccess access) {
            access.ssoptimizer$recycleForReuse();
        }
    }

    @Redirect(
            method = "recreateAiGridsIfNeeded",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/combat/CollisionGridQuery;addObject(Ljava/lang/Object;Lorg/lwjgl/util/vector/Vector2f;FF)V"
            ),
            remap = false
    )
    private void ssoptimizer$populateIncomingDamageGrid(final CollisionGridQuery grid,
                                                        final Object obj,
                                                        final Vector2f loc,
                                                        final float w,
                                                        final float h) {
        grid.addObject(obj, loc, w, h);
        if (grid != this.allObjectGrid) {
            return;
        }
        if (obj instanceof Ship ship) {
            final float r = ship.getCollisionRadius();
            final CombatEngineAiState state = this.ssoptimizer$aiState;
            if (r > state.maxShipCollisionRadius) {
                state.maxShipCollisionRadius = r;
            }
            return;
        }
        if (obj instanceof Missile
                || obj instanceof BallisticProjectile
                || obj instanceof PlasmaShot
                || obj instanceof MovingRay) {
            ssoptimizer$ensureIncomingDamageGridAllocated().addObject(obj, loc, w, h);
        }
    }

    @Inject(method = "recreateAiGridsIfNeeded", at = @At("RETURN"), remap = false)
    private void ssoptimizer$finishIncomingDamageGrid(final CallbackInfo ci) {
        if (this.allObjectGrid != null && this.ssoptimizer$aiState.incomingDamageGrid == null) {
            ssoptimizer$ensureIncomingDamageGridAllocated();
        }
    }

    @Unique
    private CollisionGridQuery ssoptimizer$ensureIncomingDamageGridAllocated() {
        final CombatEngineAiState state = this.ssoptimizer$aiState;
        CollisionGridQuery grid = state.incomingDamageGrid;
        if (grid == null) {
            final float minX = this.combatMap.getMinX() - 1000.0f;
            final float maxX = this.combatMap.getMaxX() + 1000.0f;
            final float minY = this.combatMap.getMinY() - 1000.0f;
            final float maxY = this.combatMap.getMaxY() + 1000.0f;
            grid = new CollisionGridQuery(minX, maxX, minY, maxY, 300.0f);
            state.incomingDamageGrid = grid;
        }
        return grid;
    }

    @Override
    public @Nullable CollisionGridQuery ssoptimizer$getIncomingDamageGrid() {
        this.recreateAiGridsIfNeeded();
        return this.ssoptimizer$aiState.incomingDamageGrid;
    }

    @Override
    public float ssoptimizer$getMaxShipCollisionRadius() {
        return this.ssoptimizer$aiState.maxShipCollisionRadius;
    }

    @Override
    public void ssoptimizer$prebuildAiGrids() {
        ssoptimizer$ensureGridBuilt(this.allObjectGrid);
        ssoptimizer$ensureGridBuilt(this.shipGrid);
        ssoptimizer$ensureGridBuilt(this.missileGrid);
        ssoptimizer$ensureGridBuilt(this.asteroidGrid);
        ssoptimizer$ensureGridBuilt(this.ssoptimizer$aiState.incomingDamageGrid);
    }

    @Unique
    private static void ssoptimizer$ensureGridBuilt(final @Nullable CollisionGridQuery grid) {
        if (grid instanceof CollisionGridBvhAccess access) {
            access.ssoptimizer$ensureBuilt();
        }
    }

    @Inject(method = "advanceInner", at = @At("HEAD"), remap = false)
    private void ssoptimizer$captureAdvanceAmount(final float amount,
                                                  final InputEventList inputEvents,
                                                  final CallbackInfo ci) {
        final CombatEngineAiState state = this.ssoptimizer$aiState;
        state.currentAdvanceAmount = amount;
        state.playerBlockedCommands = null;
        state.playerCommands = null;
        state.fastTimePass = 1.0f;
    }

    @Inject(method = "advanceInner", at = @At("RETURN"), remap = false)
    private void ssoptimizer$quiesceWorkersAfterAdvance(final float amount,
                                                        final InputEventList inputEvents,
                                                        final CallbackInfo ci) {
        SharedFrameWorkers.quiesce();
    }

    @Redirect(
            method = "advanceInner",
            at = @At(value = "INVOKE", target = "Lcom/fs/starfarer/combat/ai/AI;advance(F)V"),
            slice = @Slice(to = @At(value = "CONSTANT", args = "stringValue=Advancing entities")),
            remap = false
    )
    private void ssoptimizer$dispatchAiAdvance(final AI ai, final float amount) {
        ParallelAiDispatcher.dispatch(ai, amount);
    }

    @Inject(
            method = "advanceInner",
            at = @At(value = "CONSTANT", args = "stringValue=Advancing entities"),
            remap = false
    )
    private void ssoptimizer$awaitAiTasks(final float amount,
                                          final InputEventList inputEvents,
                                          final CallbackInfo ci) {
        final CombatEngine engine = (CombatEngine) (Object) this;
        BlockingShipsSnapshot.prepareForParallelAi(engine);
        this.ssoptimizer$prebuildAiGrids();
        try {
            ParallelAiDispatcher.awaitAll();
        } finally {
            BlockingShipsSnapshot.clear();
        }
        AutofireBatchRunner.collectAndCompute(engine, amount);
    }

    @SuppressWarnings("unchecked")
    @Redirect(
            method = "advanceInner",
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/util/EnumSet;copyOf(Ljava/util/EnumSet;)Ljava/util/EnumSet;"
            ),
            slice = @Slice(
                    from = @At(value = "CONSTANT", args = "stringValue=Advancing entities"),
                    to = @At(value = "CONSTANT", args = "stringValue=Advancing fast-time ships")
            ),
            remap = false
    )
    private EnumSet ssoptimizer$capturePlayerBlockedCommands(final EnumSet blocked) {
        final EnumSet copy = EnumSet.copyOf(blocked);
        this.ssoptimizer$aiState.playerBlockedCommands = copy;
        return copy;
    }

    @SuppressWarnings("unchecked")
    @Redirect(
            method = "advanceInner",
            at = @At(value = "NEW", target = "()Ljava/util/ArrayList;"),
            slice = @Slice(
                    from = @At(value = "CONSTANT", args = "stringValue=Advancing entities"),
                    to = @At(value = "CONSTANT", args = "stringValue=Advancing fast-time ships")
            ),
            remap = false
    )
    private ArrayList ssoptimizer$capturePlayerCommands() {
        final ArrayList list = new ArrayList();
        this.ssoptimizer$aiState.playerCommands = list;
        return list;
    }

    @Redirect(
            method = "advanceInner",
            at = @At(value = "INVOKE", target = "Lcom/fs/starfarer/combat/CombatEngine;setInFastTimeAdvance(Z)V"),
            slice = @Slice(
                    from = @At(value = "CONSTANT", args = "stringValue=Advancing fast-time ships"),
                    to = @At(value = "CONSTANT", args = "stringValue=Advancing fighter wings")
            ),
            remap = false
    )
    private void ssoptimizer$trackFastTimeBounds(final CombatEngine self, final boolean active) {
        self.setInFastTimeAdvance(active);
        final CombatEngineAiState state = this.ssoptimizer$aiState;
        if (active) {
            state.fastTimePass = 1.0f;
        } else {
            state.playerBlockedCommands = null;
            state.playerCommands = null;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Redirect(
            method = "advanceInner",
            at = @At(value = "NEW", target = "(Ljava/util/Collection;)Ljava/util/ArrayList;"),
            slice = @Slice(
                    from = @At(value = "CONSTANT", args = "stringValue=Advancing fast-time ships"),
                    to = @At(value = "CONSTANT", args = "stringValue=Advancing fighter wings")
            ),
            remap = false
    )
    private ArrayList ssoptimizer$advanceFastTimeSliceParallel(final Collection fastTimeShipsCol) {
        final CombatEngineAiState state = this.ssoptimizer$aiState;
        final float pass = state.fastTimePass;
        state.fastTimePass = pass + 1.0f;
        if (!(fastTimeShipsCol instanceof List fastTimeShips) || fastTimeShips.isEmpty()) {
            return CombatEngineAiState.EMPTY_SHIP_LIST;
        }

        final CombatEngine engine = (CombatEngine) (Object) this;
        final float amount = state.currentAdvanceAmount;
        final int snapCount = fastTimeShips.size();
        if (state.fastTimeSnapshot.length < snapCount) {
            state.fastTimeSnapshot = new @Nullable Ship[Math.max(snapCount, state.fastTimeSnapshot.length * 2)];
        }
        for (int i = 0; i < snapCount; i++) {
            state.fastTimeSnapshot[i] = (Ship) fastTimeShips.get(i);
        }

        if (state.fastTimeSliceShips.length < snapCount) {
            final int nextCap = Math.max(snapCount, state.fastTimeSliceShips.length * 2);
            state.fastTimeSliceShips = new @Nullable Ship[nextCap];
            state.fastTimeSliceAmounts = new float[nextCap];
        }

        final CollisionHandlerImpl rtcHandler = this.collisionChecker.getRtcHandler();
        int sliceCount = 0;
        int aiShipCount = 0;
        boolean hasMultiAutofireGroupShip = false;

        for (int i = 0; i < snapCount; i++) {
            final Ship ship = state.fastTimeSnapshot[i];
            state.fastTimeSnapshot[i] = null;
            if (ship == null) {
                continue;
            }

            ssoptimizer$refreshShipInAiGrids(ship);
            final Ship shipTarget = ship.getShipTarget();
            if (shipTarget != null) {
                ssoptimizer$refreshShipInAiGrids(shipTarget);
            }

            float rem = ship.getStats().getTimeMult().getModifiedValue() - pass;
            if (rem <= 0.0f) {
                fastTimeShips.remove(ship);
                continue;
            }
            if (rem > 1.0f) {
                rem = 1.0f;
            }

            final float sliceAmount = amount * rem;
            if (rtcHandler.isCollidable(ship)) {
                rtcHandler.nudgeEntity(ship, sliceAmount);
            }

            final Vector2f vel = ship.getVelocity();
            if (ship.getStationSlot() != null) {
                vel.set(0.0f, 0.0f);
            }
            final float speed = vel.length();
            if (speed >= 600.0f) {
                vel.scale(600.0f / speed);
            }

            final Vector2f loc = ship.getLocation();
            loc.x += vel.x * sliceAmount;
            loc.y += vel.y * sliceAmount;

            final float dFacing = ship.getAngularVelocity() * sliceAmount;
            ship.setFacing(ship.getFacing() + dFacing);

            if (ship.isStation() || ship.isShipWithModules() || !ship.getChildModules().isEmpty()) {
                this.updateStationModuleLocations(ship);
            }

            final Bounds exactBounds = ship.getExactBounds();
            if (exactBounds != null) {
                exactBounds.rotateAndTranslate(ship.getFacing(), ship.getLocation());
            }

            state.fastTimeSliceShips[sliceCount] = ship;
            state.fastTimeSliceAmounts[sliceCount] = sliceAmount;
            sliceCount++;

            if (ship.getAI() != null) {
                aiShipCount++;
            }
            if (!hasMultiAutofireGroupShip && ssoptimizer$countAutofireGroups(ship) >= 2) {
                hasMultiAutofireGroupShip = true;
            }
        }

        if (sliceCount == 0) {
            return CombatEngineAiState.EMPTY_SHIP_LIST;
        }

        AiPhaseCacheEpoch.invalidate();

        final boolean useParallel = sliceCount >= 2 || hasMultiAutofireGroupShip;
        if (useParallel) {
            BlockingShipsSnapshot.prepareForParallelAi(engine);
            this.ssoptimizer$prebuildAiGrids();
            try {
                if (aiShipCount > 0) {
                    for (int i = 0; i < sliceCount; i++) {
                        final Ship sliceShip = state.fastTimeSliceShips[i];
                        final AI ai = sliceShip != null ? sliceShip.getAI() : null;
                        if (ai != null) {
                            ParallelAiDispatcher.dispatch(ai, state.fastTimeSliceAmounts[i]);
                        }
                    }
                    ParallelAiDispatcher.awaitAll();
                }
            } finally {
                BlockingShipsSnapshot.clear();
            }
            AutofireBatchRunner.collectAndComputeSubset(
                    engine, state.fastTimeSliceShips, state.fastTimeSliceAmounts, sliceCount);
        } else {
            AutofireBatchRunner.invalidateCurrentEpoch();
            final Ship firstShip = state.fastTimeSliceShips[0];
            final AI ai = firstShip != null ? firstShip.getAI() : null;
            if (ai != null) {
                ai.advance(state.fastTimeSliceAmounts[0]);
            }
        }

        final Ship playerShip = this.getPlayerShip();
        for (int i = 0; i < sliceCount; i++) {
            final Ship ship = state.fastTimeSliceShips[i];
            final float sliceAmount = state.fastTimeSliceAmounts[i];
            state.fastTimeSliceShips[i] = null;
            if (ship == null) {
                continue;
            }

            if (ship.getAI() == null && ship == playerShip) {
                ssoptimizer$restorePlayerCommands(ship);
            }
            ship.advance(sliceAmount);
            if (ship.isExpired()) {
                this.removeObject(ship);
                fastTimeShips.remove(ship);
            }
        }

        return CombatEngineAiState.EMPTY_SHIP_LIST;
    }

    @Unique
    private void ssoptimizer$refreshShipInAiGrids(final Ship ship) {
        final float size = ship.getCollisionRadius() * 2.0f;
        final Vector2f loc = ship.getLocation();
        if (!((CollisionGridBvhAccess) this.allObjectGrid).ssoptimizer$updateObjectIfBvh(ship, loc.x, loc.y, size, size)) {
            final float removeSize = size * 2.0f;
            this.allObjectGrid.removeObject(ship, loc, removeSize, removeSize);
            this.allObjectGrid.addObject(ship, loc, size, size);
        }
        if (!((CollisionGridBvhAccess) this.shipGrid).ssoptimizer$updateObjectIfBvh(ship, loc.x, loc.y, size, size)) {
            final float removeSize = size * 2.0f;
            this.shipGrid.removeObject(ship, loc, removeSize, removeSize);
            this.shipGrid.addObject(ship, loc, size, size);
        }
    }

    @Unique
    private static int ssoptimizer$countAutofireGroups(final Ship ship) {
        final List<WeaponGroup> groups = ship.getGroups();
        if (groups == null) {
            return 0;
        }
        int count = 0;
        for (int i = 0, n = groups.size(); i < n; i++) {
            final WeaponGroup group = groups.get(i);
            if (group != null && group.isAutofiring()) {
                count++;
                if (count >= 2) {
                    return count;
                }
            }
        }
        return count;
    }

    @Unique
    private void ssoptimizer$restorePlayerCommands(final Ship ship) {
        final CombatEngineAiState state = this.ssoptimizer$aiState;
        final EnumSet<Ship.ShipCommand> blockedSnapshot = state.playerBlockedCommands;
        if (blockedSnapshot != null) {
            final EnumSet<Ship.ShipCommand> targetBlocked = ship.getBlockedCommands();
            for (final Ship.ShipCommand cmd : blockedSnapshot) {
                if (!targetBlocked.contains(cmd)) {
                    targetBlocked.add(cmd);
                }
            }
        }
        final ArrayList<Ship.ShipCommandItem> cmdSnapshot = state.playerCommands;
        if (cmdSnapshot != null) {
            final List<Ship.ShipCommandItem> targetCmds = ship.getCommands();
            for (int i = 0, n = cmdSnapshot.size(); i < n; i++) {
                final Ship.ShipCommandItem item = cmdSnapshot.get(i);
                if (!targetCmds.contains(item)) {
                    targetCmds.add(item);
                }
            }
        }
    }

    @Inject(
            method = {
                    "addObject(Ljava/lang/Object;)V",
                    "removeObject(Ljava/lang/Object;)V",
                    "addEntity(Lcom/fs/starfarer/api/combat/CombatEntityAPI;)V",
                    "addPlugin(Lcom/fs/starfarer/api/combat/EveryFrameCombatPlugin;)V",
                    "spawnExplosion(Lorg/lwjgl/util/vector/Vector2f;Lorg/lwjgl/util/vector/Vector2f;Ljava/awt/Color;FF)V"
            },
            at = @At("HEAD"),
            remap = false
    )
    private void ssoptimizer$probeUnsafeVoidMutation(final CallbackInfo ci) {
        if (ModAiParallelBridge.isProbingOutsideVanillaAi()) {
            ModAiParallelBridge.markProbeUnsafe();
        }
    }

    @Inject(
            method = {
                    "addLayeredRenderingPlugin(Lcom/fs/starfarer/api/combat/CombatLayeredRenderingPlugin;)Lcom/fs/starfarer/api/combat/CombatEntityAPI;",
                    "spawnProjectile(Lcom/fs/starfarer/api/combat/ShipAPI;Lcom/fs/starfarer/api/combat/WeaponAPI;Ljava/lang/String;Lorg/lwjgl/util/vector/Vector2f;FLorg/lwjgl/util/vector/Vector2f;)Lcom/fs/starfarer/api/combat/CombatEntityAPI;",
                    "spawnProjectile(Lcom/fs/starfarer/api/combat/ShipAPI;Lcom/fs/starfarer/api/combat/WeaponAPI;Ljava/lang/String;Ljava/lang/String;Lorg/lwjgl/util/vector/Vector2f;FLorg/lwjgl/util/vector/Vector2f;)Lcom/fs/starfarer/api/combat/CombatEntityAPI;"
            },
            at = @At("HEAD"),
            remap = false
    )
    private void ssoptimizer$probeUnsafeEntityMutation(final CallbackInfoReturnable<CombatEntityAPI> cir) {
        if (ModAiParallelBridge.isProbingOutsideVanillaAi()) {
            ModAiParallelBridge.markProbeUnsafe();
        }
    }

    @Inject(
            method = {
                    "spawnEmpArc(Lcom/fs/starfarer/api/combat/ShipAPI;Lorg/lwjgl/util/vector/Vector2f;Lcom/fs/starfarer/api/combat/CombatEntityAPI;Lcom/fs/starfarer/api/combat/CombatEntityAPI;Lcom/fs/starfarer/api/combat/DamageType;FFFLjava/lang/String;FLjava/awt/Color;Ljava/awt/Color;)Lcom/fs/starfarer/api/combat/EmpArcEntityAPI;",
                    "spawnEmpArc(Lcom/fs/starfarer/api/combat/ShipAPI;Lorg/lwjgl/util/vector/Vector2f;Lcom/fs/starfarer/api/combat/CombatEntityAPI;Lcom/fs/starfarer/api/combat/CombatEntityAPI;Lcom/fs/starfarer/api/combat/DamageType;FFFLjava/lang/String;FLjava/awt/Color;Ljava/awt/Color;Lcom/fs/starfarer/api/combat/EmpArcEntityAPI$EmpArcParams;)Lcom/fs/starfarer/api/combat/EmpArcEntityAPI;",
                    "spawnEmpArcPierceShields(Lcom/fs/starfarer/api/combat/ShipAPI;Lorg/lwjgl/util/vector/Vector2f;Lcom/fs/starfarer/api/combat/CombatEntityAPI;Lcom/fs/starfarer/api/combat/CombatEntityAPI;Lcom/fs/starfarer/api/combat/DamageType;FFFLjava/lang/String;FLjava/awt/Color;Ljava/awt/Color;)Lcom/fs/starfarer/api/combat/EmpArcEntityAPI;",
                    "spawnEmpArcPierceShields(Lcom/fs/starfarer/api/combat/ShipAPI;Lorg/lwjgl/util/vector/Vector2f;Lcom/fs/starfarer/api/combat/CombatEntityAPI;Lcom/fs/starfarer/api/combat/CombatEntityAPI;Lcom/fs/starfarer/api/combat/DamageType;FFFLjava/lang/String;FLjava/awt/Color;Ljava/awt/Color;Lcom/fs/starfarer/api/combat/EmpArcEntityAPI$EmpArcParams;)Lcom/fs/starfarer/api/combat/EmpArcEntityAPI;",
                    "spawnEmpArcVisual(Lorg/lwjgl/util/vector/Vector2f;Lcom/fs/starfarer/api/combat/CombatEntityAPI;Lorg/lwjgl/util/vector/Vector2f;Lcom/fs/starfarer/api/combat/CombatEntityAPI;FLjava/awt/Color;Ljava/awt/Color;)Lcom/fs/starfarer/api/combat/EmpArcEntityAPI;",
                    "spawnEmpArcVisual(Lorg/lwjgl/util/vector/Vector2f;Lcom/fs/starfarer/api/combat/CombatEntityAPI;Lorg/lwjgl/util/vector/Vector2f;Lcom/fs/starfarer/api/combat/CombatEntityAPI;FLjava/awt/Color;Ljava/awt/Color;Lcom/fs/starfarer/api/combat/EmpArcEntityAPI$EmpArcParams;)Lcom/fs/starfarer/api/combat/EmpArcEntityAPI;"
            },
            at = @At("HEAD"),
            remap = false
    )
    private void ssoptimizer$probeUnsafeEmpArcMutation(final CallbackInfoReturnable<EmpArcEntityAPI> cir) {
        if (ModAiParallelBridge.isProbingOutsideVanillaAi()) {
            ModAiParallelBridge.markProbeUnsafe();
        }
    }

    @Inject(
            method = {
                    "spawnDamagingExplosion(Lcom/fs/starfarer/api/loading/DamagingExplosionSpec;Lcom/fs/starfarer/api/combat/ShipAPI;Lorg/lwjgl/util/vector/Vector2f;)Lcom/fs/starfarer/api/combat/DamagingProjectileAPI;",
                    "spawnDamagingExplosion(Lcom/fs/starfarer/api/loading/DamagingExplosionSpec;Lcom/fs/starfarer/api/combat/ShipAPI;Lorg/lwjgl/util/vector/Vector2f;Z)Lcom/fs/starfarer/api/combat/DamagingProjectileAPI;"
            },
            at = @At("HEAD"),
            remap = false
    )
    private void ssoptimizer$probeUnsafeExplosionMutation(final CallbackInfoReturnable<DamagingProjectileAPI> cir) {
        if (ModAiParallelBridge.isProbingOutsideVanillaAi()) {
            ModAiParallelBridge.markProbeUnsafe();
        }
    }

}
