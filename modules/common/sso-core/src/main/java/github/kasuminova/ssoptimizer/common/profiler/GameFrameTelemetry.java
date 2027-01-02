package github.kasuminova.ssoptimizer.common.profiler;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import github.kasuminova.ssoptimizer.api.symbol.RuntimeSymbolTranslator;
import github.kasuminova.ssoptimizer.bootstrap.ServiceRegistry;
import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.runtime.SsoVersion;
import github.kasuminova.ssoptimizer.util.digest.Digests;
import github.kasuminova.ssoptimizer.util.jvm.ProcessSchedulingInfo;
import github.kasuminova.ssoptimizer.util.jvm.ProcessSchedulingProbe;
import github.kasuminova.ssoptimizer.util.mod.ModClassIndex;
import jdk.jfr.FlightRecorder;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * SSOptimizer 游戏端观测状态机：协调会话/环境周期元数据、阶段嵌套、主循环逻辑帧边界、
 * 权威战斗推进量累加、每帧互斥等待汇总与低频内存快照。
 */
public final class GameFrameTelemetry {

    public static final int  EVENT_SCHEMA_VERSION = 1;
    public static final long MISSING_ID           = -1L;

    private static final Logger LOGGER = Logger.getLogger(GameFrameTelemetry.class);

    private static final long MEMORY_SAMPLE_INTERVAL_NANOS = 250_000_000L;
    private static final int  MAX_MOD_SUMMARY_CHARS        = 2048;
    // 只接受完整的开关、数值及容量选项。系统属性、路径、代理和应用参数不写入录制。
    private static final Pattern PERFORMANCE_OPTION = Pattern.compile(
            "-X(?:m[sxn]|ss)[0-9]+[kKmMgGtT]?|-X(?:int|mixed|comp|batch|noclassgc)"
                    + "|-XX:(?:[+-][A-Za-z][A-Za-z0-9_]*|[A-Za-z][A-Za-z0-9_]*=-?[0-9]+(?:[.][0-9]+)?[kKmMgGtT]?)");

    private static final AtomicLong    SESSION_ID_SEQ      = new AtomicLong(1L);
    private static final AtomicLong    PHASE_ID_SEQ        = new AtomicLong(1L);
    private static final AtomicLong    FRAME_ID_SEQ        = new AtomicLong(1L);
    private static final Set<String>   EXPORTED_CLASSES    = new HashSet<>();
    private static final AtomicBoolean PERIODIC_REGISTERED = new AtomicBoolean(false);

    private static volatile long        activeSessionId   = MISSING_ID;
    private static volatile SessionInfo activeSessionInfo = SessionInfo.EMPTY;
    private static volatile DriverInfo  driverInfo        = DriverInfo.UNKNOWN;

    private static volatile CachedGameMetadata cachedGameMetadata = CachedGameMetadata.EMPTY;

    private static volatile Supplier<ProcessSchedulingInfo> processSchedulingProbe = ProcessSchedulingProbe::sampleLinuxProcess;

    private static volatile Supplier<String> threadPriorityProbe = ProcessSchedulingProbe::sampleLinuxCurrentThreadPriority;
    private static volatile String           mainThreadPriority  = "";

    private static volatile @Nullable LongConsumer frameIdListener;
    private static volatile @Nullable LongSupplier ringAllocatedBytesSupplier;
    private static volatile @Nullable LongSupplier ringPeakBytesSupplier;

    private static volatile Runnable[] frameEndHooks = new Runnable[0];

    private static volatile long currentRootPhaseId     = MISSING_ID;
    private static volatile long currentActivePhaseId   = MISSING_ID;
    private static volatile long currentSaveLoadPhaseId = MISSING_ID;
    private static volatile long latestFrameId          = MISSING_ID;

    private static volatile @Nullable GameFlowPhase currentRootPhaseKind;
    private static volatile @Nullable GameFlowPhase currentNestedPhaseKind;

    private static volatile SsoJfrEvents.@Nullable SsoLoadStageEvent activeRootLoadStage;

    private static final ThreadLocal<ActiveFrame>   ACTIVE_FRAME       = new ThreadLocal<>();
    private static final @Nullable BufferPoolMXBean DIRECT_BUFFER_POOL = findDirectBufferPool();

    private GameFrameTelemetry() {
    }

    public record SessionInfo(
            long sessionId,
            String build,
            String gameBuild,
            String namespace,
            ProfileEvent profileEvent,
            int intervalMs,
            String enabledGroups,
            String thresholds
    ) {

        static final SessionInfo EMPTY = new SessionInfo(
                MISSING_ID, "unknown", "unknown", "unknown",
                ProfileEvent.CPU, 1, "", "");

    }

    private record DriverInfo(
            String vendor,
            String renderer,
            String version,
            String flareTier,
            String driverProfile,
            boolean sharedContextLockActive,
            String renderThreadPriority
    ) {

        static final DriverInfo UNKNOWN = new DriverInfo("", "", "", "UNKNOWN", "UNKNOWN", false, "");

    }

    private record CachedGameMetadata(
            String gameBuild,
            int widthPx,
            int heightPx,
            float uiScale,
            boolean vsync,
            int maxFps,
            List<String> enabledMods
    ) {

        static final CachedGameMetadata EMPTY = new CachedGameMetadata(
                "unknown", 0, 0, 1.0f, false, 0, List.of());

    }

    private record ModEntrySnapshot(
            String modId,
            String modName,
            String modVersion,
            boolean utility,
            String jarName,
            String packagePrefixes
    ) {
    }

    private static final class WaitBucket {

        long exclusiveNs;
        int  count;

    }

    static final class ActiveFrame {

        long    frameId;
        long    phaseId;
        long    simDeltaNs;
        boolean paused;
        float   timeScale;
        boolean recordEvent;
        long    lastMemorySampleNanos;

        SsoJfrEvents.@Nullable SsoFrameEvent event;
        final Map<String, WaitBucket>        waitBuckets = new HashMap<>(8);

        void reset(final long frameId,
                   final long phaseId,
                   final SsoJfrEvents.@Nullable SsoFrameEvent event,
                   final boolean recordEvent) {
            this.frameId = frameId;
            this.phaseId = phaseId;
            this.simDeltaNs = 0L;
            this.paused = false;
            this.timeScale = 1.0f;
            this.event = event;
            this.recordEvent = recordEvent;
            this.waitBuckets.clear();
        }

    }

    public static void setFrameIdListener(final @Nullable LongConsumer listener) {
        frameIdListener = listener;
    }

    /**
     * 注册逻辑帧结束时的同步清理与汇总回调（在主循环帧结束前触发）。
     */
    public static synchronized void addFrameEndHook(final @Nullable Runnable hook) {
        if (hook == null) {
            return;
        }
        final Runnable[] current = frameEndHooks;
        for (final Runnable existing : current) {
            if (existing == hook) {
                return;
            }
        }
        final Runnable[] next = Arrays.copyOf(current, current.length + 1);
        next[current.length] = hook;
        frameEndHooks = next;
    }

    public static void setRingMemorySuppliers(final @Nullable LongSupplier allocatedBytes,
                                              final @Nullable LongSupplier peakBytes) {
        ringAllocatedBytesSupplier = allocatedBytes;
        ringPeakBytesSupplier = peakBytes;
    }

    public static void setSchedulingProbes(final @Nullable Supplier<ProcessSchedulingInfo> processProbe,
                                           final @Nullable Supplier<String> currentThreadPriorityProbe) {
        if (processProbe != null) {
            processSchedulingProbe = processProbe;
        }
        if (currentThreadPriorityProbe != null) {
            threadPriorityProbe = currentThreadPriorityProbe;
            mainThreadPriority = "";
        }
    }

    public static void updateDriverInfo(final @Nullable String vendor,
                                        final @Nullable String renderer,
                                        final @Nullable String version,
                                        final @Nullable String flareTier) {
        updateDriverInfo(vendor, renderer, version, flareTier, "UNKNOWN", false, "");
    }

    public static void updateDriverInfo(final @Nullable String vendor,
                                        final @Nullable String renderer,
                                        final @Nullable String version,
                                        final @Nullable String flareTier,
                                        final @Nullable String driverProfile,
                                        final boolean sharedContextLockActive,
                                        final @Nullable String renderThreadPriority) {
        final String safeTier = safeString(flareTier);
        final String safeProfile = safeString(driverProfile);
        driverInfo = new DriverInfo(
                safeString(vendor),
                safeString(renderer),
                safeString(version),
                safeTier.isEmpty() ? "UNKNOWN" : safeTier,
                safeProfile.isEmpty() ? "UNKNOWN" : safeProfile,
                sharedContextLockActive,
                safeString(renderThreadPriority));
        // 渲染上下文就绪后原生库已加载，清空早期缓存的纯 Java 优先级以便下一帧补采 OS 优先级。
        mainThreadPriority = "";
    }

    public static void ensurePeriodicMetadataRegistered() {
        if (!PERIODIC_REGISTERED.compareAndSet(false, true)) {
            return;
        }
        try {
            if (!FlightRecorder.isAvailable()) {
                return;
            }
            FlightRecorder.addPeriodicEvent(SsoJfrEvents.SsoSessionEvent.class, GameFrameTelemetry::emitSessionEvent);
            FlightRecorder.addPeriodicEvent(SsoJfrEvents.SsoEnvironmentEvent.class, GameFrameTelemetry::emitEnvironmentEvent);
            FlightRecorder.addPeriodicEvent(SsoJfrEvents.SsoModCodeSourceEvent.class, GameFrameTelemetry::emitModCodeSourceEvents);
            FlightRecorder.addPeriodicEvent(SsoJfrEvents.SsoModClassEvent.class, GameFrameTelemetry::emitModClasses);
            FlightRecorder.addPeriodicEvent(SsoJfrEvents.SsoMemoryPoolEvent.class, GameFrameTelemetry::emitMemoryPools);
            FlightRecorder.addPeriodicEvent(SsoJfrEvents.SsoThreadPoolEvent.class, GameFrameTelemetry::emitThreadPoolEvents);
        } catch (final LinkageError | RuntimeException e) {
            LOGGER.warn("[SSO-Profiler] 注册 JFR 周期回调失败", e);
        }
    }

    /**
     * 在 {@code Recording.start()} 之前准备会话元数据，确保首个 Chunk 的 {@code beginChunk} 周期回调读取到有效会话 ID。
     */
    public static long prepareSession(final ProfileEvent event,
                                      final int intervalMs,
                                      final @Nullable String enabledGroups,
                                      final @Nullable String thresholds) {
        ensurePeriodicMetadataRegistered();
        final long sessionId = SESSION_ID_SEQ.getAndIncrement();
        final String build = resolveSsoBuild();
        final String namespace = resolveNamespace();
        final String gameBuild = resolveGameBuild();
        activeSessionId = sessionId;
        activeSessionInfo = new SessionInfo(
                sessionId,
                build,
                gameBuild,
                namespace,
                event,
                intervalMs,
                safeString(enabledGroups),
                safeString(thresholds));
        return sessionId;
    }

    static long activeSessionId() {
        return activeSessionId;
    }

    public static void recordTexturePrepStats(final @Nullable String trigger,
                                              final long budgetBytes,
                                              final long peakReadyBytes,
                                              final long currentReadyBytes,
                                              final int preparedDeferred,
                                              final int preparedReady,
                                              final long preparedReadyBytes,
                                              final int droppedBeforeDecode,
                                              final long droppedBeforeDecodeBytes,
                                              final int droppedAfterDecode,
                                              final long droppedAfterDecodeBytes,
                                              final int consumedReadyHit,
                                              final long consumedReadyBytes,
                                              final int consumedDeferred,
                                              final int consumedReDecodeEager,
                                              final int consumedReDecodeCompressed,
                                              final int foregroundClaimed,
                                              final int unconsumedCleared,
                                              final long unconsumedClearedBytes,
                                              final @Nullable String topDroppedPrefixes,
                                              final @Nullable String topReDecodedPrefixes,
                                              final @Nullable String topUnconsumedPrefixes) {
        final SsoJfrEvents.SsoTexturePrepStatsEvent event = new SsoJfrEvents.SsoTexturePrepStatsEvent();
        if (!event.isEnabled()) {
            return;
        }
        event.phaseId = currentActivePhaseId;
        event.trigger = safeString(trigger);
        event.budgetBytes = budgetBytes;
        event.peakReadyBytes = peakReadyBytes;
        event.currentReadyBytes = currentReadyBytes;
        event.preparedDeferred = preparedDeferred;
        event.preparedReady = preparedReady;
        event.preparedReadyBytes = preparedReadyBytes;
        event.droppedBeforeDecode = droppedBeforeDecode;
        event.droppedBeforeDecodeBytes = droppedBeforeDecodeBytes;
        event.droppedAfterDecode = droppedAfterDecode;
        event.droppedAfterDecodeBytes = droppedAfterDecodeBytes;
        event.consumedReadyHit = consumedReadyHit;
        event.consumedReadyBytes = consumedReadyBytes;
        event.consumedDeferred = consumedDeferred;
        event.consumedReDecodeEager = consumedReDecodeEager;
        event.consumedReDecodeCompressed = consumedReDecodeCompressed;
        event.foregroundClaimed = foregroundClaimed;
        event.unconsumedCleared = unconsumedCleared;
        event.unconsumedClearedBytes = unconsumedClearedBytes;
        event.topDroppedPrefixes = safeString(topDroppedPrefixes);
        event.topReDecodedPrefixes = safeString(topReDecodedPrefixes);
        event.topUnconsumedPrefixes = safeString(topUnconsumedPrefixes);
        event.commit();
    }

    private static void emitThreadPoolEvents() {
        final long sessionId = activeSessionId;
        if (sessionId == MISSING_ID) {
            return;
        }
        ThreadPoolRegistry.emitPeriodicEvents(sessionId);
    }

    public static void endSession() {
        activeSessionId = MISSING_ID;
        activeSessionInfo = SessionInfo.EMPTY;
        synchronized (EXPORTED_CLASSES) {
            EXPORTED_CLASSES.clear();
        }
    }

    public static long onEnterRootPhase(final @Nullable GameFlowPhase phase) {
        if (phase == null) {
            return MISSING_ID;
        }
        final long previous = currentRootPhaseId;
        final GameFlowPhase previousKind = currentRootPhaseKind;
        if (previous != MISSING_ID) {
            emitPhaseBoundary(previous, MISSING_ID, previousKind != null ? previousKind.name() : "UNKNOWN", "EXIT_PREVIOUS");
        }
        final long nextId = PHASE_ID_SEQ.getAndIncrement();
        currentRootPhaseId = nextId;
        currentRootPhaseKind = phase;
        currentSaveLoadPhaseId = MISSING_ID;
        currentNestedPhaseKind = null;
        currentActivePhaseId = nextId;
        if (phase != GameFlowPhase.STARTUP && phase != GameFlowPhase.EXIT) {
            refreshCachedGameMetadata();
        }
        emitPhaseBoundary(nextId, MISSING_ID, phase.name(), "ENTER");
        return nextId;
    }

    public static long onBeginNestedPhase(final @Nullable GameFlowPhase phase) {
        if (phase == null) {
            return MISSING_ID;
        }
        final long parentId = currentRootPhaseId;
        final long nextId = PHASE_ID_SEQ.getAndIncrement();
        currentSaveLoadPhaseId = nextId;
        currentNestedPhaseKind = phase;
        currentActivePhaseId = nextId;
        emitPhaseBoundary(nextId, parentId, phase.name(), "ENTER");
        return nextId;
    }

    public static void onEndNestedPhase(final @Nullable GameFlowPhase phase) {
        final long nestedId = currentSaveLoadPhaseId;
        if (nestedId != MISSING_ID) {
            emitPhaseBoundary(nestedId, currentRootPhaseId, phase != null ? phase.name() : "UNKNOWN", "EXIT");
            currentSaveLoadPhaseId = MISSING_ID;
        }
        currentNestedPhaseKind = null;
        currentActivePhaseId = currentRootPhaseId;
    }

    public static @Nullable GameFlowPhase currentRootPhase() {
        return currentRootPhaseKind;
    }

    public static @Nullable GameFlowPhase currentNestedPhase() {
        return currentNestedPhaseKind;
    }

    public static long latestFrameId() {
        return latestFrameId;
    }

    public static long currentPhaseId() {
        return currentActivePhaseId;
    }

    public static long currentFrameId() {
        final ActiveFrame frame = ACTIVE_FRAME.get();
        return frame != null ? frame.frameId : MISSING_ID;
    }

    /**
     * 当前线程是否处于已启用帧观测的活动逻辑帧内，用于关闭录制时快速跳过场景统计查询。
     */
    public static boolean isFrameTelemetryActive() {
        final ActiveFrame frame = ACTIVE_FRAME.get();
        return frame != null && frame.frameId != MISSING_ID && frame.recordEvent;
    }

    /**
     * 在主循环 {@code GLListManager.nextFrame()} 处开启一帧；若上一帧正常走完循环回到此处，则先以 {@code COMPLETE} 闭合。
     */
    public static long beginFrame() {
        if (mainThreadPriority.isEmpty()) {
            captureMainThreadPriority();
        }
        final ActiveFrame existing = ACTIVE_FRAME.get();
        if (existing != null && existing.frameId != MISSING_ID) {
            endFrame("COMPLETE");
        }
        final long frameId = FRAME_ID_SEQ.getAndIncrement();
        latestFrameId = frameId;
        final long phaseId = currentActivePhaseId;
        final SsoJfrEvents.SsoFrameEvent event = new SsoJfrEvents.SsoFrameEvent();
        final boolean enabled = event.isEnabled();
        if (enabled) {
            event.begin();
        }
        ActiveFrame frame = ACTIVE_FRAME.get();
        if (frame == null) {
            frame = new ActiveFrame();
            ACTIVE_FRAME.set(frame);
        }
        frame.reset(frameId, phaseId, enabled ? event : null, enabled);
        notifyFrameIdListener(frameId);
        return frameId;
    }

    /**
     * 累加本帧由权威战斗推进点（{@code CombatEngine.advanceInner}）消耗的实际模拟步长。
     */
    public static void recordCombatSimAdvance(final float effectiveDeltaSeconds,
                                              final boolean paused,
                                              final float timeScale) {
        final ActiveFrame frame = ACTIVE_FRAME.get();
        if (frame == null || frame.frameId == MISSING_ID) {
            return;
        }
        frame.paused = paused;
        if (Float.isFinite(timeScale) && timeScale >= 0.0f) {
            frame.timeScale = timeScale;
        }
        if (!paused && Float.isFinite(effectiveDeltaSeconds) && effectiveDeltaSeconds > 0.0f) {
            frame.simDeltaNs += Math.round((double) effectiveDeltaSeconds * 1_000_000_000.0);
        }
    }

    /**
     * 闭合当前逻辑帧并按帧结算等待汇总与低频内存快照。
     */
    public static void endFrame(final @Nullable String status) {
        final ActiveFrame frame = ACTIVE_FRAME.get();
        if (frame == null || frame.frameId == MISSING_ID) {
            notifyFrameIdListener(MISSING_ID);
            return;
        }
        final long frameId = frame.frameId;
        final long phaseId = frame.phaseId;
        final long simDeltaNs = frame.simDeltaNs;
        final boolean paused = frame.paused;
        final float timeScale = frame.timeScale;
        final SsoJfrEvents.SsoFrameEvent event = frame.event;
        final boolean recordEvent = frame.recordEvent;

        flushFrameWaitTotals(frame);
        SharedFrameWorkers.flushTelemetrySummary(frameId);
        runFrameEndHooks();
        maybeEmitMemoryStats(frame);

        frame.frameId = MISSING_ID;
        frame.event = null;
        frame.recordEvent = false;
        notifyFrameIdListener(MISSING_ID);

        if (recordEvent && event != null) {
            event.frameId = frameId;
            event.phaseId = phaseId;
            event.simDeltaNs = simDeltaNs;
            event.paused = paused;
            event.timeScale = timeScale;
            event.status = status != null ? status : "COMPLETE";
            event.end();
            if (event.shouldCommit()) {
                event.commit();
            }
        }
    }

    public static SsoJfrEvents.@Nullable SsoWorkEvent beginWork(final String kind) {
        final SsoJfrEvents.SsoWorkEvent event = new SsoJfrEvents.SsoWorkEvent();
        if (!event.isEnabled()) {
            return null;
        }
        event.frameId = currentFrameId();
        event.kind = kind;
        event.batchId = MISSING_ID;
        event.begin();
        return event;
    }

    public static void endWork(final SsoJfrEvents.@Nullable SsoWorkEvent event, final long batchId) {
        if (event == null) {
            return;
        }
        event.batchId = batchId;
        event.end();
        if (event.shouldCommit()) {
            event.commit();
        }
    }

    public static void recordSceneStats(final int ships,
                                        final int fighters,
                                        final int projectiles,
                                        final int missiles,
                                        final int particles) {
        final SsoJfrEvents.SsoSceneStatsEvent event = new SsoJfrEvents.SsoSceneStatsEvent();
        if (!event.isEnabled()) {
            return;
        }
        event.frameId = currentFrameId();
        event.ships = ships;
        event.fighters = fighters;
        event.projectiles = projectiles;
        event.missiles = missiles;
        event.particles = particles;
        event.commit();
    }

    private static final SsoJfrEvents.SsoEntityRenderStatsEvent ENTITY_RENDER_STATS_PROBE = new SsoJfrEvents.SsoEntityRenderStatsEvent();

    public static boolean isEntityRenderStatsEnabled() {
        return ENTITY_RENDER_STATS_PROBE.isEnabled();
    }

    public static void recordEntityRenderStats(final long frameId,
                                               final int intervals,
                                               final int parallelSlots,
                                               final int parallelItems,
                                               final int safeSerialSlots,
                                               final int strongBarriers,
                                               final int encodeFallbacks,
                                               final int shipParallel,
                                               final int shipFallback,
                                               final @Nullable String topFallbackReasons,
                                               final @Nullable String topBarrierTypes) {
        final SsoJfrEvents.SsoEntityRenderStatsEvent event = new SsoJfrEvents.SsoEntityRenderStatsEvent();
        if (!event.isEnabled()) {
            return;
        }
        event.frameId = frameId;
        event.intervals = intervals;
        event.parallelSlots = parallelSlots;
        event.parallelItems = parallelItems;
        event.safeSerialSlots = safeSerialSlots;
        event.strongBarriers = strongBarriers;
        event.encodeFallbacks = encodeFallbacks;
        event.shipParallel = shipParallel;
        event.shipFallback = shipFallback;
        event.topFallbackReasons = safeString(topFallbackReasons);
        event.topBarrierTypes = safeString(topBarrierTypes);
        event.commit();
    }

    public static void beginRootLoadStage(final @Nullable String stageKind, final @Nullable String detailTag) {
        endActiveLoadStageIfAny();
        final SsoJfrEvents.SsoLoadStageEvent event = new SsoJfrEvents.SsoLoadStageEvent();
        if (!event.isEnabled()) {
            return;
        }
        event.phaseId = currentActivePhaseId;
        event.stageKind = safeString(stageKind);
        event.detailTag = safeString(detailTag);
        event.begin();
        activeRootLoadStage = event;
    }

    public static void endActiveLoadStageIfAny() {
        final SsoJfrEvents.SsoLoadStageEvent event = activeRootLoadStage;
        if (event == null) {
            return;
        }
        activeRootLoadStage = null;
        event.itemCount = 0;
        event.end();
        if (event.shouldCommit()) {
            event.commit();
        }
    }

    /**
     * 开启不覆盖根阶段的局部加载子阶段，支持多线程并发独立闭合。未启用 JFR 事件时返回 null。
     */
    public static SsoJfrEvents.@Nullable SsoLoadStageEvent beginLoadStage(final @Nullable String stageKind,
                                                                          final @Nullable String detailTag) {
        final SsoJfrEvents.SsoLoadStageEvent event = new SsoJfrEvents.SsoLoadStageEvent();
        if (!event.isEnabled()) {
            return null;
        }
        event.phaseId = currentActivePhaseId;
        event.stageKind = safeString(stageKind);
        event.detailTag = safeString(detailTag);
        event.begin();
        return event;
    }

    public static void endLoadStage(final SsoJfrEvents.@Nullable SsoLoadStageEvent event, final int itemCount) {
        if (event == null) {
            return;
        }
        event.itemCount = itemCount;
        event.end();
        if (event.shouldCommit()) {
            event.commit();
        }
    }

    public static SsoJfrEvents.@Nullable SsoSaveStageEvent beginSaveStage(final @Nullable String stageKind,
                                                                          final @Nullable String detailTag) {
        final SsoJfrEvents.SsoSaveStageEvent event = new SsoJfrEvents.SsoSaveStageEvent();
        if (!event.isEnabled()) {
            return null;
        }
        event.phaseId = currentActivePhaseId;
        event.stageKind = safeString(stageKind);
        event.detailTag = safeString(detailTag);
        event.begin();
        return event;
    }

    public static void endSaveStage(final SsoJfrEvents.@Nullable SsoSaveStageEvent event, final int itemCount) {
        if (event == null) {
            return;
        }
        event.itemCount = itemCount;
        event.end();
        if (event.shouldCommit()) {
            event.commit();
        }
    }

    /**
     * 累加等待耗时。主线程在活动帧内按原因合并，帧闭合时一次性发射 {@code sso.WaitTotal}；
     * 非帧上下文或辅助线程直接发射单条 {@code sso.WaitTotal}。
     */
    public static void recordWaitTotal(final @Nullable String ownerKind,
                                       final long ownerId,
                                       final long threadKey,
                                       final @Nullable String reason,
                                       final long exclusiveNs) {
        if (exclusiveNs <= 0L) {
            return;
        }
        final ActiveFrame frame = ACTIVE_FRAME.get();
        if (frame != null && frame.frameId != MISSING_ID
                && "FRAME".equals(ownerKind) && ownerId == frame.frameId) {
            final WaitBucket bucket = frame.waitBuckets.computeIfAbsent(
                    safeString(reason), k -> new WaitBucket());
            bucket.exclusiveNs += exclusiveNs;
            bucket.count++;
            return;
        }
        emitWaitTotalEvent(ownerKind, ownerId, threadKey, reason, exclusiveNs, 1);
    }

    private static void flushFrameWaitTotals(final ActiveFrame frame) {
        if (frame.waitBuckets.isEmpty()) {
            return;
        }
        final long threadKey = Thread.currentThread().threadId();
        for (final Map.Entry<String, WaitBucket> entry : frame.waitBuckets.entrySet()) {
            final WaitBucket bucket = entry.getValue();
            if (bucket.exclusiveNs > 0L) {
                emitWaitTotalEvent("FRAME", frame.frameId, threadKey, entry.getKey(), bucket.exclusiveNs, bucket.count);
            }
        }
        frame.waitBuckets.clear();
    }

    private static void emitWaitTotalEvent(final @Nullable String ownerKind,
                                           final long ownerId,
                                           final long threadKey,
                                           final @Nullable String reason,
                                           final long exclusiveNs,
                                           final int count) {
        final SsoJfrEvents.SsoWaitTotalEvent event = new SsoJfrEvents.SsoWaitTotalEvent();
        if (!event.isEnabled()) {
            return;
        }
        event.ownerKind = safeString(ownerKind);
        event.ownerId = ownerId;
        event.threadKey = threadKey;
        event.reason = safeString(reason);
        event.exclusiveNs = exclusiveNs;
        event.count = count;
        event.commit();
    }

    private static void emitMemoryPools() {
        emitMemoryPool("", false, ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage(), null);
        for (final MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            final MemoryUsage usage = pool.getUsage();
            if (usage != null) {
                emitMemoryPool(pool.getName(), pool.getType() == MemoryType.HEAP, usage, pool.getCollectionUsage());
            }
        }
    }

    private static void emitMemoryPool(final String name, final boolean heap,
                                       final MemoryUsage usage, final @Nullable MemoryUsage collection) {
        final SsoJfrEvents.SsoMemoryPoolEvent event = new SsoJfrEvents.SsoMemoryPoolEvent();
        event.poolName = name;
        event.heap = heap;
        event.used = usage.getUsed();
        event.committed = usage.getCommitted();
        event.max = usage.getMax();
        event.afterGcUsed = collection == null ? -1 : collection.getUsed();
        event.commit();
    }

    private static void maybeEmitMemoryStats(final ActiveFrame frame) {
        final SsoJfrEvents.SsoMemoryStatsEvent event = new SsoJfrEvents.SsoMemoryStatsEvent();
        if (!event.isEnabled()) {
            return;
        }
        final long now = System.nanoTime();
        if (frame.lastMemorySampleNanos != 0L && (now - frame.lastMemorySampleNanos) < MEMORY_SAMPLE_INTERVAL_NANOS) {
            return;
        }
        frame.lastMemorySampleNanos = now;
        event.frameId = frame.frameId;
        if (DIRECT_BUFFER_POOL != null) {
            event.directUsedBytes = DIRECT_BUFFER_POOL.getMemoryUsed();
            event.directCount = DIRECT_BUFFER_POOL.getCount();
        } else {
            event.directUsedBytes = -1L;
            event.directCount = -1L;
        }
        final LongSupplier ringAlloc = ringAllocatedBytesSupplier;
        final LongSupplier ringPeak = ringPeakBytesSupplier;
        event.ringAllocatedBytes = ringAlloc != null ? ringAlloc.getAsLong() : -1L;
        event.ringPeakBytes = ringPeak != null ? ringPeak.getAsLong() : -1L;
        event.texResidentBytes = -1L;
        event.commit();
    }

    private static void emitPhaseBoundary(final long phaseId,
                                          final long parentPhaseId,
                                          final String kind,
                                          final String boundary) {
        final SsoJfrEvents.SsoPhaseEvent event = new SsoJfrEvents.SsoPhaseEvent();
        if (!event.isEnabled()) {
            return;
        }
        event.phaseId = phaseId;
        event.parentPhaseId = parentPhaseId;
        event.kind = safeString(kind);
        event.boundary = safeString(boundary);
        event.commit();
    }

    static void emitSessionEvent() {
        if (activeSessionId == MISSING_ID) {
            return;
        }
        final SsoJfrEvents.SsoSessionEvent event = new SsoJfrEvents.SsoSessionEvent();
        if (!event.isEnabled()) {
            return;
        }
        final SessionInfo info = activeSessionInfo;
        event.sessionId = info.sessionId();
        event.schemaVersion = EVENT_SCHEMA_VERSION;
        event.build = info.build();
        event.gameBuild = info.gameBuild();
        event.namespace = info.namespace();
        event.preset = "standard";
        event.profileEvent = info.profileEvent().configValue();
        event.intervalMs = info.intervalMs();
        event.enabledGroups = info.enabledGroups();
        event.thresholds = info.thresholds();
        event.commit();
        // 每块独立携带已加载类，避免滚动淘汰遗失索引。endChunk 只写本块新增与撤销。
        synchronized (EXPORTED_CLASSES) {
            EXPORTED_CLASSES.clear();
            emitModClasses();
        }
    }

    static String performanceOptions(final List<String> arguments) {
        return arguments.stream().filter(PERFORMANCE_OPTION.asMatchPredicate()).collect(Collectors.joining(" "));
    }

    static void emitEnvironmentEvent() {
        if (activeSessionId == MISSING_ID) {
            return;
        }
        final SsoJfrEvents.SsoEnvironmentEvent event = new SsoJfrEvents.SsoEnvironmentEvent();
        if (!event.isEnabled()) {
            return;
        }
        final DriverInfo driver = driverInfo;
        final List<ModEntrySnapshot> mods = collectSanitizedMods();
        final StringBuilder modHashInput = new StringBuilder(mods.size() * 32);
        final StringBuilder summary = new StringBuilder(Math.min(MAX_MOD_SUMMARY_CHARS, mods.size() * 24));
        for (int i = 0; i < mods.size(); i++) {
            final ModEntrySnapshot m = mods.get(i);
            final String token = m.modId() + "@" + m.modVersion();
            if (i > 0) {
                modHashInput.append('\n');
            }
            modHashInput.append(token);
            if (summary.length() + token.length() + 1 <= MAX_MOD_SUMMARY_CHARS) {
                if (!summary.isEmpty()) {
                    summary.append(',');
                }
                summary.append(token);
            }
        }

        event.sessionId = activeSessionId;
        event.osName = safeString(System.getProperty("os.name"));
        event.osArch = safeString(System.getProperty("os.arch"));
        event.cpuCores = Runtime.getRuntime().availableProcessors();
        event.javaVersion = Runtime.version().toString();
        event.jvmOptions = performanceOptions(ManagementFactory.getRuntimeMXBean().getInputArguments());
        event.glVendor = driver.vendor();
        event.glRenderer = driver.renderer();
        event.glVersion = driver.version();
        event.flareTier = driver.flareTier();
        event.driverProfile = driver.driverProfile();
        event.sharedContextLockActive = driver.sharedContextLockActive();
        final ProcessSchedulingInfo scheduling = sampleProcessSchedulingSafe();
        event.processAffinityMask = scheduling.affinityMask();
        event.affinityCores = scheduling.affinityCores();
        event.processPriority = scheduling.processPriority();
        event.ecoQos = scheduling.ecoQos();
        event.mainThreadPriority = mainThreadPriority;
        event.renderThreadPriority = driver.renderThreadPriority();
        populateDisplaySettings(event);
        event.ssoFlagsDigest = computeSsoFlagsDigest();
        event.modCount = mods.size();
        event.modListSha256 = mods.isEmpty()
                ? ""
                : Digests.sha256Hex(modHashInput.toString().getBytes(StandardCharsets.UTF_8));
        event.modsSummary = summary.toString();
        event.commit();
    }

    private static void emitModClasses() {
        synchronized (EXPORTED_CLASSES) {
            final long session = activeSessionId;
            if (session == MISSING_ID || !new SsoJfrEvents.SsoModClassEvent().isEnabled()) {
                return;
            }
            ModClassIndex.SHARED.forEachChange(EXPORTED_CLASSES, (className, owner) -> {
                final var event = new SsoJfrEvents.SsoModClassEvent();
                event.sessionId = session;
                event.modId = owner.id();
                event.modName = owner.name();
                event.className = className;
                event.commit();
            });
        }
    }

    static void emitModCodeSourceEvents() {
        if (activeSessionId == MISSING_ID) {
            return;
        }
        final SsoJfrEvents.SsoModCodeSourceEvent probe = new SsoJfrEvents.SsoModCodeSourceEvent();
        if (!probe.isEnabled()) {
            return;
        }
        final long sessionId = activeSessionId;
        final List<ModEntrySnapshot> mods = collectSanitizedMods();
        for (int i = 0; i < mods.size(); i++) {
            final ModEntrySnapshot mod = mods.get(i);
            final SsoJfrEvents.SsoModCodeSourceEvent event = new SsoJfrEvents.SsoModCodeSourceEvent();
            event.sessionId = sessionId;
            event.modId = mod.modId();
            event.modName = mod.modName();
            event.modVersion = mod.modVersion();
            event.jarName = mod.jarName();
            event.packagePrefixes = mod.packagePrefixes();
            event.commit();
        }
    }

    private static void populateDisplaySettings(final SsoJfrEvents.SsoEnvironmentEvent event) {
        try {
            final SettingsAPI settings = Global.getSettings();
            if (settings == null) {
                return;
            }
            event.widthPx = (int) Math.round(settings.getScreenWidthPixels());
            event.heightPx = (int) Math.round(settings.getScreenHeightPixels());
            event.uiScale = settings.getScreenScaleMult();
            event.vsync = settings.getBoolean("vsync");
            event.maxFps = settings.getInt("fps");
        } catch (final LinkageError | RuntimeException e) {
            LOGGER.debug("[SSO-Profiler] 读取游戏显示设置不可用（可能处于启动早期或单元测试环境）: " + e.getMessage());
        }
    }

    private static List<ModEntrySnapshot> collectSanitizedMods() {
        try {
            final SettingsAPI settings = Global.getSettings();
            if (settings == null) {
                return List.of();
            }
            final ModManagerAPI modManager = settings.getModManager();
            if (modManager == null) {
                return List.of();
            }
            final List<ModSpecAPI> enabled = modManager.getEnabledModsCopy();
            if (enabled == null || enabled.isEmpty()) {
                return List.of();
            }
            final List<ModEntrySnapshot> result = new ArrayList<>(enabled.size());
            for (final ModSpecAPI spec : enabled) {
                if (spec == null) {
                    continue;
                }
                result.add(new ModEntrySnapshot(
                        safeString(spec.getId()),
                        safeString(spec.getName()),
                        safeString(spec.getVersion()),
                        spec.isUtility(),
                        sanitizeJarNames(spec.getJars()),
                        extractPluginPackagePrefix(spec.getModPluginClassName())));
            }
            result.sort(Comparator.comparing(ModEntrySnapshot::modId));
            return result;
        } catch (final LinkageError | RuntimeException e) {
            LOGGER.debug("[SSO-Profiler] 读取已启用模组列表不可用（可能处于启动早期或单元测试环境）: " + e.getMessage());
            return List.of();
        }
    }

    static String sanitizeJarNames(final @Nullable List<String> rawJars) {
        if (rawJars == null || rawJars.isEmpty()) {
            return "";
        }
        final StringBuilder sb = new StringBuilder();
        for (final String raw : rawJars) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            final int slash = Math.max(raw.lastIndexOf('/'), raw.lastIndexOf('\\'));
            final String base = slash >= 0 ? raw.substring(slash + 1) : raw;
            if (base.isBlank()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(',');
            }
            sb.append(base);
        }
        return sb.toString();
    }

    static String extractPluginPackagePrefix(final @Nullable String pluginClassName) {
        if (pluginClassName == null || pluginClassName.isBlank()) {
            return "";
        }
        final String trimmed = pluginClassName.trim();
        final int lastDot = trimmed.lastIndexOf('.');
        if (lastDot <= 0) {
            return "";
        }
        final String pkg = trimmed.substring(0, lastDot);
        final int firstDot = pkg.indexOf('.');
        if (firstDot <= 0) {
            return pkg;
        }
        final int secondDot = pkg.indexOf('.', firstDot + 1);
        return secondDot > 0 ? pkg.substring(0, secondDot) : pkg;
    }

    private static String computeSsoFlagsDigest() {
        try {
            final SsoConfigData data = SsoConfig.current();
            final StringBuilder sb = new StringBuilder(256);
            for (final var option : SsoConfigSchema.allOptions()) {
                sb.append(option.key()).append('=').append(data.getValue(option)).append('\n');
            }
            return Digests.sha256Hex(sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (final RuntimeException e) {
            LOGGER.debug("[SSO-Profiler] 计算配置摘要失败: " + e.getMessage());
            return "";
        }
    }

    private static String resolveSsoBuild() {
        return SsoVersion.current();
    }

    /**
     * 独立录制探针没有安装游戏宿主的映射服务，此时标记命名空间未知。
     */
    private static String resolveNamespace() {
        final RuntimeSymbolTranslator translator = ServiceRegistry.getOrNull(RuntimeSymbolTranslator.class);
        return translator != null ? translator.namespace() : "unknown";
    }

    private static String resolveGameBuild() {
        try {
            final SettingsAPI settings = Global.getSettings();
            if (settings != null && settings.getVersionString() != null) {
                return settings.getVersionString();
            }
        } catch (final LinkageError | RuntimeException e) {
            LOGGER.debug("[SSO-Profiler] 读取游戏版本不可用: " + e.getMessage());
        }
        return "unknown";
    }

    private static @Nullable BufferPoolMXBean findDirectBufferPool() {
        try {
            for (final BufferPoolMXBean pool : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)) {
                if ("direct".equalsIgnoreCase(pool.getName())) {
                    return pool;
                }
            }
        } catch (final RuntimeException e) {
            LOGGER.warn("[SSO-Profiler] 获取 direct BufferPoolMXBean 失败", e);
        }
        return null;
    }

    private static void notifyFrameIdListener(final long frameId) {
        final LongConsumer listener = frameIdListener;
        if (listener != null) {
            listener.accept(frameId);
        }
    }

    private static void runFrameEndHooks() {
        final Runnable[] hooks = frameEndHooks;
        for (final Runnable hook : hooks) {
            try {
                hook.run();
            } catch (final RuntimeException e) {
                LOGGER.warn("[SSO-Profiler] 执行帧结束观测回调失败", e);
            }
        }
    }

    public record RuntimeDiagnosticSnapshot(
            String ssoBuild,
            String gameBuild,
            String namespace,
            @Nullable GameFlowPhase rootPhase,
            @Nullable GameFlowPhase nestedPhase,
            long latestFrameId,
            String glVendor,
            String glRenderer,
            String glVersion,
            String flareTier,
            int widthPx,
            int heightPx,
            float uiScale,
            boolean vsync,
            int maxFps,
            String jvmOptions,
            long directBufferCount,
            long directBufferUsedBytes,
            long ringAllocatedBytes,
            long ringPeakBytes,
            List<String> enabledMods
    ) {
    }

    /**
     * 在逻辑线程正常阶段切换时刷新游戏版本、显示设置与模组清单缓存，供后台诊断线程无锁读取。
     */
    public static void refreshCachedGameMetadata() {
        int widthPx = 0;
        int heightPx = 0;
        float uiScale = 1.0f;
        boolean vsync = false;
        int maxFps = 0;
        String gameBuild = "unknown";
        try {
            final SettingsAPI settings = Global.getSettings();
            if (settings != null) {
                if (settings.getVersionString() != null) {
                    gameBuild = settings.getVersionString();
                }
                widthPx = (int) Math.round(settings.getScreenWidthPixels());
                heightPx = (int) Math.round(settings.getScreenHeightPixels());
                uiScale = settings.getScreenScaleMult();
                vsync = settings.getBoolean("vsync");
                maxFps = settings.getInt("fps");
            }
        } catch (final LinkageError | RuntimeException e) {
            LOGGER.debug("[SSO-Profiler] 刷新诊断显示设置缓存不可用: " + e.getMessage());
        }

        final List<ModEntrySnapshot> mods = collectSanitizedMods();
        final List<String> modSummaries = new ArrayList<>(mods.size());
        for (int i = 0; i < mods.size(); i++) {
            final ModEntrySnapshot mod = mods.get(i);
            final StringBuilder line = new StringBuilder(64);
            line.append(mod.modId()).append('@').append(mod.modVersion());
            if (!mod.modName().isEmpty()) {
                line.append(" [").append(mod.modName()).append(']');
            }
            if (mod.utility()) {
                line.append(" (utility)");
            }
            modSummaries.add(line.toString());
        }

        cachedGameMetadata = new CachedGameMetadata(
                gameBuild,
                widthPx,
                heightPx,
                uiScale,
                vsync,
                maxFps,
                List.copyOf(modSummaries));
    }

    /**
     * 仅读取已缓存的 volatile 快照与 JVM MXBean，不调用原版游戏锁保护 API，防止诊断线程在卡死期间二次阻塞。
     */
    public static RuntimeDiagnosticSnapshot captureDiagnosticSnapshot() {
        final DriverInfo driver = driverInfo;
        final CachedGameMetadata metadata = cachedGameMetadata;
        final long directCount = DIRECT_BUFFER_POOL != null ? DIRECT_BUFFER_POOL.getCount() : -1L;
        final long directUsed = DIRECT_BUFFER_POOL != null ? DIRECT_BUFFER_POOL.getMemoryUsed() : -1L;
        final LongSupplier ringAlloc = ringAllocatedBytesSupplier;
        final LongSupplier ringPeak = ringPeakBytesSupplier;
        final long ringAllocBytes = ringAlloc != null ? ringAlloc.getAsLong() : -1L;
        final long ringPeakBytes = ringPeak != null ? ringPeak.getAsLong() : -1L;

        return new RuntimeDiagnosticSnapshot(
                resolveSsoBuild(),
                metadata.gameBuild(),
                resolveNamespace(),
                currentRootPhaseKind,
                currentNestedPhaseKind,
                latestFrameId,
                driver.vendor(),
                driver.renderer(),
                driver.version(),
                driver.flareTier(),
                metadata.widthPx(),
                metadata.heightPx(),
                metadata.uiScale(),
                metadata.vsync(),
                metadata.maxFps(),
                performanceOptions(ManagementFactory.getRuntimeMXBean().getInputArguments()),
                directCount,
                directUsed,
                ringAllocBytes,
                ringPeakBytes,
                metadata.enabledMods());
    }

    private static void captureMainThreadPriority() {
        try {
            final String probed = safeString(threadPriorityProbe.get());
            if (!probed.isEmpty()) {
                mainThreadPriority = probed;
            }
        } catch (final RuntimeException | LinkageError e) {
            LOGGER.debug("[SSO-Profiler] 采集主线程优先级失败: " + e.getMessage());
        }
    }

    private static ProcessSchedulingInfo sampleProcessSchedulingSafe() {
        try {
            final ProcessSchedulingInfo info = processSchedulingProbe.get();
            return info != null ? info : ProcessSchedulingInfo.EMPTY;
        } catch (final RuntimeException | LinkageError e) {
            LOGGER.debug("[SSO-Profiler] 采集进程调度信息失败: " + e.getMessage());
            return ProcessSchedulingInfo.EMPTY;
        }
    }

    static void resetForTesting() {
        activeSessionId = MISSING_ID;
        activeSessionInfo = SessionInfo.EMPTY;
        driverInfo = DriverInfo.UNKNOWN;
        mainThreadPriority = "";
        cachedGameMetadata = CachedGameMetadata.EMPTY;
        currentRootPhaseId = MISSING_ID;
        currentRootPhaseKind = null;
        currentActivePhaseId = MISSING_ID;
        currentSaveLoadPhaseId = MISSING_ID;
        currentNestedPhaseKind = null;
        latestFrameId = MISSING_ID;
        activeRootLoadStage = null;
        ACTIVE_FRAME.remove();
    }

    private static String safeString(final @Nullable String value) {
        return value != null ? value : "";
    }

}
