package github.kasuminova.ssoptimizer.common.render.parallel;

import com.fs.graphics.FrameBufferObject;
import com.fs.graphics.LayeredRenderable;
import com.fs.graphics.util.GLListManager;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.api.combat.listeners.CombatListenerManagerAPI;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.settings.StarfarerSettings;
import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.state.ParallelRecordFallbackException;
import github.kasuminova.ssoptimizer.bridge.state.SecondarySliceRecorder;
import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.render.queue.RenderQueue;
import github.kasuminova.ssoptimizer.common.render.warroom.WarroomTaskLineBatch;
import github.kasuminova.ssoptimizer.common.runtime.LayerDirtyFlusher;
import github.kasuminova.ssoptimizer.common.runtime.ProfilerStateTracker;
import github.kasuminova.ssoptimizer.common.runtime.RenderThreadMode;
import github.kasuminova.stride.JobScheduler;
import org.apache.log4j.Logger;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;

/**
 * 协调跨 7 个舰体主图层的单屏障去连续化并行录制、单船受控回退与主线程保序拼接。
 * 所有主线程复用数组仅在主渲染线程访问；工作线程只写入各自独占下标的 {@link SecondarySliceRecorder}。
 */
public final class ParallelShipSliceCoordinator {
    private static final Logger LOGGER = Logger.getLogger(ParallelShipSliceCoordinator.class);
    public static final int MIN_PARALLEL_SHIPS = 2;
    private static final long UNEXPECTED_LOG_INTERVAL_NANOS = 5_000_000_000L;
    private static final CombatEngineLayers[] ALL_COMBAT_LAYERS = CombatEngineLayers.values();

    private static volatile boolean enabled =
            SsoConfig.getBoolean(SsoConfigSchema.RENDER_PARALLEL_SHIP_RECORD);
    private static final Set<Class<?>> SHIP_RENDER_LISTENER_CLASSES = new CopyOnWriteArraySet<>();
    private static volatile CombatListenerManagerAPI verifiedEmptyEngineListenerManager;
    private static final AtomicLong LAST_UNEXPECTED_LOG_NANOS = new AtomicLong();

    private static final LayerPlan[] LAYER_PLANS = createLayerPlans();
    private static final Set<Object> SEEN_PARALLEL_SHIPS = Collections.newSetFromMap(new IdentityHashMap<>(256));
    private static Object[] parallelItems = new Object[128];
    private static CombatEngineLayers[] parallelLayers = new CombatEngineLayers[128];
    private static SecondarySliceRecorder[] slicePool = new SecondarySliceRecorder[128];

    static {
        SsoConfig.addChangeListener(cfg ->
                enabled = cfg.getBoolean(SsoConfigSchema.RENDER_PARALLEL_SHIP_RECORD));
    }

    private ParallelShipSliceCoordinator() {
    }

    private static LayerPlan[] createLayerPlans() {
        final LayerPlan[] plans = new LayerPlan[ShipRenderClassifier.LPT_PARALLEL_LAYERS.length];
        for (int i = 0; i < plans.length; i++) {
            plans[i] = new LayerPlan();
        }
        return plans;
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static void noteShipRenderListenerClass(final Class<?> listenerClass) {
        if (listenerClass != null) {
            SHIP_RENDER_LISTENER_CLASSES.add(listenerClass);
        }
    }

    public static boolean hasShipRenderListener(final Ship ship) {
        if (SHIP_RENDER_LISTENER_CLASSES.isEmpty()) {
            return false;
        }
        for (final Class<?> listenerClass : SHIP_RENDER_LISTENER_CLASSES) {
            if (ship.hasListenerOfClass(listenerClass)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isShipRenderListenerSafeForSlice(final CombatListenerManagerAPI manager,
                                                           final Class<?> listenerClass) {
        if (listenerClass == null || manager == null) {
            return false;
        }
        if (!SHIP_RENDER_LISTENER_CLASSES.contains(listenerClass)) {
            SHIP_RENDER_LISTENER_CLASSES.add(listenerClass);
            return false;
        }
        return manager == verifiedEmptyEngineListenerManager;
    }

    public static boolean canAttemptParallelFrame() {
        if (!enabled || !RenderThreadMode.isEnabled()) {
            return false;
        }
        if (BridgeSupport.installedQueue() == null
                || !BridgeSupport.isMainRecordingThread()
                || BridgeSupport.isRecordingSecondarySlice()) {
            return false;
        }
        if (ProfilerStateTracker.isProfilerEnabled()
                || GLListManager.buildingList
                || BridgeSupport.isCompilingDisplayList()
                || WarroomTaskLineBatch.isCollecting()
                || FrameBufferObject.renderingToFbo
                || StarfarerSettings.isDevMode()) {
            return false;
        }
        final CombatEngine engine = CombatEngine.getInstance();
        if (engine == null) {
            return false;
        }
        if (!SHIP_RENDER_LISTENER_CLASSES.isEmpty()) {
            final CombatListenerManagerAPI listenerManager = engine.getListenerManager();
            if (listenerManager != null) {
                for (final Class<?> listenerClass : SHIP_RENDER_LISTENER_CLASSES) {
                    if (listenerManager.hasListenerOfClass(listenerClass)) {
                        return false;
                    }
                }
            }
        }
        return !BridgeSupport.recordingContext().vertexStream.hasOpenSegment();
    }

    /**
     * 跨 7 个舰体主层一次性收集并按 LPT 顺序并行录制全部可并行舰船，再严格按枚举顺序拼接全部战斗图层。
     */
    @SuppressWarnings("unchecked")
    public static <T extends Enum<T>, V> void renderCombatLayers(
            final Map<T, Collection<LayeredRenderable<T, V>>> layers,
            final LayerDirtyFlusher dirtyFlusher,
            final CombatViewport viewport,
            final long excludedMask,
            final boolean hasHighOrdinalExcluded,
            final T[] excluded) {
        if (!canAttemptParallelFrame()) {
            renderCombatLayersSerial(layers, dirtyFlusher, viewport, excludedMask, hasHighOrdinalExcluded, excluded);
            return;
        }

        int totalParallel = 0;
        SEEN_PARALLEL_SHIPS.clear();
        try {
            for (int slot = 0; slot < ShipRenderClassifier.LPT_PARALLEL_LAYERS.length; slot++) {
                final LayerPlan plan = LAYER_PLANS[slot];
                plan.prepared = false;
                plan.itemCount = 0;
                final CombatEngineLayers layer = ShipRenderClassifier.LPT_PARALLEL_LAYERS[slot];
                if (isLayerExcluded(layer, excludedMask, hasHighOrdinalExcluded, excluded)) {
                    continue;
                }
                if (dirtyFlusher != null) {
                    dirtyFlusher.ssoptimizer$flushLayerIfDirty(layer);
                }
                final Collection<LayeredRenderable<T, V>> items = layers.get(layer);
                if (items == null || items.isEmpty()) {
                    continue;
                }
                plan.ensureCapacity(items.size());
                int count = 0;
                for (final LayeredRenderable<T, V> item : items) {
                    if (count >= plan.items.length) {
                        plan.ensureCapacity(count + 1);
                    }
                    plan.items[count] = item;
                    if (ShipRenderClassifier.isParallelEligibleItem(item, layer) && SEEN_PARALLEL_SHIPS.add(item)) {
                        ensureParallelTaskCapacity(totalParallel + 1);
                        parallelItems[totalParallel] = item;
                        parallelLayers[totalParallel] = layer;
                        plan.sliceSlots[count] = totalParallel;
                        totalParallel++;
                    } else {
                        plan.sliceSlots[count] = -1;
                    }
                    count++;
                }
                plan.itemCount = count;
                plan.prepared = true;
            }
        } finally {
            SEEN_PARALLEL_SHIPS.clear();
        }

        final RenderQueue queue = BridgeSupport.queue();
        final JobScheduler scheduler = SharedFrameWorkers.get();
        final CombatEngine engine = CombatEngine.getInstance();
        final CombatListenerManagerAPI verifiedManager =
                (!SHIP_RENDER_LISTENER_CLASSES.isEmpty() && engine != null)
                        ? engine.getListenerManager()
                        : null;
        final V typedViewport = (V) viewport;

        boolean parallelDispatched = false;
        boolean submittedParallel = false;
        try {
            if (totalParallel >= MIN_PARALLEL_SHIPS) {
                dispatchParallelRecord(
                        totalParallel,
                        scheduler,
                        verifiedManager,
                        taskIdx -> ((LayeredRenderable<T, V>) parallelItems[taskIdx])
                                .render((T) parallelLayers[taskIdx], typedViewport));
                parallelDispatched = true;
            }

            for (final CombatEngineLayers layer : ALL_COMBAT_LAYERS) {
                if (isLayerExcluded(layer, excludedMask, hasHighOrdinalExcluded, excluded)) {
                    continue;
                }
                final int planSlot = ShipRenderClassifier.planSlotOf(layer);
                final T typedLayer = (T) layer;
                if (planSlot < 0) {
                    if (submittedParallel) {
                        BridgeSupport.invalidateMainContextAfterParallelRender();
                        submittedParallel = false;
                    }
                    if (dirtyFlusher != null) {
                        dirtyFlusher.ssoptimizer$flushLayerIfDirty(layer);
                    }
                    final Collection<LayeredRenderable<T, V>> items = layers.get(layer);
                    if (items != null && !items.isEmpty()) {
                        for (final LayeredRenderable<T, V> renderable : items) {
                            renderSerialItem(renderable, typedLayer, typedViewport);
                        }
                    }
                    continue;
                }

                final LayerPlan plan = LAYER_PLANS[planSlot];
                if (!plan.prepared) {
                    continue;
                }
                for (int i = 0; i < plan.itemCount; i++) {
                    final int sliceIdx = parallelDispatched ? plan.sliceSlots[i] : -1;
                    if (sliceIdx >= 0) {
                        final SecondarySliceRecorder slice = slicePool[sliceIdx];
                        if (!slice.isFallback()) {
                            if (!slice.commands().isEmpty()) {
                                if (!submittedParallel) {
                                    BridgeSupport.flushVertexStream();
                                    submittedParallel = true;
                                }
                                queue.submitBatch(slice.commands());
                            }
                            slice.clearAfterSubmit();
                            continue;
                        }
                    }
                    if (submittedParallel) {
                        BridgeSupport.invalidateMainContextAfterParallelRender();
                        submittedParallel = false;
                    }
                    renderSerialItem((LayeredRenderable<T, V>) plan.items[i], typedLayer, typedViewport);
                }
            }
        } finally {
            if (parallelDispatched) {
                for (int i = 0; i < totalParallel; i++) {
                    slicePool[i].discardRecordedCommands();
                }
            }
            if (submittedParallel) {
                BridgeSupport.invalidateMainContextAfterParallelRender();
            }
            Arrays.fill(parallelItems, 0, totalParallel, null);
            Arrays.fill(parallelLayers, 0, totalParallel, null);
            for (final LayerPlan plan : LAYER_PLANS) {
                plan.clearReferences();
            }
        }
    }

    @SuppressWarnings("unchecked")
    public static <T extends Enum<T>, V> void renderSingleCombatLayer(
            final Map<T, Collection<LayeredRenderable<T, V>>> layers,
            final LayerDirtyFlusher dirtyFlusher,
            final CombatEngineLayers layer,
            final CombatViewport viewport) {
        if (dirtyFlusher != null) {
            dirtyFlusher.ssoptimizer$flushLayerIfDirty(layer);
        }
        final Collection<LayeredRenderable<T, V>> items = layers.get(layer);
        if (items == null || items.isEmpty()) {
            return;
        }
        final int planSlot = ShipRenderClassifier.planSlotOf(layer);
        final T typedLayer = (T) layer;
        final V typedViewport = (V) viewport;
        if (planSlot < 0 || items.size() < MIN_PARALLEL_SHIPS || !canAttemptParallelFrame()) {
            for (final LayeredRenderable<T, V> renderable : items) {
                renderSerialItem(renderable, typedLayer, typedViewport);
            }
            return;
        }

        final LayerPlan plan = LAYER_PLANS[planSlot];
        plan.ensureCapacity(items.size());
        int count = 0;
        int totalParallel = 0;
        for (final LayeredRenderable<T, V> item : items) {
            if (count >= plan.items.length) {
                plan.ensureCapacity(count + 1);
            }
            plan.items[count] = item;
            if (ShipRenderClassifier.isParallelEligibleItem(item, layer)) {
                ensureParallelTaskCapacity(totalParallel + 1);
                parallelItems[totalParallel] = item;
                parallelLayers[totalParallel] = layer;
                plan.sliceSlots[count] = totalParallel;
                totalParallel++;
            } else {
                plan.sliceSlots[count] = -1;
            }
            count++;
        }
        plan.itemCount = count;
        plan.prepared = true;

        final RenderQueue queue = BridgeSupport.queue();
        final JobScheduler scheduler = SharedFrameWorkers.get();
        final CombatEngine engine = CombatEngine.getInstance();
        final CombatListenerManagerAPI verifiedManager =
                (!SHIP_RENDER_LISTENER_CLASSES.isEmpty() && engine != null)
                        ? engine.getListenerManager()
                        : null;

        boolean parallelDispatched = false;
        boolean submittedParallel = false;
        try {
            if (totalParallel >= MIN_PARALLEL_SHIPS) {
                dispatchParallelRecord(
                        totalParallel,
                        scheduler,
                        verifiedManager,
                        taskIdx -> ((LayeredRenderable<T, V>) parallelItems[taskIdx])
                                .render(typedLayer, typedViewport));
                parallelDispatched = true;
            }
            for (int i = 0; i < plan.itemCount; i++) {
                final int sliceIdx = parallelDispatched ? plan.sliceSlots[i] : -1;
                if (sliceIdx >= 0) {
                    final SecondarySliceRecorder slice = slicePool[sliceIdx];
                    if (!slice.isFallback()) {
                        if (!slice.commands().isEmpty()) {
                            if (!submittedParallel) {
                                BridgeSupport.flushVertexStream();
                                submittedParallel = true;
                            }
                            queue.submitBatch(slice.commands());
                        }
                        slice.clearAfterSubmit();
                        continue;
                    }
                }
                if (submittedParallel) {
                    BridgeSupport.invalidateMainContextAfterParallelRender();
                    submittedParallel = false;
                }
                renderSerialItem((LayeredRenderable<T, V>) plan.items[i], typedLayer, typedViewport);
            }
        } finally {
            if (parallelDispatched) {
                for (int i = 0; i < totalParallel; i++) {
                    slicePool[i].discardRecordedCommands();
                }
            }
            if (submittedParallel) {
                BridgeSupport.invalidateMainContextAfterParallelRender();
            }
            Arrays.fill(parallelItems, 0, totalParallel, null);
            Arrays.fill(parallelLayers, 0, totalParallel, null);
            plan.clearReferences();
        }
    }

    /**
     * 可测试的去连续化 Scatter-Gather 并行录制与保序拼接引擎：
     * {@code dispatchOrder} 按自定义顺序（如 LPT）列出所有参与并行的项下标，回放阶段严格按 {@code 0..totalItems-1} 拼接。
     */
    static void executeScatterGather(final int totalItems,
                                     final int[] itemToTaskSlot,
                                     final int[] dispatchOrder,
                                     final int minParallelShips,
                                     final RenderQueue queue,
                                     final JobScheduler scheduler,
                                     final CombatListenerManagerAPI verifiedEmptyListenerManager,
                                     final IntConsumer itemRenderer) {
        final int totalParallel = dispatchOrder.length;
        boolean parallelDispatched = false;
        boolean submittedParallel = false;
        try {
            if (totalParallel >= minParallelShips) {
                dispatchParallelRecord(
                        totalParallel,
                        scheduler,
                        verifiedEmptyListenerManager,
                        taskIdx -> itemRenderer.accept(dispatchOrder[taskIdx]));
                parallelDispatched = true;
            }
            for (int itemIdx = 0; itemIdx < totalItems; itemIdx++) {
                final int sliceIdx = parallelDispatched ? itemToTaskSlot[itemIdx] : -1;
                if (sliceIdx >= 0) {
                    final SecondarySliceRecorder slice = slicePool[sliceIdx];
                    if (!slice.isFallback()) {
                        if (!slice.commands().isEmpty()) {
                            if (!submittedParallel) {
                                BridgeSupport.flushVertexStream();
                                submittedParallel = true;
                            }
                            queue.submitBatch(slice.commands());
                        }
                        slice.clearAfterSubmit();
                        continue;
                    }
                }
                if (submittedParallel) {
                    BridgeSupport.invalidateMainContextAfterParallelRender();
                    submittedParallel = false;
                }
                itemRenderer.accept(itemIdx);
            }
        } finally {
            if (parallelDispatched) {
                for (int i = 0; i < totalParallel; i++) {
                    slicePool[i].discardRecordedCommands();
                }
            }
            if (submittedParallel) {
                BridgeSupport.invalidateMainContextAfterParallelRender();
            }
        }
    }

    private static void dispatchParallelRecord(final int totalParallel,
                                               final JobScheduler scheduler,
                                               final CombatListenerManagerAPI verifiedEmptyListenerManager,
                                               final IntConsumer taskRunner) {
        ensureSlicePoolCapacity(totalParallel);
        final SecondarySliceRecorder[] slices = slicePool;
        for (int i = 0; i < totalParallel; i++) {
            slices[i].reset();
        }
        boolean dispatchSucceeded = false;
        verifiedEmptyEngineListenerManager = verifiedEmptyListenerManager;
        BridgeSupport.enterParallelRenderPhase();
        try {
            scheduler.executeRanges(totalParallel, 1, (lo, hi) -> {
                for (int taskIdx = lo; taskIdx < hi; taskIdx++) {
                    final SecondarySliceRecorder slice = slices[taskIdx];
                    BridgeSupport.beginSecondarySlice(slice);
                    try {
                        taskRunner.accept(taskIdx);
                        BridgeSupport.flushVertexStream();
                    } catch (ParallelRecordFallbackException fallback) {
                        BridgeSupport.abortSecondarySlice(slice, fallback.reason());
                    } catch (Throwable unexpected) {
                        BridgeSupport.abortSecondarySlice(slice, unexpected.getClass().getSimpleName());
                        logUnexpectedSliceError(unexpected);
                    } finally {
                        BridgeSupport.endSecondarySlice();
                    }
                }
            });
            dispatchSucceeded = true;
        } finally {
            BridgeSupport.exitParallelRenderPhase();
            verifiedEmptyEngineListenerManager = null;
            if (!dispatchSucceeded) {
                for (int i = 0; i < totalParallel; i++) {
                    slices[i].discardRecordedCommands();
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Enum<T>, V> void renderCombatLayersSerial(
            final Map<T, Collection<LayeredRenderable<T, V>>> layers,
            final LayerDirtyFlusher dirtyFlusher,
            final CombatViewport viewport,
            final long excludedMask,
            final boolean hasHighOrdinalExcluded,
            final T[] excluded) {
        final V typedViewport = (V) viewport;
        for (final CombatEngineLayers layer : ALL_COMBAT_LAYERS) {
            if (isLayerExcluded(layer, excludedMask, hasHighOrdinalExcluded, excluded)) {
                continue;
            }
            if (dirtyFlusher != null) {
                dirtyFlusher.ssoptimizer$flushLayerIfDirty(layer);
            }
            final Collection<LayeredRenderable<T, V>> items = layers.get(layer);
            if (items == null || items.isEmpty()) {
                continue;
            }
            final T typedLayer = (T) layer;
            for (final LayeredRenderable<T, V> renderable : items) {
                renderSerialItem(renderable, typedLayer, typedViewport);
            }
        }
    }

    private static <T extends Enum<T>, V> void renderSerialItem(
            final LayeredRenderable<T, V> renderable, final T layer, final V viewport) {
        try {
            renderable.render(layer, viewport);
        } catch (Throwable failure) {
            ShipJitterReplay.clearIncompleteCaptureIfActive();
            throw failure;
        }
    }

    private static <T extends Enum<T>> boolean isLayerExcluded(
            final CombatEngineLayers layer,
            final long excludedMask,
            final boolean hasHighOrdinalExcluded,
            final T[] excluded) {
        final int ord = layer.ordinal();
        if (ord < 64) {
            return (excludedMask & (1L << ord)) != 0L;
        }
        if (!hasHighOrdinalExcluded || excluded == null) {
            return false;
        }
        for (final T item : excluded) {
            if (item == layer) {
                return true;
            }
        }
        return false;
    }

    private static void logUnexpectedSliceError(final Throwable unexpected) {
        final long now = System.nanoTime();
        final long last = LAST_UNEXPECTED_LOG_NANOS.get();
        if (now - last >= UNEXPECTED_LOG_INTERVAL_NANOS
                && LAST_UNEXPECTED_LOG_NANOS.compareAndSet(last, now)) {
            LOGGER.warn("[SSOptimizer] 并行舰船切片录制发生未预期异常，已丢弃该船切片并交回主线程串行重录", unexpected);
        }
    }

    private static void ensureParallelTaskCapacity(final int required) {
        if (required <= parallelItems.length) {
            return;
        }
        int next = parallelItems.length;
        while (next < required) {
            next <<= 1;
        }
        parallelItems = Arrays.copyOf(parallelItems, next);
        parallelLayers = Arrays.copyOf(parallelLayers, next);
    }

    private static void ensureSlicePoolCapacity(final int required) {
        final int oldLen = slicePool.length;
        if (required > oldLen) {
            int next = oldLen;
            while (next < required) {
                next <<= 1;
            }
            slicePool = Arrays.copyOf(slicePool, next);
        }
        for (int i = 0; i < required; i++) {
            if (slicePool[i] == null) {
                slicePool[i] = new SecondarySliceRecorder();
            }
        }
    }

    private static final class LayerPlan {
        boolean prepared;
        int itemCount;
        Object[] items = new Object[32];
        int[] sliceSlots = new int[32];

        void ensureCapacity(final int required) {
            if (required <= items.length) {
                return;
            }
            int next = items.length;
            while (next < required) {
                next <<= 1;
            }
            items = Arrays.copyOf(items, next);
            sliceSlots = Arrays.copyOf(sliceSlots, next);
        }

        void clearReferences() {
            if (itemCount > 0) {
                Arrays.fill(items, 0, itemCount, null);
                itemCount = 0;
            }
            prepared = false;
        }
    }
}
