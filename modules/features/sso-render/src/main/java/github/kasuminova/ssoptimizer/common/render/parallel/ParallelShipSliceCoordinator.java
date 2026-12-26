package github.kasuminova.ssoptimizer.common.render.parallel;

import com.fs.graphics.FrameBufferObject;
import com.fs.graphics.LayeredRenderable;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.api.combat.listeners.CombatListenerManagerAPI;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.settings.StarfarerSettings;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.parallel.OrderedSlotBatch;
import github.kasuminova.flare2d.parallel.SlotState;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.ParallelRecordFallbackException;
import github.kasuminova.flare2d.bridge.opengl.state.SecondarySliceRecorder;
import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.render.list.RetainedListManager;
import github.kasuminova.ssoptimizer.common.render.parallel.ShipRenderClassifier.ParallelItemKind;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderQueue;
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
 * 协调跨舰体与导弹/弹丸图层的单屏障去连续化并行录制、单船或轻量微块受控回退与主线程保序拼接。
 * 所有主线程复用数组仅在主渲染线程访问；工作线程只写入各自独占下标的 {@link SecondarySliceRecorder}。
 */
public final class ParallelShipSliceCoordinator {
    private static final Logger LOGGER = Logger.getLogger(ParallelShipSliceCoordinator.class);
    public static final int MIN_PARALLEL_SHIPS = 2;
    /** 连续导弹与弹丸按微块共享一个切片与 StateDedup，避免导弹海场景产生过多小批缓冲。 */
    public static final int LIGHTWEIGHT_CHUNK_SIZE = 16;
    private static final long UNEXPECTED_LOG_INTERVAL_NANOS = 5_000_000_000L;
    private static final CombatEngineLayers[] ALL_COMBAT_LAYERS = CombatEngineLayers.values();

    private static volatile boolean enabled =
            SsoConfig.getBoolean(SsoConfigSchema.RENDER_PARALLEL_SHIP_RECORD);
    private static final Set<Class<?>> SHIP_RENDER_LISTENER_CLASSES = new CopyOnWriteArraySet<>();
    private static volatile CombatListenerManagerAPI verifiedEmptyEngineListenerManager;
    private static final AtomicLong LAST_UNEXPECTED_LOG_NANOS = new AtomicLong();

    private static final LayerPlan[] LAYER_PLANS = createLayerPlans();
    private static final Set<Object> SEEN_PARALLEL_ITEMS = Collections.newSetFromMap(new IdentityHashMap<>(512));
    private static int[] parallelLayerSlots = new int[128];
    private static int[] parallelStartIndices = new int[128];
    private static int[] parallelCounts = new int[128];
    private static SecondarySliceRecorder[] slicePool = new SecondarySliceRecorder[128];
    private static final OrderedSlotBatch<CommandSegment> SLICE_SLOTS = new OrderedSlotBatch<>(128);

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
                || RetainedListManager.isRecordingList()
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
     * 跨全部可并行战斗图层一次性收集并按 LPT 顺序并行录制舰船、导弹与弹丸，再严格按枚举顺序拼接全部图层。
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

        int totalParallelTasks = 0;
        SEEN_PARALLEL_ITEMS.clear();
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
                totalParallelTasks = collectLayerPlan(slot, plan, layer, items, totalParallelTasks, SEEN_PARALLEL_ITEMS);
            }
        } finally {
            SEEN_PARALLEL_ITEMS.clear();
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
            if (totalParallelTasks >= MIN_PARALLEL_SHIPS) {
                dispatchParallelRecord(
                        totalParallelTasks,
                        scheduler,
                        verifiedManager,
                        taskIdx -> renderParallelTask(taskIdx, typedViewport));
                parallelDispatched = true;
            }

            for (final CombatEngineLayers layer : ALL_COMBAT_LAYERS) {
                if (isLayerExcluded(layer, excludedMask, hasHighOrdinalExcluded, excluded)) {
                    continue;
                }
                final int planSlot = ShipRenderClassifier.planSlotOf(layer);
                final T typedLayer = (T) layer;
                if (planSlot < 0) {
                    submittedParallel = false;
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
                submittedParallel = spliceLayerPlan(
                        plan, typedLayer, typedViewport, queue, parallelDispatched, submittedParallel);
            }
        } finally {
            if (parallelDispatched) {
                releaseParallelSlices(totalParallelTasks);
            }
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
        final int totalParallelTasks = collectLayerPlan(planSlot, plan, layer, items, 0, null);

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
            if (totalParallelTasks >= MIN_PARALLEL_SHIPS) {
                dispatchParallelRecord(
                        totalParallelTasks,
                        scheduler,
                        verifiedManager,
                        taskIdx -> renderParallelTask(taskIdx, typedViewport));
                parallelDispatched = true;
            }
            submittedParallel = spliceLayerPlan(
                    plan, typedLayer, typedViewport, queue, parallelDispatched, submittedParallel);
        } finally {
            if (parallelDispatched) {
                releaseParallelSlices(totalParallelTasks);
            }
            plan.clearReferences();
        }
    }

    private static <T extends Enum<T>, V> int collectLayerPlan(
            final int slot,
            final LayerPlan plan,
            final CombatEngineLayers layer,
            final Collection<LayeredRenderable<T, V>> items,
            int totalParallelTasks,
            final Set<Object> dedupSet) {
        plan.ensureCapacity(items.size());
        int count = 0;
        int openChunkTask = -1;
        int openChunkHead = -1;
        for (final LayeredRenderable<T, V> item : items) {
            if (count >= plan.items.length) {
                plan.ensureCapacity(count + 1);
            }
            plan.items[count] = item;
            final ParallelItemKind kind = ShipRenderClassifier.classifyItem(item, layer);
            if (kind == ParallelItemKind.SINGLE_SHIP && (dedupSet == null || dedupSet.add(item))) {
                openChunkTask = -1;
                openChunkHead = -1;
                ensureParallelTaskCapacity(totalParallelTasks + 1);
                parallelLayerSlots[totalParallelTasks] = slot;
                parallelStartIndices[totalParallelTasks] = count;
                parallelCounts[totalParallelTasks] = 1;
                plan.sliceSlots[count] = totalParallelTasks;
                plan.chunkLengths[count] = 1;
                totalParallelTasks++;
            } else if (kind == ParallelItemKind.LIGHTWEIGHT_BATCHABLE && (dedupSet == null || dedupSet.add(item))) {
                if (openChunkTask >= 0 && parallelCounts[openChunkTask] < LIGHTWEIGHT_CHUNK_SIZE) {
                    parallelCounts[openChunkTask]++;
                    plan.chunkLengths[openChunkHead]++;
                    plan.sliceSlots[count] = -1;
                    plan.chunkLengths[count] = 0;
                } else {
                    ensureParallelTaskCapacity(totalParallelTasks + 1);
                    parallelLayerSlots[totalParallelTasks] = slot;
                    parallelStartIndices[totalParallelTasks] = count;
                    parallelCounts[totalParallelTasks] = 1;
                    plan.sliceSlots[count] = totalParallelTasks;
                    plan.chunkLengths[count] = 1;
                    openChunkTask = totalParallelTasks;
                    openChunkHead = count;
                    totalParallelTasks++;
                }
            } else {
                // 遇到串行实体立即封口前一个轻量微块，保证拼接时严格维持原始绘制次序。
                openChunkTask = -1;
                openChunkHead = -1;
                plan.sliceSlots[count] = -1;
                plan.chunkLengths[count] = 1;
            }
            count++;
        }
        plan.itemCount = count;
        plan.prepared = true;
        return totalParallelTasks;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Enum<T>, V> void renderParallelTask(final int taskIdx, final V typedViewport) {
        final int slot = parallelLayerSlots[taskIdx];
        final LayerPlan plan = LAYER_PLANS[slot];
        final T typedLayer = (T) ShipRenderClassifier.LPT_PARALLEL_LAYERS[slot];
        final int start = parallelStartIndices[taskIdx];
        final int end = start + parallelCounts[taskIdx];
        for (int idx = start; idx < end; idx++) {
            ((LayeredRenderable<T, V>) plan.items[idx]).render(typedLayer, typedViewport);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Enum<T>, V> boolean spliceLayerPlan(
            final LayerPlan plan,
            final T typedLayer,
            final V typedViewport,
            final RenderQueue queue,
            final boolean parallelDispatched,
            boolean submittedParallel) {
        for (int i = 0; i < plan.itemCount; ) {
            final int chunkLen = Math.max(1, plan.chunkLengths[i]);
            final int sliceIdx = parallelDispatched ? plan.sliceSlots[i] : -1;
            if (sliceIdx >= 0) {
                final SlotState slotState = SLICE_SLOTS.state(sliceIdx);
                if (slotState == SlotState.READY) {
                    final CommandSegment segment = SLICE_SLOTS.takePayload(sliceIdx);
                    if (segment != null) {
                        if (!submittedParallel) {
                            BridgeSupport.flushVertexStream();
                            submittedParallel = true;
                        }
                        try {
                            queue.submitSegment(segment);
                        } catch (Throwable submitFailure) {
                            segment.discardFrom(0, submitFailure);
                            throw submitFailure;
                        }
                        BridgeSupport.applySecondarySliceState(slicePool[sliceIdx]);
                    }
                    i += chunkLen;
                    continue;
                }
                if (slotState == SlotState.EMPTY) {
                    i += chunkLen;
                    continue;
                }
            }
            submittedParallel = false;
            final int serialEnd = Math.min(plan.itemCount, i + chunkLen);
            for (int k = i; k < serialEnd; k++) {
                renderSerialItem((LayeredRenderable<T, V>) plan.items[k], typedLayer, typedViewport);
            }
            i = serialEnd;
        }
        return submittedParallel;
    }

    /**
     * 可测试的去连续化 Scatter-Gather 并行录制与保序拼接引擎（单实体粒度）。
     */
    static void executeScatterGather(final int totalItems,
                                     final int[] itemToTaskSlot,
                                     final int[] dispatchOrder,
                                     final int minParallelShips,
                                     final RenderQueue queue,
                                     final JobScheduler scheduler,
                                     final CombatListenerManagerAPI verifiedEmptyListenerManager,
                                     final IntConsumer itemRenderer) {
        final int[] chunkLengths = new int[totalItems];
        Arrays.fill(chunkLengths, 1);
        final int[] taskCounts = new int[dispatchOrder.length];
        Arrays.fill(taskCounts, 1);
        executeChunkedScatterGather(
                totalItems,
                itemToTaskSlot,
                chunkLengths,
                dispatchOrder,
                taskCounts,
                minParallelShips,
                queue,
                scheduler,
                verifiedEmptyListenerManager,
                itemRenderer);
    }

    /**
     * 可测试的分块 Scatter-Gather 并行录制与保序拼接引擎：
     * 每个任务覆盖 {@code [taskStarts[t], taskStarts[t] + taskCounts[t])} 连续区间，
     * 并在回放阶段严格按 {@code 0..totalItems-1} 拼接，单块回退时原位按序重录整个块。
     */
    static void executeChunkedScatterGather(final int totalItems,
                                            final int[] itemToTaskSlot,
                                            final int[] chunkLengths,
                                            final int[] taskStarts,
                                            final int[] taskCounts,
                                            final int minParallelTasks,
                                            final RenderQueue queue,
                                            final JobScheduler scheduler,
                                            final CombatListenerManagerAPI verifiedEmptyListenerManager,
                                            final IntConsumer itemRenderer) {
        final int totalParallel = taskStarts.length;
        boolean parallelDispatched = false;
        boolean submittedParallel = false;
        try {
            if (totalParallel >= minParallelTasks) {
                dispatchParallelRecord(
                        totalParallel,
                        scheduler,
                        verifiedEmptyListenerManager,
                        taskIdx -> {
                            final int start = taskStarts[taskIdx];
                            final int end = start + taskCounts[taskIdx];
                            for (int idx = start; idx < end; idx++) {
                                itemRenderer.accept(idx);
                            }
                        });
                parallelDispatched = true;
            }
            for (int itemIdx = 0; itemIdx < totalItems; ) {
                final int chunkLen = Math.max(1, chunkLengths[itemIdx]);
                final int sliceIdx = parallelDispatched ? itemToTaskSlot[itemIdx] : -1;
                if (sliceIdx >= 0) {
                    final SlotState slotState = SLICE_SLOTS.state(sliceIdx);
                    if (slotState == SlotState.READY) {
                        final CommandSegment segment = SLICE_SLOTS.takePayload(sliceIdx);
                        if (segment != null) {
                            if (!submittedParallel) {
                                BridgeSupport.flushVertexStream();
                                submittedParallel = true;
                            }
                            try {
                                queue.submitSegment(segment);
                            } catch (Throwable submitFailure) {
                                segment.discardFrom(0, submitFailure);
                                throw submitFailure;
                            }
                            BridgeSupport.applySecondarySliceState(slicePool[sliceIdx]);
                        }
                        itemIdx += chunkLen;
                        continue;
                    }
                    if (slotState == SlotState.EMPTY) {
                        itemIdx += chunkLen;
                        continue;
                    }
                }
                submittedParallel = false;
                final int serialEnd = Math.min(totalItems, itemIdx + chunkLen);
                for (int k = itemIdx; k < serialEnd; k++) {
                    itemRenderer.accept(k);
                }
                itemIdx = serialEnd;
            }
        } finally {
            if (parallelDispatched) {
                releaseParallelSlices(totalParallel);
            }
        }
    }

    private static void releaseParallelSlices(final int totalParallel) {
        SLICE_SLOTS.reset(CommandSegment::release);
        for (int i = 0; i < totalParallel; i++) {
            slicePool[i].discardRecordedCommands();
        }
    }

    private static void dispatchParallelRecord(final int totalParallel,
                                               final JobScheduler scheduler,
                                               final CombatListenerManagerAPI verifiedEmptyListenerManager,
                                               final IntConsumer taskRunner) {
        ensureSlicePoolCapacity(totalParallel);
        SLICE_SLOTS.reset(CommandSegment::release);
        SLICE_SLOTS.reserve(totalParallel);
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
                    Throwable sliceFailure = null;
                    try {
                        taskRunner.accept(taskIdx);
                        BridgeSupport.flushVertexStream();
                    } catch (ParallelRecordFallbackException fallback) {
                        BridgeSupport.abortSecondarySlice(slice, fallback.reason());
                        sliceFailure = fallback;
                    } catch (Throwable unexpected) {
                        BridgeSupport.abortSecondarySlice(slice, unexpected.getClass().getSimpleName());
                        logUnexpectedSliceError(unexpected);
                        sliceFailure = unexpected;
                    } finally {
                        BridgeSupport.endSecondarySlice();
                    }
                    if (sliceFailure != null || slice.isFallback()) {
                        slice.discardRecordedCommands();
                        SLICE_SLOTS.fail(taskIdx, sliceFailure != null
                                ? sliceFailure
                                : ParallelRecordFallbackException.BLOCKING_GL_CALL);
                    } else {
                        final CommandSegment segment = slice.detachSegment();
                        if (segment == null) {
                            SLICE_SLOTS.completeEmpty(taskIdx);
                        } else {
                            SLICE_SLOTS.completeReady(taskIdx, segment);
                        }
                    }
                }
            });
            SLICE_SLOTS.cancelPending();
            dispatchSucceeded = true;
        } finally {
            BridgeSupport.exitParallelRenderPhase();
            verifiedEmptyEngineListenerManager = null;
            if (!dispatchSucceeded) {
                releaseParallelSlices(totalParallel);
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
            RetainedListManager.clearIncompleteCaptureIfActive();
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
            LOGGER.warn("[SSOptimizer] 并行渲染切片录制发生未预期异常，已丢弃该切片并交回主线程串行重录", unexpected);
        }
    }

    private static void ensureParallelTaskCapacity(final int required) {
        if (required <= parallelLayerSlots.length) {
            return;
        }
        int next = parallelLayerSlots.length;
        while (next < required) {
            next <<= 1;
        }
        parallelLayerSlots = Arrays.copyOf(parallelLayerSlots, next);
        parallelStartIndices = Arrays.copyOf(parallelStartIndices, next);
        parallelCounts = Arrays.copyOf(parallelCounts, next);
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
        int[] chunkLengths = new int[32];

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
            chunkLengths = Arrays.copyOf(chunkLengths, next);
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
