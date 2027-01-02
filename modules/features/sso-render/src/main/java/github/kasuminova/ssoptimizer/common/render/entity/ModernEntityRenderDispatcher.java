package github.kasuminova.ssoptimizer.common.render.entity;

import com.fs.graphics.FrameBufferObject;
import com.fs.graphics.LayeredRenderable;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.combat.entities.BallisticProjectile;
import com.fs.starfarer.combat.entities.BattleObjective;
import com.fs.starfarer.combat.entities.BattlefieldWaypoint;
import com.fs.starfarer.combat.entities.BeamWeaponRay;
import com.fs.starfarer.combat.entities.Billboard;
import com.fs.starfarer.combat.entities.CustomCombatEntity;
import com.fs.starfarer.combat.entities.DamagingExplosion;
import com.fs.starfarer.combat.entities.Missile;
import com.fs.starfarer.combat.entities.MovingRay;
import com.fs.starfarer.combat.entities.PlasmaShot;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.terrain.Asteroid;
import com.fs.starfarer.combat.entities.terrain.Planet;
import com.fs.starfarer.combat.systems.EmpArcEntity;
import com.fs.starfarer.combat.systems.EmpArcVisual;
import com.fs.starfarer.combat.systems.Flare;
import com.fs.starfarer.combat.systems.ShipSystemBase;
import com.fs.starfarer.settings.StarfarerSettings;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.parallel.CommandEncoderPool;
import github.kasuminova.ssoptimizer.bootstrap.ServiceRegistry;
import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.common.render.list.RetainedListManager;
import github.kasuminova.ssoptimizer.common.render.warroom.WarroomTaskLineBatch;
import github.kasuminova.ssoptimizer.common.runtime.LayeredRendererDirtyFlusher;
import github.kasuminova.ssoptimizer.common.runtime.ProfilerStateTracker;
import github.kasuminova.ssoptimizer.common.runtime.ResidentTextureLookup;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ShipAccessor;
import github.kasuminova.stride.JobScheduler;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 战斗图层跨层强屏障调度器：
 * 在主线程按图层顺序扫描实体，遇到第三方插件或跨层系统渲染器作为强屏障切分，
 * 区间内利用 Stride {@code executeWithCallerWork} 将现代并行编码与安全串行实体重叠执行，
 * 并严格按原始槽位顺序提交 {@link CommandSegment}。
 */
public final class ModernEntityRenderDispatcher {

    private static final Logger LOGGER = Logger.getLogger(ModernEntityRenderDispatcher.class);

    private static final CombatEngineLayers[] ALL_LAYERS = CombatEngineLayers.values();

    private static final int MIN_PARALLEL_DISPATCH_WEIGHT = 256;
    private static final int MIN_OVERLAP_PARALLEL_WEIGHT  = 128;

    private static final long       ERROR_LOG_COOLDOWN_NANOS = 5_000_000_000L;
    private static final AtomicLong LAST_ERROR_LOG_NANOS     = new AtomicLong();

    private static volatile boolean enabled = SsoConfig.getBoolean(SsoConfigSchema.RENDER_MODERN_ENTITY_PARALLEL);

    // 仅主渲染线程使用的复用工作区。
    private static boolean activeOnMainThread;

    private static volatile @Nullable Thread statsOwnerThread;

    private static final ModernEntityPlan       PLAN        = new ModernEntityPlan();
    private static final EntityRenderFrameStats FRAME_STATS = new EntityRenderFrameStats();

    private static @Nullable CommandSegment[] slotSegments;
    private static @Nullable String[]         slotFallbackReasons;

    private static boolean[] slotNeedsFallback = new boolean[128];

    static {
        slotSegments = new CommandSegment[128];
        slotFallbackReasons = new String[128];
        SsoConfig.addChangeListener(cfg -> enabled = cfg.getBoolean(SsoConfigSchema.RENDER_MODERN_ENTITY_PARALLEL));
        GameFrameTelemetry.addFrameEndHook(ModernEntityRenderDispatcher::flushPendingFrameStats);
    }

    private ModernEntityRenderDispatcher() {
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static boolean canInterceptCombatLayers(final @Nullable Class<?> layerEnumClass, final @Nullable Object viewport) {
        if (!enabled || activeOnMainThread) {
            return false;
        }
        if (layerEnumClass != CombatEngineLayers.class || !(viewport instanceof CombatViewport)) {
            return false;
        }
        if (BridgeSupport.installedQueue() == null
                || !BridgeSupport.isMainRecordingThread()
                || BridgeSupport.isCapturingSerialSegment()) {
            return false;
        }
        if (ProfilerStateTracker.isProfilerEnabled()
                || RetainedListManager.isRecordingList()
                || BridgeSupport.isCompilingDisplayList()
                || WarroomTaskLineBatch.isCollecting()
                || FrameBufferObject.renderingToFbo
                || StarfarerSettings.isDevMode()) {
            return false;
        }
        return CombatEngine.getInstance() != null;
    }

    public static void renderExcluding(final Object layeredRenderer,
                                       final Map<?, ?> layersMap,
                                       final CombatViewport viewport,
                                       final @Nullable CombatEngineLayers @Nullable [] excluded) {
        int excludedMask = 0;
        if (excluded != null) {
            for (final CombatEngineLayers layer : excluded) {
                if (layer != null) {
                    excludedMask |= (1 << layer.ordinal());
                }
            }
        }
        renderLayersMask(layeredRenderer, layersMap, viewport, ~excludedMask);
    }

    public static void renderOnly(final Object layeredRenderer,
                                  final Map<?, ?> layersMap,
                                  final CombatViewport viewport,
                                  final @Nullable CombatEngineLayers layer) {
        if (layer == null) {
            return;
        }
        renderLayersMask(layeredRenderer, layersMap, viewport, 1 << layer.ordinal());
    }

    public static void renderRange(final Object layeredRenderer,
                                   final Map<?, ?> layersMap,
                                   final CombatViewport viewport,
                                   final @Nullable CombatEngineLayers fromLayer,
                                   final @Nullable CombatEngineLayers toLayer) {
        final int start = fromLayer != null ? fromLayer.ordinal() : 0;
        final int end = toLayer != null ? toLayer.ordinal() : ALL_LAYERS.length - 1;
        int mask = 0;
        for (int i = Math.max(0, start); i <= Math.min(ALL_LAYERS.length - 1, end); i++) {
            mask |= (1 << i);
        }
        renderLayersMask(layeredRenderer, layersMap, viewport, mask);
    }

    @SuppressWarnings("unchecked")
    private static void renderLayersMask(final Object layeredRenderer,
                                         final Map<?, ?> layersMap,
                                         final CombatViewport viewport,
                                         final int layerMask) {
        final CombatEngine engine = CombatEngine.getInstance();
        final boolean hasGlobalShipRenderListener = ShipRenderListenerDetector.hasActiveGlobalListener(engine);
        final ResidentTextureLookup texLookup = ServiceRegistry.getOrNull(ResidentTextureLookup.class);
        final long readyTexGen = texLookup != null ? texLookup.captureParallelReadyGeneration() : 0L;
        final LayeredRendererDirtyFlusher flusher = (layeredRenderer instanceof LayeredRendererDirtyFlusher f) ? f : null;
        final boolean statsEnabled = GameFrameTelemetry.isEntityRenderStatsEnabled();
        final long currentFrameId = statsEnabled ? GameFrameTelemetry.currentFrameId() : GameFrameTelemetry.MISSING_ID;
        if (statsEnabled) {
            statsOwnerThread = Thread.currentThread();
            if (currentFrameId == GameFrameTelemetry.MISSING_ID) {
                if (FRAME_STATS.hasPending()) {
                    FRAME_STATS.flushAndReset();
                }
                FRAME_STATS.beginSinglePass(GameFrameTelemetry.MISSING_ID);
            } else {
                FRAME_STATS.beginOrRollFrame(currentFrameId);
            }
        } else if (FRAME_STATS.hasPending()) {
            FRAME_STATS.reset();
        }

        activeOnMainThread = true;
        PLAN.reset();
        try {
            for (int ord = 0; ord < ALL_LAYERS.length; ord++) {
                if ((layerMask & (1 << ord)) == 0) {
                    continue;
                }
                final CombatEngineLayers layer = ALL_LAYERS[ord];
                if (flusher != null) {
                    flusher.ssoptimizer$flushDirtyLayer(layer);
                }
                final Object rawCollection = layersMap.get(layer);
                if (!(rawCollection instanceof Collection<?> col) || col.isEmpty()) {
                    continue;
                }
                for (final Object item : col) {
                    if (item == null) {
                        continue;
                    }
                    final ModernEntityKind kind = classifyItem(
                            item, layer, viewport, hasGlobalShipRenderListener, readyTexGen, statsEnabled);
                    if (kind == ModernEntityKind.SKIP) {
                        continue;
                    }
                    if (kind == ModernEntityKind.STRONG_BARRIER) {
                        if (statsEnabled) {
                            FRAME_STATS.recordBarrier(item);
                        }
                        flushPlannedInterval(viewport, readyTexGen, statsEnabled);
                        invokeVanillaRender(item, layer, viewport);
                        continue;
                    }
                    PLAN.append(ord, item, kind, estimateWeight(item, layer));
                }
            }
            flushPlannedInterval(viewport, readyTexGen, statsEnabled);
        } finally {
            if (statsEnabled && currentFrameId == GameFrameTelemetry.MISSING_ID && FRAME_STATS.hasPending()) {
                FRAME_STATS.flushAndReset();
            }
            PLAN.reset();
            activeOnMainThread = false;
        }
    }

    private static ModernEntityKind classifyItem(final Object item,
                                                 final CombatEngineLayers layer,
                                                 final CombatViewport viewport,
                                                 final boolean hasGlobalShipRenderListener,
                                                 final long readyTexGen,
                                                 final boolean statsEnabled) {
        final Class<?> type = item.getClass();
        if (type == DamagingExplosion.class || type == BattlefieldWaypoint.class || type == Flare.class) {
            return ModernEntityKind.SKIP;
        }
        if (type == Ship.class && ((ShipAccessor) item).ssoptimizer$isDoNotRender()) {
            return ModernEntityKind.SKIP;
        }
        if (item instanceof ModernParallelEntity modern) {
            if (type == Ship.class && hasGlobalShipRenderListener) {
                if (statsEnabled) {
                    FRAME_STATS.recordShipFallback("ship:globalRenderListener");
                }
                return ModernEntityKind.STRONG_BARRIER;
            }
            final String gateFailure = modern.ssoptimizer$parallelGateFailureReason(layer, viewport, statsEnabled);
            if (gateFailure == null) {
                if (!modern.ssoptimizer$prepareMainThreadVisibility(layer, viewport)) {
                    return ModernEntityKind.SKIP;
                }
                if (!modern.ssoptimizer$areTexturesReady(readyTexGen)) {
                    if (statsEnabled) {
                        final String texReason = modern.ssoptimizer$textureFallbackReason(readyTexGen);
                        if (type == Ship.class) {
                            FRAME_STATS.recordShipFallback(texReason);
                        } else {
                            FRAME_STATS.recordFallbackReason(texReason);
                        }
                    }
                    return ModernEntityKind.SAFE_SERIAL;
                }
                if (statsEnabled && type == Ship.class) {
                    FRAME_STATS.shipParallel++;
                }
                return modern.ssoptimizer$modernEntityKind();
            }
            if (statsEnabled) {
                if (type == Ship.class) {
                    FRAME_STATS.recordShipFallback(gateFailure);
                } else {
                    FRAME_STATS.recordFallbackReason(gateFailure);
                }
            }
            if (type == Ship.class) {
                final Ship ship = (Ship) item;
                if (isAnySystemActiveOnLayer(ship, layer)) {
                    return ModernEntityKind.STRONG_BARRIER;
                }
                return ModernEntityKind.SAFE_SERIAL;
            }
            if (type == Missile.class || type == BallisticProjectile.class
                    || type == PlasmaShot.class || type == Asteroid.class) {
                return ModernEntityKind.SAFE_SERIAL;
            }
        }
        if (type == Planet.class || type == Billboard.class || type == BattleObjective.class
                || type == EmpArcEntity.class || type == EmpArcVisual.class
                || type == MovingRay.class || type == BeamWeaponRay.class) {
            return ModernEntityKind.SAFE_SERIAL;
        }
        return ModernEntityKind.STRONG_BARRIER;
    }

    private static boolean isAnySystemActiveOnLayer(final Ship ship, final CombatEngineLayers layer) {
        return isSystemActive(ship.getSystem(), layer)
                || isSystemActive(ship.getPhaseCloak(), layer)
                || isSystemActive(ship.getTravelDrive(), layer);
    }

    private static boolean isSystemActive(final ShipSystemBase system, final CombatEngineLayers layer) {
        if (system == null) {
            return false;
        }
        final EnumSet<CombatEngineLayers> layers = system.getActiveLayers();
        return layers != null && layers.contains(layer);
    }

    private static int estimateWeight(final Object item, final CombatEngineLayers layer) {
        if (item.getClass() == Ship.class) {
            return switch (layer) {
                case CAPITAL_SHIPS_LAYER -> 1000;
                case CRUISERS_LAYER -> 700;
                case DESTROYERS_LAYER -> 500;
                case FRIGATES_LAYER, PHASED_SHIPS_LAYER, UNDER_SHIPS_LAYER, BELOW_SHIPS_LAYER -> 350;
                case STATION_WEAPONS_LAYER -> 250;
                case FIGHTERS_LAYER -> 180;
                default -> 120;
            };
        }
        if (item instanceof EmpArcModernEntity arc) {
            return arc.ssoptimizer$empArcEstimatedWeight();
        }
        if (item.getClass() == Missile.class) {
            return 16;
        }
        if (item.getClass() == BallisticProjectile.class) {
            return 8;
        }
        if (item.getClass() == MovingRay.class) {
            return 8;
        }
        return 4;
    }

    private static void flushPlannedInterval(final CombatViewport viewport,
                                             final long readyTexGen,
                                             final boolean statsEnabled) {
        if (PLAN.isEmpty()) {
            return;
        }
        PLAN.finalizeInterval();
        final int slotCount = PLAN.slotCount();
        final int parallelCount = PLAN.parallelTaskCount();
        final int serialCount = PLAN.serialTaskCount();
        if (statsEnabled) {
            FRAME_STATS.intervals++;
            FRAME_STATS.parallelSlots += parallelCount;
            FRAME_STATS.safeSerialSlots += serialCount;
            for (int t = 0; t < parallelCount; t++) {
                FRAME_STATS.parallelItems += PLAN.slotItemCount(PLAN.parallelSlotAt(t));
            }
        }

        if (parallelCount == 0) {
            try {
                for (int s = 0; s < serialCount; s++) {
                    final int slot = PLAN.serialSlotAt(s);
                    final int start = PLAN.slotItemStart(slot);
                    final int count = PLAN.slotItemCount(slot);
                    for (int i = start; i < start + count; i++) {
                        invokeVanillaRender(PLAN.itemAt(i), ALL_LAYERS[PLAN.itemLayerOrdinalAt(i)], viewport);
                    }
                }
            } finally {
                PLAN.reset();
            }
            return;
        }

        final JobScheduler scheduler = SharedFrameWorkers.get();
        final int totalWeight = PLAN.totalParallelWeight();
        final boolean runInline = scheduler.parallelism() <= 1
                || (serialCount == 0 && (parallelCount == 1 || totalWeight < MIN_PARALLEL_DISPATCH_WEIGHT))
                || (serialCount > 0 && totalWeight < MIN_OVERLAP_PARALLEL_WEIGHT);
        if (runInline) {
            try {
                executeIntervalInline(slotCount, viewport, readyTexGen, statsEnabled);
            } finally {
                PLAN.reset();
            }
            return;
        }

        ensureSlotResultCapacity(slotCount);
        Arrays.fill(slotSegments, 0, slotCount, null);
        Arrays.fill(slotNeedsFallback, 0, slotCount, false);
        if (statsEnabled) {
            Arrays.fill(slotFallbackReasons, 0, slotCount, null);
        }

        try {
            if (serialCount == 0) {
                scheduler.executeIndexed("render.entity.parallel", parallelCount, t -> encodeParallelTask(t, viewport, readyTexGen, statsEnabled));
            } else {
                scheduler.executeWithCallerWork(
                        "render.entity.mixed",
                        parallelCount,
                        t -> encodeParallelTask(t, viewport, readyTexGen, statsEnabled),
                        () -> captureAllSafeSerialSlots(serialCount, viewport, statsEnabled));
            }

            // 严格按原始槽位顺序提交并行段、安全串行捕获段或冷纹理回退绘制。
            for (int slot = 0; slot < slotCount; slot++) {
                final CommandSegment seg = slotSegments[slot];
                slotSegments[slot] = null;
                if (seg != null) {
                    Standard2DPipelines.submitSegment(seg);
                    continue;
                }
                if (slotNeedsFallback[slot]) {
                    final int start = PLAN.slotItemStart(slot);
                    final int count = PLAN.slotItemCount(slot);
                    if (statsEnabled) {
                        FRAME_STATS.encodeFallbacks++;
                        final String recorded = slotFallbackReasons[slot];
                        slotFallbackReasons[slot] = null;
                        if (recorded != null) {
                            FRAME_STATS.recordFallbackReason(recorded);
                        } else {
                            final Object firstItem = PLAN.itemAt(start);
                            FRAME_STATS.recordFallbackReason("encodeFallback:"
                                    + (firstItem != null ? firstItem.getClass().getSimpleName() : "null"));
                        }
                    }
                    for (int i = start; i < start + count; i++) {
                        invokeVanillaRender(PLAN.itemAt(i), ALL_LAYERS[PLAN.itemLayerOrdinalAt(i)], viewport);
                    }
                }
            }
        } finally {
            if (statsEnabled) {
                Arrays.fill(slotFallbackReasons, 0, slotCount, null);
            }
            releaseRemainingSegments(slotCount);
            PLAN.reset();
        }
    }

    private static void encodeParallelTask(final int taskIndex,
                                           final CombatViewport viewport,
                                           final long readyTexGen,
                                           final boolean statsEnabled) {
        final int slot = PLAN.parallelSlotAt(taskIndex);
        final int start = PLAN.slotItemStart(slot);
        final int count = PLAN.slotItemCount(slot);
        final CommandEncoderPool pool = Standard2DPipelines.encoderPool();
        final CommandEncoder encoder = pool.acquire();
        boolean sealed = false;
        try {
            final String fallbackTag = encodeSlotItems(start, count, viewport, readyTexGen, statsEnabled, encoder);
            if (fallbackTag != null) {
                pool.releaseUnused(encoder);
                slotNeedsFallback[slot] = true;
                if (statsEnabled) {
                    slotFallbackReasons[slot] = fallbackTag;
                }
                return;
            }
            if (encoder.isEmpty()) {
                pool.releaseUnused(encoder);
                return;
            }
            slotSegments[slot] = pool.sealToPool(encoder);
            sealed = true;
        } catch (final Throwable failure) {
            if (!sealed && !encoder.isSealed()) {
                pool.releaseUnused(encoder);
            }
            slotNeedsFallback[slot] = true;
            if (statsEnabled) {
                slotFallbackReasons[slot] = "encodeError:" + failure.getClass().getSimpleName();
            }
            logEncodingErrorThrottled(failure);
        }
    }

    private static void executeIntervalInline(final int slotCount,
                                              final CombatViewport viewport,
                                              final long readyTexGen,
                                              final boolean statsEnabled) {
        final CommandEncoderPool pool = Standard2DPipelines.encoderPool();
        for (int slot = 0; slot < slotCount; slot++) {
            final int start = PLAN.slotItemStart(slot);
            final int count = PLAN.slotItemCount(slot);
            if (PLAN.slotType(slot) == ModernEntityPlan.SLOT_SAFE_SERIAL) {
                for (int i = start; i < start + count; i++) {
                    invokeVanillaRender(PLAN.itemAt(i), ALL_LAYERS[PLAN.itemLayerOrdinalAt(i)], viewport);
                }
                continue;
            }
            final CommandEncoder encoder = pool.acquire();
            boolean sealed = false;
            boolean needsFallback = false;
            String fallbackTag = null;
            CommandSegment seg = null;
            try {
                fallbackTag = encodeSlotItems(start, count, viewport, readyTexGen, statsEnabled, encoder);
                if (fallbackTag != null) {
                    needsFallback = true;
                }
                if (needsFallback || encoder.isEmpty()) {
                    pool.releaseUnused(encoder);
                } else {
                    seg = pool.sealToPool(encoder);
                    sealed = true;
                }
            } catch (final Throwable failure) {
                if (!sealed && !encoder.isSealed()) {
                    pool.releaseUnused(encoder);
                }
                needsFallback = true;
                if (statsEnabled) {
                    fallbackTag = "encodeError:" + failure.getClass().getSimpleName();
                }
                logEncodingErrorThrottled(failure);
            }
            if (seg != null) {
                Standard2DPipelines.submitSegment(seg);
                continue;
            }
            if (needsFallback) {
                if (statsEnabled) {
                    FRAME_STATS.encodeFallbacks++;
                    if (fallbackTag != null) {
                        FRAME_STATS.recordFallbackReason(fallbackTag);
                    }
                }
                for (int i = start; i < start + count; i++) {
                    invokeVanillaRender(PLAN.itemAt(i), ALL_LAYERS[PLAN.itemLayerOrdinalAt(i)], viewport);
                }
            }
        }
    }

    private static @Nullable String encodeSlotItems(final int start,
                                                    final int count,
                                                    final CombatViewport viewport,
                                                    final long readyTexGen,
                                                    final boolean statsEnabled,
                                                    final CommandEncoder encoder) {
        final int end = start + count;
        int i = start;
        while (i < end) {
            final Object item = PLAN.itemAt(i);
            if (item instanceof EmpArcModernEntity) {
                int runEnd = i + 1;
                while (runEnd < end && PLAN.itemAt(runEnd) instanceof EmpArcModernEntity) {
                    runEnd++;
                }
                if (runEnd - i >= 2) {
                    final ModernRenderOutcome batchOut = EmpArcModernEncoder.encodeBatch(PLAN, i, runEnd, readyTexGen, encoder);
                    if (batchOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                        if (statsEnabled) {
                            final String prefix = readyTexGen <= 0L ? "encodeFallback:gen0:" : "encodeFallback:";
                            return prefix + "EmpArcBatch";
                        }
                        return "";
                    }
                    i = runEnd;
                    continue;
                }
            }
            if (item instanceof BallisticProjectileModernEntity) {
                int runEnd = i + 1;
                while (runEnd < end && PLAN.itemAt(runEnd) instanceof BallisticProjectileModernEntity) {
                    runEnd++;
                }
                if (runEnd - i >= 2) {
                    final ModernRenderOutcome batchOut = BallisticProjectileEncoder.encodeBatch(PLAN, i, runEnd, readyTexGen, encoder);
                    if (batchOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                        if (statsEnabled) {
                            final String prefix = readyTexGen <= 0L ? "encodeFallback:gen0:" : "encodeFallback:";
                            return prefix + "BallisticBatch";
                        }
                        return "";
                    }
                    i = runEnd;
                    continue;
                }
            }
            final ModernParallelEntity entity = (ModernParallelEntity) item;
            final CombatEngineLayers layer = ALL_LAYERS[PLAN.itemLayerOrdinalAt(i)];
            final ModernRenderOutcome outcome = entity.ssoptimizer$encodeModern(layer, viewport, readyTexGen, encoder);
            if (outcome == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                if (statsEnabled) {
                    final String prefix = readyTexGen <= 0L ? "encodeFallback:gen0:" : "encodeFallback:";
                    return prefix + entity.getClass().getSimpleName();
                }
                return "";
            }
            i++;
        }
        return null;
    }

    private static void captureAllSafeSerialSlots(final int serialCount,
                                                  final CombatViewport viewport,
                                                  final boolean statsEnabled) {
        for (int s = 0; s < serialCount; s++) {
            final int slot = PLAN.serialSlotAt(s);
            final int start = PLAN.slotItemStart(slot);
            final int count = PLAN.slotItemCount(slot);
            try {
                final CommandSegment captured = BridgeSupport.captureSerialSegment(() -> {
                    for (int i = start; i < start + count; i++) {
                        invokeVanillaRender(PLAN.itemAt(i), ALL_LAYERS[PLAN.itemLayerOrdinalAt(i)], viewport);
                    }
                });
                slotSegments[slot] = captured;
            } catch (final IllegalStateException captureBlocked) {
                // 若安全串行实体意外触发阻塞查询，退回到屏障后主线程原位执行。
                slotNeedsFallback[slot] = true;
                if (statsEnabled) {
                    slotFallbackReasons[slot] = "serialCaptureBlocked";
                }
                logEncodingErrorThrottled(captureBlocked);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void invokeVanillaRender(final Object item,
                                            final CombatEngineLayers layer,
                                            final CombatViewport viewport) {
        try {
            ((LayeredRenderable<CombatEngineLayers, CombatViewport>) item).render(layer, viewport);
        } finally {
            BridgeSupport.closeLeakedOpenPrimitive("LayeredRenderable.render");
        }
    }

    private static void ensureSlotResultCapacity(final int required) {
        if (required <= slotSegments.length) {
            return;
        }
        int next = slotSegments.length;
        while (next < required) {
            next <<= 1;
        }
        slotSegments = new CommandSegment[next];
        slotNeedsFallback = new boolean[next];
        slotFallbackReasons = new String[next];
    }

    private static void releaseRemainingSegments(final int slotCount) {
        for (int i = 0; i < slotCount; i++) {
            final CommandSegment seg = slotSegments[i];
            if (seg != null) {
                slotSegments[i] = null;
                seg.release();
            }
        }
    }

    private static void logEncodingErrorThrottled(final Throwable failure) {
        final long now = System.nanoTime();
        final long prev = LAST_ERROR_LOG_NANOS.get();
        if (now - prev >= ERROR_LOG_COOLDOWN_NANOS && LAST_ERROR_LOG_NANOS.compareAndSet(prev, now)) {
            LOGGER.warn("[SSOptimizer] 现代实体并行编码触发回退（后续 5 秒内同类告警节流）", failure);
        }
    }

    private static void flushPendingFrameStats() {
        if (Thread.currentThread() != statsOwnerThread || !FRAME_STATS.hasPending()) {
            return;
        }
        if (GameFrameTelemetry.isEntityRenderStatsEnabled()) {
            FRAME_STATS.flushAndReset();
        } else {
            FRAME_STATS.reset();
        }
    }

    /**
     * 仅在开启 {@code sso.EntityRenderStats} 时于主线程复用，按帧号跨多次图层调用聚合后提交一条 JFR 事件。
     */
    private static final class EntityRenderFrameStats {

        private static final int TOP_LIMIT = 6;

        private static final class Counter {

            int     count;
            boolean customPlugin;

        }

        private long    activeFrameId = Long.MIN_VALUE;
        private boolean hasActivity;

        int intervals;
        int parallelSlots;
        int parallelItems;
        int safeSerialSlots;
        int strongBarriers;
        int encodeFallbacks;
        int shipParallel;
        int shipFallback;

        private final Map<String, Counter> fallbackReasons = new HashMap<>(16);

        private final IdentityHashMap<Class<?>, Counter> barrierTypes = new IdentityHashMap<>(32);

        boolean hasPending() {
            return hasActivity;
        }

        void beginSinglePass(final long frameId) {
            reset();
            activeFrameId = frameId;
            hasActivity = true;
        }

        void beginOrRollFrame(final long frameId) {
            if (activeFrameId != frameId) {
                if (hasActivity) {
                    commitCurrent();
                }
                reset();
                activeFrameId = frameId;
            }
            hasActivity = true;
        }

        void flushAndReset() {
            if (hasActivity) {
                commitCurrent();
            }
            reset();
        }

        void recordShipFallback(final String reason) {
            shipFallback++;
            recordFallbackReason(reason);
        }

        void recordFallbackReason(final String reason) {
            Counter counter = fallbackReasons.get(reason);
            if (counter == null) {
                counter = new Counter();
                fallbackReasons.put(reason, counter);
            }
            counter.count++;
        }

        void recordBarrier(final Object item) {
            strongBarriers++;
            final Class<?> key;
            final boolean isCustom;
            if (item instanceof CustomCombatEntity custom && custom.getPlugin() != null) {
                key = custom.getPlugin().getClass();
                isCustom = true;
            } else {
                key = item.getClass();
                isCustom = false;
            }
            Counter counter = barrierTypes.get(key);
            if (counter == null) {
                counter = new Counter();
                counter.customPlugin = isCustom;
                barrierTypes.put(key, counter);
            }
            counter.count++;
        }

        private void commitCurrent() {
            GameFrameTelemetry.recordEntityRenderStats(
                    activeFrameId,
                    intervals,
                    parallelSlots,
                    parallelItems,
                    safeSerialSlots,
                    strongBarriers,
                    encodeFallbacks,
                    shipParallel,
                    shipFallback,
                    formatTopStrings(fallbackReasons),
                    formatTopBarriers(barrierTypes));
        }

        void reset() {
            activeFrameId = Long.MIN_VALUE;
            hasActivity = false;
            intervals = 0;
            parallelSlots = 0;
            parallelItems = 0;
            safeSerialSlots = 0;
            strongBarriers = 0;
            encodeFallbacks = 0;
            shipParallel = 0;
            shipFallback = 0;
            fallbackReasons.clear();
            barrierTypes.clear();
        }

        private static String formatTopStrings(final Map<String, Counter> counts) {
            if (counts.isEmpty()) {
                return "";
            }
            final List<Map.Entry<String, Counter>> entries = new ArrayList<>(counts.entrySet());
            entries.sort((a, b) -> Integer.compare(b.getValue().count, a.getValue().count));
            final int limit = Math.min(TOP_LIMIT, entries.size());
            final StringBuilder sb = new StringBuilder(limit * 24);
            for (int i = 0; i < limit; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                final Map.Entry<String, Counter> entry = entries.get(i);
                sb.append(entry.getKey()).append('=').append(entry.getValue().count);
            }
            return sb.toString();
        }

        private static String formatTopBarriers(final IdentityHashMap<Class<?>, Counter> counts) {
            if (counts.isEmpty()) {
                return "";
            }
            final List<Map.Entry<Class<?>, Counter>> entries = new ArrayList<>(counts.entrySet());
            entries.sort((a, b) -> Integer.compare(b.getValue().count, a.getValue().count));
            final int limit = Math.min(TOP_LIMIT, entries.size());
            final StringBuilder sb = new StringBuilder(limit * 24);
            for (int i = 0; i < limit; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                final Map.Entry<Class<?>, Counter> entry = entries.get(i);
                final Counter c = entry.getValue();
                if (c.customPlugin) {
                    sb.append("Custom:");
                }
                sb.append(shortClassName(entry.getKey())).append('=').append(c.count);
            }
            return sb.toString();
        }

        private static String shortClassName(final Class<?> cls) {
            final String simple = cls.getSimpleName();
            if (!simple.isEmpty()) {
                return simple;
            }
            final String full = cls.getName();
            final int dot = full.lastIndexOf('.');
            return dot >= 0 ? full.substring(dot + 1) : full;
        }

    }

}
