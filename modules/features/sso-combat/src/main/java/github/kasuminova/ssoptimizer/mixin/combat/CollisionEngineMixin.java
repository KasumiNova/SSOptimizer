package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.profiler.Profiler;
import com.fs.starfarer.api.combat.CollisionClass;
import com.fs.starfarer.api.combat.DamagingProjectileAPI;
import com.fs.starfarer.combat.Bounds;
import com.fs.starfarer.combat.CollisionEntity;
import com.fs.starfarer.combat.CollisionGridQuery;
import com.fs.starfarer.combat.CollisionHandler;
import com.fs.starfarer.combat.CollisionType;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatMap;
import com.fs.starfarer.combat.ai.AIUtils;
import com.fs.starfarer.combat.entities.BeamEntity;
import com.fs.starfarer.combat.entities.DamagingExplosion;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.terrain.Planet;
import com.fs.starfarer.combat.systems.Shield;
import com.fs.starfarer.loading.specs.WeaponSlot;
import com.fs.starfarer.prototype.Utils;
import com.fs.util.container.repo.ObjectRepository;
import github.kasuminova.ssoptimizer.common.combat.ai.grid.CollisionGridBvh;
import github.kasuminova.ssoptimizer.common.combat.collision.BoundsFastAccess;
import github.kasuminova.ssoptimizer.common.combat.collision.CollisionBroadPhaseSap;
import github.kasuminova.ssoptimizer.common.combat.collision.CollisionEngineState;
import github.kasuminova.ssoptimizer.common.combat.collision.CollisionGeometry;
import github.kasuminova.ssoptimizer.common.combat.collision.CollisionHandlerTable;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Mixin(targets = "com.fs.starfarer.combat.CollisionEngine", remap = false)
public abstract class CollisionEngineMixin {

    @Unique
    private static final float SSOPTIMIZER_MAP_MARGIN = 1000.0f;

    @Unique
    private static final float SSOPTIMIZER_GRID_CELL_SIZE = 300.0f;

    @Unique
    private static final float SSOPTIMIZER_BEAM_NEAR_DISTANCE = 50.0f;

    @Shadow
    private Map<CollisionType, CollisionHandler> collisionHandlerMap;

    @Shadow
    private Set<CollisionEntity> handledEntities;

    @Shadow
    private @Nullable CollisionGridQuery collisionGrid;

    @Shadow
    private boolean isSameEntity(final @Nullable CollisionEntity entity, final @Nullable Object other) {
        throw new AssertionError();
    }

    @Shadow
    private @Nullable Vector2f getShieldCollisionPoint(final CollisionEntity a, final Shield shieldA,
                                                       final CollisionEntity b, final Shield shieldB) {
        throw new AssertionError();
    }

    @Unique
    private final CollisionEngineState ssoptimizer$collisionState = new CollisionEngineState();

    @Inject(method = "registerHandler", at = @At("RETURN"))
    private void ssoptimizer$onRegisterHandler(final CollisionHandler handler,
                                               final CollisionType type,
                                               final CallbackInfo ci) {
        this.ssoptimizer$collisionState.handlerTable.register(handler, type);
    }

    @Overwrite
    @SuppressWarnings("unchecked")
    public void processCollisions(final ObjectRepository repo, final float dt) {
        final List<BeamEntity> beams = (List<BeamEntity>) (List<?>) repo.getList(BeamEntity.class);
        final List<CollisionEntity> entities = (List<CollisionEntity>) (List<?>) repo.getList(CollisionEntity.class);
        final CollisionEngineState state = this.ssoptimizer$collisionState;

        state.handlerTable.syncIfNeeded(this.collisionHandlerMap);
        final CollisionHandler[] uniqueHandlers = state.handlerTable.uniqueHandlers();
        for (int i = 0; i < uniqueHandlers.length; i++) {
            uniqueHandlers[i].advance(dt);
        }

        this.handledEntities.clear();
        try {
            final int orderedCount = ssoptimizer$partitionActiveEntities(entities);
            if (CollisionGridBvh.isEnabled()) {
                this.collisionGrid = null;
                ssoptimizer$populateSap(orderedCount);
                state.sapActive = true;
            } else {
                final CombatMap map = CombatEngine.getInstance().getCombatMap();
                final CollisionGridQuery grid = new CollisionGridQuery(
                        map.getMinX() - SSOPTIMIZER_MAP_MARGIN,
                        map.getMaxX() + SSOPTIMIZER_MAP_MARGIN,
                        map.getMinY() - SSOPTIMIZER_MAP_MARGIN,
                        map.getMaxY() + SSOPTIMIZER_MAP_MARGIN,
                        SSOPTIMIZER_GRID_CELL_SIZE);
                this.collisionGrid = grid;
                final @Nullable CollisionEntity[] ordered = state.orderedEntities;
                for (int i = 0; i < orderedCount; i++) {
                    final CollisionEntity entity = ordered[i];
                    if (entity == null) {
                        continue;
                    }
                    final float diam = entity.getCollisionRadius() * 2.0f;
                    grid.addObject(entity, entity.getLocation(), diam, diam);
                }
                state.sapActive = false;
            }

            checkBeamCollisions(beams, entities, dt);
            ssoptimizer$checkCollisionsOrdered(orderedCount, dt);
        } finally {
            state.sapActive = false;
            state.sap.clear();
            if (state.orderedCount > 0) {
                Arrays.fill(state.orderedEntities, 0, state.orderedCount, null);
                state.orderedCount = 0;
            }
            state.shieldShips.clear();
            state.otherEntities.clear();
            state.projectiles.clear();
            state.beamCandidates.clear();
            state.candidateIndices.clear();
        }
    }

    @Unique
    private void ssoptimizer$populateSap(final int orderedCount) {
        final CollisionEngineState state = this.ssoptimizer$collisionState;
        final CollisionBroadPhaseSap sap = state.sap;
        sap.beginFrame(orderedCount);
        final @Nullable CollisionEntity[] ordered = state.orderedEntities;
        for (int i = 0; i < orderedCount; i++) {
            final CollisionEntity entity = ordered[i];
            if (entity == null) {
                continue;
            }
            final Vector2f loc = entity.getLocation();
            if (loc == null) {
                continue;
            }
            final float radius = entity.getCollisionRadius();
            final Shield shield = entity.getShield();
            if (shield != null && shield.isOn()) {
                final Vector2f sLoc = shield.getLocation();
                if (sLoc != null) {
                    sap.addEntityCircle(i, loc.x, loc.y, radius, true, sLoc.x, sLoc.y, shield.getRadius());
                    continue;
                }
            }
            sap.addEntityCircle(i, loc.x, loc.y, radius, false, 0.0f, 0.0f, 0.0f);
        }
        sap.build();
    }

    @Unique
    private int ssoptimizer$partitionActiveEntities(final List<CollisionEntity> entities) {
        final CollisionEngineState state = this.ssoptimizer$collisionState;
        final ObjectArrayList<CollisionEntity> shieldShips = state.shieldShips;
        final ObjectArrayList<CollisionEntity> others = state.otherEntities;
        final ObjectArrayList<CollisionEntity> projectiles = state.projectiles;
        shieldShips.clear();
        others.clear();
        projectiles.clear();

        final int total = entities.size();
        for (int i = 0; i < total; i++) {
            final CollisionEntity entity = entities.get(i);
            if (entity.getCollisionClass() == CollisionClass.NONE || entity.isExpired() || entity.isGhost()) {
                continue;
            }
            if (entity instanceof DamagingProjectileAPI) {
                projectiles.add(entity);
            } else if (entity instanceof Ship) {
                if (((Ship) entity).getShield() != null) {
                    shieldShips.add(entity);
                } else {
                    others.add(entity);
                }
            } else {
                others.add(entity);
            }
        }

        final int sCount = shieldShips.size();
        final int oCount = others.size();
        final int pCount = projectiles.size();
        final int count = sCount + oCount + pCount;
        @Nullable CollisionEntity[] ordered = state.orderedEntities;
        if (ordered.length < count) {
            ordered = new @Nullable CollisionEntity[Math.max(count, ordered.length << 1)];
            state.orderedEntities = ordered;
        }
        int pos = 0;
        if (sCount > 0) {
            System.arraycopy(shieldShips.elements(), 0, ordered, pos, sCount);
            pos += sCount;
        }
        if (oCount > 0) {
            System.arraycopy(others.elements(), 0, ordered, pos, oCount);
            pos += oCount;
        }
        if (pCount > 0) {
            System.arraycopy(projectiles.elements(), 0, ordered, pos, pCount);
        }
        state.orderedCount = count;
        return count;
    }

    @Overwrite
    private void checkBeamCollisions(final List<BeamEntity> beams,
                                     final List<CollisionEntity> entities,
                                     final float dt) {
        final int beamCount = beams.size();
        if (beamCount == 0) {
            return;
        }
        final CombatEngine engine = CombatEngine.getInstance();
        final CollisionEngineState state = this.ssoptimizer$collisionState;
        final CollisionHandlerTable handlerTable = state.handlerTable;
        final CollisionBroadPhaseSap sap = state.sapActive ? state.sap : null;
        final CollisionGridQuery grid = this.collisionGrid;
        if (sap == null && grid == null) {
            return;
        }
        final @Nullable CollisionEntity[] ordered = state.orderedEntities;
        final IntArrayList candidateIndices = state.candidateIndices;
        final ObjectArrayList<Object> candidates = state.beamCandidates;
        final Vector2f nearPoint = state.nearPoint;
        final Vector2f hitProbe = state.hitProbe;

        for (int bi = 0; bi < beamCount; bi++) {
            final BeamEntity beam = beams.get(bi);
            if (beam.isGhost()) {
                continue;
            }
            final Vector2f from = beam.getFrom();
            final Vector2f to = beam.getTo();
            final float origToX = to.x;
            final float origToY = to.y;
            final CollisionClass beamClass = beam.getCollisionClass();
            final int beamClassOrd = beamClass == null ? -1 : beamClass.ordinal();
            final Object beamSource = beam.getSource();
            final boolean beamCanInside = beam.canCauseInsideBoundsCollision();

            CollisionEntity closestEntity = null;
            Vector2f closestHit = null;
            CollisionHandler closestHandler = null;
            boolean closestShieldHit = false;

            final int candCount;
            final int @Nullable [] candIndexArr;
            final @Nullable Object @Nullable [] candElements;
            if (sap != null) {
                sap.queryBeamCandidates(
                        from.x, from.y, to.x, to.y, SSOPTIMIZER_BEAM_NEAR_DISTANCE, candidateIndices);
                candCount = candidateIndices.size();
                if (candCount == 0) {
                    continue;
                }
                candIndexArr = candidateIndices.elements();
                candElements = null;
            } else if (grid != null) {
                final float midX = (from.x + to.x) * 0.5f;
                final float midY = (from.y + to.y) * 0.5f;
                final float width = Math.abs(from.x - to.x);
                final float height = Math.abs(from.y - to.y);
                candidates.clear();
                final Iterator<Object> it = grid.getCheckIterator(new Vector2f(midX, midY), width, height);
                while (it.hasNext()) {
                    candidates.add(it.next());
                }
                candCount = candidates.size();
                if (candCount == 0) {
                    continue;
                }
                candIndexArr = null;
                candElements = candidates.elements();
            } else {
                continue;
            }

            ssoptimizer$computeBeamNearPoint(from, to, nearPoint);
            for (int ci = 0; ci < candCount; ci++) {
                final CollisionEntity entity;
                if (candIndexArr != null) {
                    entity = ordered[candIndexArr[ci]];
                } else if (candElements != null) {
                    entity = (CollisionEntity) candElements[ci];
                } else {
                    continue;
                }
                if (entity == null || entity.isGhost() || entity == beamSource || entity.isExpired()) {
                    continue;
                }
                final CollisionEntity entitySource = entity.getSource();
                if (entitySource != null && beamSource == entitySource) {
                    continue;
                }
                if (entity instanceof Planet) {
                    continue;
                }
                final CollisionClass entityClass = entity.getCollisionClass();
                if (beamClassOrd < 0 || entityClass == null) {
                    continue;
                }
                final boolean friendly = engine.areFriendly(beam, entity);
                final CollisionHandler handler = handlerTable.lookup(beamClassOrd, entityClass.ordinal(), friendly);
                if (handler == null) {
                    continue;
                }
                if (isSameEntity(entity, beamSource)) {
                    continue;
                }

                final Shield shield = entity.getShield();
                final boolean shieldOn = shield != null && shield.isOn();
                boolean blockedByShieldInside = false;
                Vector2f hit = null;

                if (shieldOn) {
                    final Vector2f sLoc = shield.getLocation();
                    final float sRad = shield.getRadius();
                    if (CollisionGeometry.segmentCircleIntersection(
                            from.x, from.y, to.x, to.y, sLoc.x, sLoc.y, sRad, hitProbe)) {
                        if (shield.isWithinArc(hitProbe)) {
                            boolean keep = true;
                            if (!beamCanInside) {
                                final float hdx = hitProbe.x - sLoc.x;
                                final float hdy = hitProbe.y - sLoc.y;
                                final float dist = (float) Math.sqrt(hdx * hdx + hdy * hdy) + 2.0f;
                                if (dist < sRad) {
                                    keep = false;
                                }
                                blockedByShieldInside = true;
                            }
                            if (keep) {
                                hit = new Vector2f(hitProbe.x, hitProbe.y);
                            }
                        }
                    }

                    final float fdx = sLoc.x - from.x;
                    final float fdy = sLoc.y - from.y;
                    final float sRadPlus50 = sRad + SSOPTIMIZER_BEAM_NEAR_DISTANCE;
                    if (sRadPlus50 > 0.0f && fdx * fdx + fdy * fdy < sRadPlus50 * sRadPlus50) {
                        final float ndx = sLoc.x - nearPoint.x;
                        final float ndy = sLoc.y - nearPoint.y;
                        if (sRad > 0.0f && ndx * ndx + ndy * ndy < sRad * sRad) {
                            if (shield.isWithinArc(nearPoint) && beamCanInside) {
                                hit = new Vector2f(nearPoint.x, nearPoint.y);
                            } else {
                                hit = null;
                            }
                        }
                    }
                }

                if (hit != null) {
                    if (beam.pierces(entity)) {
                        Profiler.begin("Handling ray response");
                        handler.handleCollision(beam, entity, hit, false, true, dt);
                        Profiler.end();
                    } else {
                        closestHandler = handler;
                        closestHit = hit;
                        closestShieldHit = true;
                        closestEntity = entity;
                        to.set(hit);
                        ssoptimizer$computeBeamNearPoint(from, to, nearPoint);
                    }
                    continue;
                }

                if (!blockedByShieldInside) {
                    final Bounds exactBounds = entity.getExactBounds();
                    final Vector2f loc = entity.getLocation();
                    final float radius = entity.getCollisionRadius();
                    if (exactBounds == null) {
                        if (CollisionGeometry.segmentCircleIntersection(
                                from.x, from.y, to.x, to.y, loc.x, loc.y, radius, hitProbe)) {
                            hit = new Vector2f(hitProbe.x, hitProbe.y);
                        }
                    } else if (CollisionGeometry.segmentCircleIntersection(
                            from.x, from.y, to.x, to.y, loc.x, loc.y, radius, null)) {
                        exactBounds.rotateAndTranslate(entity.getFacing(), loc);
                        hit = getLineBoundsCollisionPoint(from, to, exactBounds);
                        if (hit == null && beamCanInside && isPointInsideBounds(to, exactBounds)) {
                            hit = new Vector2f(to);
                        }
                        if (beamCanInside && isPointInsideBounds(nearPoint, exactBounds)) {
                            hit = new Vector2f(nearPoint.x, nearPoint.y);
                        }
                    }
                }

                if (hit == null) {
                    continue;
                }
                if (beam.pierces(entity)) {
                    Profiler.begin("Handling ray response");
                    handler.handleCollision(beam, entity, hit, false, false, dt);
                    Profiler.end();
                } else {
                    closestHandler = handler;
                    closestHit = hit;
                    closestShieldHit = false;
                    closestEntity = entity;
                    to.set(hit);
                    ssoptimizer$computeBeamNearPoint(from, to, nearPoint);
                }
            }

            if (closestEntity != null && closestHandler != null && closestHit != null) {
                beam.wasShortened(new Vector2f(origToX, origToY), closestHit, closestEntity);
                Profiler.begin("Handling ray response");
                closestHandler.handleCollision(beam, closestEntity, closestHit, false, closestShieldHit, dt);
                Profiler.end();
            }
        }
    }

    @Unique
    private static @Nullable Vector2f ssoptimizer$getShieldSegmentCollisionPoint(final Shield shield,
                                                                                 final Vector2f loc,
                                                                                 final float radius,
                                                                                 final boolean isExplosion) {
        final Vector2f shieldLoc = shield.getLocation();
        final float shieldRadius = shield.getRadius();
        final float dx = shieldLoc.x - loc.x;
        final float dy = shieldLoc.y - loc.y;
        final float sumR = shieldRadius + radius;
        final float distSq = dx * dx + dy * dy;
        if (distSq > sumR * sumR) {
            return null;
        }
        final Vector2f hit;
        if (isExplosion) {
            final float dist = (float) Math.sqrt(distSq);
            final float t = Math.max(dist - shieldRadius, 0.0f) / Math.max(1.0f, dist);
            hit = new Vector2f(loc.x + dx * t, loc.y + dy * t);
        } else {
            hit = new Vector2f(loc.x + dx * radius / sumR, loc.y + dy * radius / sumR);
        }
        return shield.isWithinArc(hit) ? hit : null;
    }

    @Unique
    private static void ssoptimizer$computeBeamNearPoint(final Vector2f from,
                                                         final Vector2f to,
                                                         final Vector2f out) {
        final float dx = to.x - from.x;
        final float dy = to.y - from.y;
        final float lenSq = dx * dx + dy * dy;
        if (lenSq > Float.MIN_VALUE) {
            final float invLen = SSOPTIMIZER_BEAM_NEAR_DISTANCE / (float) Math.sqrt(lenSq);
            out.x = from.x + dx * invLen;
            out.y = from.y + dy * invLen;
        } else {
            out.x = from.x + dx * SSOPTIMIZER_BEAM_NEAR_DISTANCE;
            out.y = from.y + dy * SSOPTIMIZER_BEAM_NEAR_DISTANCE;
        }
    }

    @Overwrite
    private void checkCollisions(final List<CollisionEntity> entities, final float dt) {
        final CollisionEngineState state = this.ssoptimizer$collisionState;
        final boolean builtHere = !state.sapActive && CollisionGridBvh.isEnabled();
        try {
            final int orderedCount = ssoptimizer$partitionActiveEntities(entities);
            if (builtHere) {
                ssoptimizer$populateSap(orderedCount);
                state.sapActive = true;
            }
            ssoptimizer$checkCollisionsOrdered(orderedCount, dt);
        } finally {
            if (builtHere) {
                state.sapActive = false;
                state.sap.clear();
            }
            if (state.orderedCount > 0) {
                Arrays.fill(state.orderedEntities, 0, state.orderedCount, null);
                state.orderedCount = 0;
            }
            state.shieldShips.clear();
            state.otherEntities.clear();
            state.projectiles.clear();
            state.candidateIndices.clear();
        }
    }

    @Unique
    private void ssoptimizer$checkCollisionsOrdered(final int orderedCount, final float dt) {
        if (orderedCount <= 1) {
            return;
        }

        final CollisionEngineState state = this.ssoptimizer$collisionState;
        final @Nullable CollisionEntity[] ordered = state.orderedEntities;
        final CombatEngine engine = CombatEngine.getInstance();
        final CollisionHandlerTable handlerTable = state.handlerTable;
        final CollisionBroadPhaseSap sap = state.sapActive ? state.sap : null;
        final CollisionGridQuery grid = this.collisionGrid;

        for (int i = 0; i < orderedCount; i++) {
            final CollisionEntity entityA = ordered[i];
            if (entityA == null || entityA.isExpired() || entityA.isGhost()) {
                continue;
            }

            final Vector2f locA = entityA.getLocation();
            if (locA == null) {
                continue;
            }
            final float radiusA = entityA.getCollisionRadius();

            if (sap != null) {
                final Shield shieldA = entityA.getShield();
                final boolean shieldOnA = shieldA != null && shieldA.isOn();
                final Vector2f shieldLocA = shieldOnA ? shieldA.getLocation() : null;
                final boolean hasShieldA = shieldOnA && shieldLocA != null;
                final float sx = shieldLocA != null ? shieldLocA.x : 0.0f;
                final float sy = shieldLocA != null ? shieldLocA.y : 0.0f;
                final float sr = hasShieldA ? shieldA.getRadius() : 0.0f;
                if (sap.isCircleWithinRecordedBounds(i, locA.x, locA.y, radiusA, hasShieldA, sx, sy, sr)) {
                    final int firstEdge = sap.firstCandidateEdge(i);
                    if (firstEdge < 0) {
                        continue;
                    }
                    ssoptimizer$processEntityCandidates(
                            entityA, locA, radiusA, ordered, sap, firstEdge, null, 0, null, engine, handlerTable, dt);
                } else {
                    final IntArrayList dynamicCandidates = state.candidateIndices;
                    sap.queryCircleCandidatesAfter(i, locA.x, locA.y, radiusA, hasShieldA, sx, sy, sr, dynamicCandidates);
                    final int dynamicCount = dynamicCandidates.size();
                    if (dynamicCount == 0) {
                        continue;
                    }
                    ssoptimizer$processEntityCandidates(
                            entityA, locA, radiusA, ordered, null, -1,
                            dynamicCandidates.elements(), dynamicCount, null, engine, handlerTable, dt);
                }
            } else if (grid != null) {
                final float diamA = radiusA * 2.0f;
                grid.removeObject(entityA, locA, diamA, diamA);
                final Iterator<Object> it = grid.getCheckIterator(locA, diamA, diamA);
                if (!it.hasNext()) {
                    continue;
                }
                ssoptimizer$processEntityCandidates(
                        entityA, locA, radiusA, ordered, null, -1, null, 0, it, engine, handlerTable, dt);
            }
        }
    }

    @Unique
    private void ssoptimizer$processEntityCandidates(final CollisionEntity entityA,
                                                     Vector2f locA,
                                                     float radiusA,
                                                     final @Nullable CollisionEntity[] ordered,
                                                     final @Nullable CollisionBroadPhaseSap sap,
                                                     int edge,
                                                     final int @Nullable [] dynamicIndices,
                                                     final int dynamicCount,
                                                     final @Nullable Iterator<Object> fallbackIter,
                                                     final CombatEngine engine,
                                                     final CollisionHandlerTable handlerTable,
                                                     final float dt) {
        CollisionClass classA = entityA.getCollisionClass();
        int ordA = classA == null ? -1 : classA.ordinal();
        final Ship shipA = entityA instanceof Ship s ? s : null;
        final boolean isExplosionA = entityA instanceof DamagingExplosion;
        final CollisionEntity sourceA = entityA.getSource();
        final boolean canInsideA = entityA.canCauseInsideBoundsCollision();

        Shield shieldA = entityA.getShield();
        boolean shieldOnA = shieldA != null && shieldA.isOn();
        Vector2f circleLocA = shieldOnA ? shieldA.getLocation() : locA;
        float circleRadA = shieldOnA ? shieldA.getRadius() : radiusA;
        Bounds boundsA = entityA.getExactBounds();

        int dynamicCursor = 0;
        while (true) {
            final CollisionEntity entityB;
            if (sap != null) {
                if (edge < 0) {
                    break;
                }
                entityB = ordered[sap.candidateTarget(edge)];
                edge = sap.nextCandidateEdge(edge);
            } else if (dynamicIndices != null) {
                if (dynamicCursor >= dynamicCount) {
                    break;
                }
                entityB = ordered[dynamicIndices[dynamicCursor++]];
            } else if (fallbackIter != null) {
                if (!fallbackIter.hasNext()) {
                    break;
                }
                entityB = (CollisionEntity) fallbackIter.next();
            } else {
                break;
            }

            if (entityB == null || entityA == entityB || entityB.isExpired() || entityB.isGhost()) {
                continue;
            }
            if (ordA < 0) {
                continue;
            }
            final CollisionClass classB = entityB.getCollisionClass();
            if (classB == null) {
                continue;
            }
            final boolean friendly = engine.areFriendly(entityA, entityB);
            final CollisionHandler handler = handlerTable.lookup(ordA, classB.ordinal(), friendly);
            if (handler == null) {
                continue;
            }

            final boolean isExplosionB = entityB instanceof DamagingExplosion;
            if (!isExplosionA && !isExplosionB) {
                if (isSameEntity(sourceA, entityB) || isSameEntity(entityB.getSource(), entityA)) {
                    continue;
                }
            }

            if (shipA != null && entityB instanceof Ship shipB) {
                final Ship parentA = shipA.getParentStation();
                final WeaponSlot slotA = shipA.getStationSlot();
                final Ship parentB = shipB.getParentStation();
                final WeaponSlot slotB = shipB.getStationSlot();
                if ((parentA == shipB && slotA != null)
                        || (parentB == shipA && slotB != null)
                        || (parentA != null && parentA == parentB && slotA != null && slotB != null)) {
                    continue;
                }
                if (shipA.isDrone() && shipA.getDroneSource() != null
                        && isSameEntity((CollisionEntity) shipA.getDroneSource(), shipB)) {
                    continue;
                }
                if (shipB.isDrone() && shipB.getDroneSource() != null
                        && isSameEntity((CollisionEntity) shipB.getDroneSource(), shipA)) {
                    continue;
                }
            }

            final Shield shieldB = entityB.getShield();
            final boolean shieldOnB = shieldB != null && shieldB.isOn();
            final Vector2f locB = entityB.getLocation();
            final float radiusB = entityB.getCollisionRadius();
            final Vector2f circleLocB = shieldOnB ? shieldB.getLocation() : locB;
            final float circleRadB = shieldOnB ? shieldB.getRadius() : radiusB;

            // 纯标量圆距离初筛，消除无碰撞候选对上的 Vector2f 分配与除法。
            final float dx = circleLocA.x - circleLocB.x;
            final float dy = circleLocA.y - circleLocB.y;
            final float rSum = circleRadA + circleRadB;
            if (dx * dx + dy * dy > rSum * rSum) {
                continue;
            }

            final Bounds boundsB = entityB.getExactBounds();
            if (boundsA != null) {
                boundsA.rotateAndTranslate(entityA.getFacing(), locA);
            }
            if (boundsB != null) {
                boundsB.rotateAndTranslate(entityB.getFacing(), locB);
            }

            Vector2f hit = null;
            boolean shieldHitA = false;
            boolean shieldHitB = false;

            if (shieldOnA && shieldOnB) {
                hit = getShieldCollisionPoint(entityA, shieldA, entityB, shieldB);
                if (hit != null) {
                    shieldHitA = true;
                    shieldHitB = true;
                }
            }
            if (shieldOnA && hit == null) {
                if (boundsB == null) {
                    hit = ssoptimizer$getShieldSegmentCollisionPoint(shieldA, locB, radiusB, isExplosionB);
                } else {
                    hit = getShieldBoundsCollisionPoint(entityA, shieldA, boundsB);
                }
                if (hit != null) {
                    shieldHitA = true;
                }
            }
            if (shieldOnB && hit == null) {
                if (boundsA == null) {
                    hit = ssoptimizer$getShieldSegmentCollisionPoint(shieldB, locA, radiusA, isExplosionA);
                } else {
                    hit = getShieldBoundsCollisionPoint(entityB, shieldB, boundsA);
                }
                if (hit != null) {
                    shieldHitB = true;
                }
            }

            final boolean singleShieldHit = !(shieldHitA && shieldHitB);
            if (hit != null && singleShieldHit
                    && ((shieldOnA && !entityB.canCauseInsideBoundsCollision())
                            || (shieldOnB && !canInsideA))) {
                final Shield hitShield = shieldOnA ? shieldA : shieldB;
                final float sRad = hitShield.getRadius();
                final float closing = AIUtils.getClosingSpeed(entityA, entityB);
                final float dist = Utils.getDistance(hit, hitShield.getLocation()) + 2.0f + dt * closing;
                if (dist < sRad) {
                    continue;
                }
            }

            if (hit != null) {
                Profiler.begin("Handling collidable response");
                handler.handleCollision(entityA, entityB, hit, shieldHitA, shieldHitB, dt);
                Profiler.end();
            } else {
                if (boundsA != null && boundsB != null) {
                    hit = getBoundsIntersectionPoint(boundsA, boundsB);
                    if (hit == null) {
                        if (radiusA < radiusB && canInsideA && isPointInsideBounds(circleLocA, boundsB)) {
                            hit = new Vector2f(circleLocA);
                        } else if (radiusA > radiusB && entityB.canCauseInsideBoundsCollision()
                                && isPointInsideBounds(circleLocB, boundsA)) {
                            hit = new Vector2f(circleLocB);
                        }
                    }
                } else if (boundsA != null) {
                    hit = getClosestPointOnBounds(locB, radiusB, boundsA);
                    if (hit == null && radiusA > radiusB && entityB.canCauseInsideBoundsCollision()
                            && isPointInsideBounds(circleLocB, boundsA)) {
                        hit = new Vector2f(circleLocB);
                    }
                } else if (boundsB != null) {
                    hit = getClosestPointOnBounds(locA, radiusA, boundsB);
                    if (hit == null && radiusA < radiusB && canInsideA
                            && isPointInsideBounds(circleLocA, boundsB)) {
                        hit = new Vector2f(circleLocA);
                    }
                } else {
                    hit = CollisionGeometry.circleContactPoint(locA.x, locA.y, radiusA, locB.x, locB.y, radiusB);
                }

                if (hit == null) {
                    continue;
                }
                Profiler.begin("Handling collidable response");
                handler.handleCollision(entityA, entityB, hit, false, false, dt);
                Profiler.end();
            }

            // 碰撞响应可能使外层实体过期、熄盾或变更碰撞分类，命中后刷新局部变量。
            if (entityA.isExpired() || entityA.isGhost()) {
                break;
            }
            locA = entityA.getLocation();
            radiusA = entityA.getCollisionRadius();
            classA = entityA.getCollisionClass();
            ordA = classA == null ? -1 : classA.ordinal();
            shieldA = entityA.getShield();
            shieldOnA = shieldA != null && shieldA.isOn();
            circleLocA = shieldOnA ? shieldA.getLocation() : locA;
            circleRadA = shieldOnA ? shieldA.getRadius() : radiusA;
            boundsA = entityA.getExactBounds();
        }
    }

    @Overwrite
    public static @Nullable Vector2f getBoundsIntersectionPoint(final @Nullable Bounds b1, final @Nullable Bounds b2) {
        if (b1 == null || b2 == null) {
            return null;
        }
        final BoundsFastAccess fa1 = (BoundsFastAccess) (Object) b1;
        final BoundsFastAccess fa2 = (BoundsFastAccess) (Object) b2;
        if (!fa1.ssoptimizer$ensureWorldSegsReady() || !fa2.ssoptimizer$ensureWorldSegsReady()) {
            return null;
        }
        return CollisionGeometry.getBoundsIntersectionPoint(
                fa1.ssoptimizer$getWorldSegs(), fa1.ssoptimizer$getWorldSegCount(),
                fa1.ssoptimizer$getWorldMinX(), fa1.ssoptimizer$getWorldMinY(),
                fa1.ssoptimizer$getWorldMaxX(), fa1.ssoptimizer$getWorldMaxY(),
                fa2.ssoptimizer$getWorldSegs(), fa2.ssoptimizer$getWorldSegCount(),
                fa2.ssoptimizer$getWorldMinX(), fa2.ssoptimizer$getWorldMinY(),
                fa2.ssoptimizer$getWorldMaxX(), fa2.ssoptimizer$getWorldMaxY());
    }

    @Overwrite
    public static @Nullable Vector2f getLineBoundsCollisionPoint(final Vector2f from,
                                                                 final Vector2f to,
                                                                 final @Nullable Bounds bounds) {
        if (bounds == null) {
            return null;
        }
        final BoundsFastAccess fa = (BoundsFastAccess) (Object) bounds;
        if (!fa.ssoptimizer$ensureWorldSegsReady()) {
            return null;
        }
        return CollisionGeometry.getLineBoundsCollisionPoint(
                from.x, from.y, to.x, to.y,
                fa.ssoptimizer$getWorldSegs(), fa.ssoptimizer$getWorldSegCount(),
                fa.ssoptimizer$getWorldMinX(), fa.ssoptimizer$getWorldMinY(),
                fa.ssoptimizer$getWorldMaxX(), fa.ssoptimizer$getWorldMaxY());
    }

    @Overwrite
    private @Nullable Vector2f getClosestPointOnBounds(final Vector2f point,
                                                       final float maxDist,
                                                       final @Nullable Bounds bounds) {
        if (bounds == null) {
            return null;
        }
        final BoundsFastAccess fa = (BoundsFastAccess) (Object) bounds;
        if (!fa.ssoptimizer$ensureWorldSegsReady()) {
            return null;
        }
        return CollisionGeometry.getClosestPointOnBounds(
                point.x, point.y, maxDist,
                fa.ssoptimizer$getWorldSegs(), fa.ssoptimizer$getWorldSegCount(),
                fa.ssoptimizer$getWorldMinX(), fa.ssoptimizer$getWorldMinY(),
                fa.ssoptimizer$getWorldMaxX(), fa.ssoptimizer$getWorldMaxY());
    }

    @Overwrite
    private @Nullable Vector2f getShieldBoundsCollisionPoint(final CollisionEntity entity,
                                                             final Shield shield,
                                                             final @Nullable Bounds bounds) {
        if (bounds == null) {
            return null;
        }
        final BoundsFastAccess fa = (BoundsFastAccess) (Object) bounds;
        if (!fa.ssoptimizer$ensureWorldSegsReady()) {
            return null;
        }
        final float radius = shield.getRadius();
        if (!(radius > 0.0f)) {
            return null;
        }
        final Vector2f loc = shield.getLocation();
        final float px = loc.x;
        final float py = loc.y;
        if (px + radius < fa.ssoptimizer$getWorldMinX() || px - radius > fa.ssoptimizer$getWorldMaxX()
                || py + radius < fa.ssoptimizer$getWorldMinY() || py - radius > fa.ssoptimizer$getWorldMaxY()) {
            return null;
        }

        final float[] segs = fa.ssoptimizer$getWorldSegs();
        final int end = fa.ssoptimizer$getWorldSegCount() << 2;
        final Vector2f probe = this.ssoptimizer$collisionState.hitProbe;
        boolean found = false;
        float bestDistSq = radius * radius;
        float bestX = 0.0f;
        float bestY = 0.0f;

        for (int i = 0; i < end; i += 4) {
            final float x1 = segs[i];
            final float x2 = segs[i + 2];
            if (x1 < x2) {
                if (px + radius < x1 || px - radius > x2) {
                    continue;
                }
            } else {
                if (px + radius < x2 || px - radius > x1) {
                    continue;
                }
            }
            final float y1 = segs[i + 1];
            final float y2 = segs[i + 3];
            if (y1 < y2) {
                if (py + radius < y1 || py - radius > y2) {
                    continue;
                }
            } else {
                if (py + radius < y2 || py - radius > y1) {
                    continue;
                }
            }

            final float dx = x2 - x1;
            final float dy = y2 - y1;
            final float lenSq = dx * dx + dy * dy;
            if (lenSq == 0.0f) {
                continue;
            }
            float u = ((px - x1) * dx + (py - y1) * dy) / lenSq;
            if (u < 0.0f) {
                u = 0.0f;
            } else if (u > 1.0f) {
                u = 1.0f;
            }
            final float cx = x1 + u * dx;
            final float cy = y1 + u * dy;
            final float ddx = cx - px;
            final float ddy = cy - py;
            final float distSq = ddx * ddx + ddy * ddy;
            if (distSq < bestDistSq) {
                probe.set(cx, cy);
                if (shield.isWithinArc(probe)) {
                    bestDistSq = distSq;
                    bestX = cx;
                    bestY = cy;
                    found = true;
                }
            }
        }
        return found ? new Vector2f(bestX, bestY) : null;
    }

    @Overwrite
    public static boolean isPointInsideBounds(final Vector2f point, final @Nullable Bounds bounds) {
        if (bounds == null) {
            return false;
        }
        final BoundsFastAccess fa = (BoundsFastAccess) (Object) bounds;
        if (!fa.ssoptimizer$ensureWorldSegsReady()) {
            return false;
        }
        return CollisionGeometry.isPointInsideBounds(
                point.x, point.y,
                fa.ssoptimizer$getWorldSegs(), fa.ssoptimizer$getWorldSegCount(),
                fa.ssoptimizer$getWorldMinX(), fa.ssoptimizer$getWorldMinY(),
                fa.ssoptimizer$getWorldMaxX(), fa.ssoptimizer$getWorldMaxY());
    }

}
