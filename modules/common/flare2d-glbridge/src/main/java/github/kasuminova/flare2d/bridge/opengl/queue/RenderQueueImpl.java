package github.kasuminova.flare2d.bridge.opengl.queue;

import github.kasuminova.flare2d.bridge.opengl.runtime.GlBridgeRuntime;
import github.kasuminova.flare2d.bridge.opengl.telemetry.FlareJfrEvents;
import github.kasuminova.flare2d.bridge.opengl.telemetry.FlareTelemetryContext;
import github.kasuminova.flare2d.bridge.opengl.telemetry.RenderGpuTimer;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.host.FlareReplayDiagnosticsSnapshot;
import github.kasuminova.flare2d.host.FlareReplayStatsSnapshot;
import github.kasuminova.flare2d.host.ReplaySession;
import org.apache.log4j.Logger;
import org.jctools.queues.MpscBlockingConsumerArrayQueue;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntSupplier;
import java.util.stream.Collectors;

/**
 * 单一平台渲染线程持有 GL 上下文；frameLock 保护当前帧指针与提交。
 */
public final class RenderQueueImpl implements RenderQueue {

    public static final String RENDER_THREAD_NAME = "SSOptimizer-Render";

    private static final long SUSPEND_REQUEUE_BACKOFF_NANOS = 1_000_000L;

    private static final int SUBMISSION_QUEUE_CAPACITY = 65536;

    private static final StackWalker SITE_WALKER = StackWalker.getInstance();

    private static final long STALL_WARN_COOLDOWN_NANOS = 10_000_000_000L;

    private static final Logger LOGGER = Logger.getLogger(RenderQueueImpl.class);

    /**
     * 首个非渲染线程的 swap 调用者认领主录制线程，aux 不得命中其录制缓存。
     */
    private static volatile Thread mainThread = Thread.currentThread();

    /**
     * aux 提交递增该纪元，使主线程仿真 GL 状态失效并重新同步。
     */
    private static final java.util.concurrent.atomic.AtomicLong AUX_SUBMISSION_EPOCH = new java.util.concurrent.atomic.AtomicLong();

    private static final boolean LOG_RENDER_DIAGNOSTICS        = Boolean
            .getBoolean("ssoptimizer.render.diagnosticsLog")
            || Boolean.getBoolean("ssoptimizer.render.gpuTimingLog");
    private static final long    DIAGNOSTICS_FLUSH_INTERVAL_NS = 5_000_000_000L;
    private static final int     DIAGNOSTICS_TOP_LIMIT         = 10;

    private static final FlareJfrEvents.FlareGpuTimingEvent   GPU_TIMING_PROBE   = new FlareJfrEvents.FlareGpuTimingEvent();
    private static final FlareJfrEvents.FlareDiagnosticsEvent DIAGNOSTICS_PROBE  = new FlareJfrEvents.FlareDiagnosticsEvent();
    private static final FlareJfrEvents.FlareWaitEvent        WAIT_PROBE         = new FlareJfrEvents.FlareWaitEvent();
    private static final FlareJfrEvents.FlareSubmissionEvent  SUBMISSION_PROBE   = new FlareJfrEvents.FlareSubmissionEvent();
    private static final FlareJfrEvents.FlareReplayEvent      REPLAY_PROBE       = new FlareJfrEvents.FlareReplayEvent();
    private static final FlareJfrEvents.FlareStatsEvent       STATS_PROBE        = new FlareJfrEvents.FlareStatsEvent();
    private static final RenderGpuTimer.SampleConsumer        GPU_SAMPLE_EMITTER = RenderQueueImpl::emitGpuTimingEvent;

    private final int       queueId   = FlareTelemetryContext.nextQueueId();
    private final FramePool framePool;
    private final Object    frameLock = new Object();
    private final Thread    renderThread;

    private final StallDetector stallDetector;
    private final boolean       stallTripCrash;
    private volatile long       lastStallWarnNanos;

    private final MpscBlockingConsumerArrayQueue<RenderTask> submissionQueue = new MpscBlockingConsumerArrayQueue<>(SUBMISSION_QUEUE_CAPACITY);

    private final ConcurrentHashMap<String, LongAdder> blockingSites  = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, LongAdder> blockingPnames = new ConcurrentHashMap<>();

    private final LongAdder totalBlockingCalls  = new LongAdder();
    private volatile String recentBlockingSite  = "";
    private volatile String recentBlockingPname = "";

    private long lastReportedBlockingCalls;

    private @Nullable RenderFrame currentFrame;

    private long frameSequenceCounter;

    private volatile long lastSubmittedSequence = -1;

    /**
     * 必须在 offer 前捕获；帧归还池后 reset 会换发 Future。
     */
    private @Nullable TrackedSubmission lastTrackedSubmission;

    private record TrackedSubmission(
            long submissionId,
            CompletableFuture<@Nullable Void> completion
    ) {
    }

    private volatile boolean running = true;
    private volatile boolean shutdownRequested;

    // mod-4 状态序列：0=IDLE，1=写入任务元数据中，2=BUSY（元数据稳定可读）。
    private volatile long renderTaskSeq;
    private String        activeRenderTaskKind = "IDLE";
    private long          activeRenderTaskStartedNanos;
    private volatile long lastRenderTaskFinishedNanos;

    // 偶数为稳定可读，奇数为渲染线程正在更新 renderIdleAccumulatedNanos / renderIdleWindowStartNanos。
    private volatile long renderIdleSeq;
    private long          renderIdleAccumulatedNanos;
    private long          renderIdleWindowStartNanos;
    private volatile long logicBackpressureWaitNanos;

    private final GlErrorProbe glErrorProbe;
    private final IntSupplier  glErrorSource;

    private long probeFrameSequence;

    private final java.util.Set<String> probeSiteKeys = new java.util.HashSet<>();

    private volatile @Nullable Runnable      frameFailureHook;
    /**
     * 可选渲染任务互斥锁：用于在特定驱动上隔离主渲染线程与共享上下文辅助线程的并发 GL 调用。
     */
    private volatile @Nullable ReentrantLock executionLock;

    /**
     * 仅由渲染线程读写，记录当前帧执行期间实际持有的互斥锁，用于安全命令边界让锁与异常释放。
     */
    private @Nullable ReentrantLock heldExecutionLock;

    /**
     * 仅由渲染线程读写，累计当前回放切片内因安全边界让锁而重新等待 executionLock 的耗时。
     */
    private long activeReplayYieldLockWaitNs;

    /**
     * 整帧共享的 Flare2D 连续回放会话；注入后队列直接消费帧内 CommandSegment 并在 Legacy 边界或帧尾按需还原。
     */
    private volatile @Nullable ReplaySession replaySession;
    /**
     * 关联的 Flare2D 宿主实例，供观测开启时执行异步硬件 GPU 时间戳查询。
     */
    private volatile @Nullable FlareGlHost   flareHost;

    private final RenderGpuTimer gpuTimer = new RenderGpuTimer();

    private boolean gpuTimingPreviouslyActive;
    private boolean diagnosticsPreviouslyActive;
    private int     diagnosticsWindowSubmissions;
    private long    lastDiagnosticsFlushNanos;

    public void setFrameFailureHook(final @Nullable Runnable hook) {
        this.frameFailureHook = hook;
    }

    public void setExecutionLock(final @Nullable ReentrantLock lock) {
        this.executionLock = lock;
    }

    public void setReplaySession(final @Nullable ReplaySession session) {
        this.replaySession = session;
    }

    public void setFlareHost(final @Nullable FlareGlHost host) {
        this.flareHost = host;
    }

    public RenderQueueHealthSnapshot captureHealthSnapshot() {
        boolean active = false;
        long startedNanos = 0L;
        String taskKind = "IDLE";
        for (int attempt = 0; attempt < 8; attempt++) {
            final long seq1 = renderTaskSeq;
            final long state = seq1 & 3L;
            if (state == 0L) {
                active = false;
                startedNanos = 0L;
                taskKind = "IDLE";
                break;
            }
            if (state == 1L) {
                Thread.onSpinWait();
                continue;
            }
            final String kind = activeRenderTaskKind;
            final long started = activeRenderTaskStartedNanos;
            VarHandle.loadLoadFence();
            final long seq2 = renderTaskSeq;
            if (seq1 == seq2) {
                active = true;
                startedNanos = started;
                taskKind = kind;
                break;
            }
        }
        return new RenderQueueHealthSnapshot(
                renderThread,
                renderThread.isAlive(),
                running,
                shutdownRequested,
                active,
                taskKind,
                startedNanos,
                lastRenderTaskFinishedNanos,
                submissionQueue.size(),
                lastSubmittedSequence,
                stallDetector.currentWindowStalls(),
                totalBlockingCalls.sum(),
                recentBlockingSite,
                recentBlockingPname);
    }

    public RenderQueueImpl() {
        this(new FramePool(FramePool.DEFAULT_CAPACITY), new StallDetector());
    }

    public RenderQueueImpl(FramePool framePool, StallDetector stallDetector) {
        this(framePool, stallDetector,
                GlErrorProbe.OFF,
                // Display 未创建时 glGetError 没有上下文，视为无错误。
                () -> org.lwjgl.opengl.Display.isCreated() ? org.lwjgl.opengl.GL11.glGetError() : 0);
    }

    RenderQueueImpl(FramePool framePool, StallDetector stallDetector,
                    GlErrorProbe glErrorProbe, IntSupplier glErrorSource) {
        this.framePool = framePool;
        this.stallDetector = stallDetector;
        this.stallTripCrash = false;
        this.glErrorProbe = glErrorProbe;
        this.glErrorSource = glErrorSource;
        final RenderFrame initialFrame = framePool.acquire();
        initialFrame.assignSequence(this.frameSequenceCounter++);
        this.currentFrame = initialFrame;
        this.renderThread = new Thread(this::renderLoop, RENDER_THREAD_NAME);
        this.renderThread.setDaemon(true);
        this.renderThread.start();
    }

    @Override
    public RenderFrame currentFrame() {
        synchronized (frameLock) {
            ensureRunning();
            return Objects.requireNonNull(currentFrame);
        }
    }

    @Override
    public void submit(GlCommand command) {
        submitAndGetSeq(command);
    }

    @Override
    public int submitAndGetSeq(GlCommand command) {
        Thread producer = Thread.currentThread();
        synchronized (frameLock) {
            ensureRunning();
            if (glErrorProbe == GlErrorProbe.COMMAND && command instanceof DiscardableGlCommand
                    && !(command instanceof MergedBatchCommand)) {
                command = new ProbeSiteCommand(command);
            }
            final int seq = Objects.requireNonNull(currentFrame).addUnlocked(command);
            if (producer != mainThread && producer != renderThread) {
                AUX_SUBMISSION_EPOCH.incrementAndGet();
            }
            return seq;
        }
    }

    @Override
    public void submitBatch(final @Nullable List<GlCommand> commands) {
        if (commands == null || commands.isEmpty()) {
            return;
        }
        final CommandEncoder encoder = CommandEncoder.create();
        for (int i = 0; i < commands.size(); i++) {
            final GlCommand command = Objects.requireNonNull(commands.get(i), "command");
            encoder.recordExternal(command, RenderQueueImpl::discardExternalCommand);
        }
        submitSegment(encoder.seal());
    }

    @Override
    public void submitSegment(final CommandSegment segment) {
        submitSegmentAndGetSeq(segment);
    }

    @Override
    public int submitSegmentAndGetSeq(final CommandSegment segment) {
        if (segment == null) {
            throw new NullPointerException("segment");
        }
        if (segment.isEmpty()) {
            segment.releaseConsumed();
            synchronized (frameLock) {
                ensureRunning();
                return Objects.requireNonNull(currentFrame).commitSeq();
            }
        }
        final Thread producer = Thread.currentThread();
        synchronized (frameLock) {
            ensureRunning();
            if (glErrorProbe == GlErrorProbe.COMMAND && segment.hasExternalEntries()) {
                wrapSegmentForCommandProbe(segment);
            }
            final int seq = Objects.requireNonNull(currentFrame).addSegmentUnlocked(segment);
            if (producer != mainThread && producer != renderThread) {
                AUX_SUBMISSION_EPOCH.incrementAndGet();
            }
            return seq;
        }
    }

    private static void wrapSegmentForCommandProbe(final CommandSegment segment) {
        final int count = segment.entryCount();
        for (int i = 0; i < count; i++) {
            final Object entry = segment.externalEntryAt(i);
            if (entry instanceof GlCommand command
                    && command instanceof DiscardableGlCommand
                    && !(command instanceof MergedBatchCommand)) {
                segment.replaceExternalEntryAt(i, new ProbeSiteCommand(command));
            }
        }
    }

    private static void discardExternalCommand(final Object payload) {
        if (payload instanceof GlCommand command
                && ProbeSiteCommand.unwrap(command) instanceof DiscardableGlCommand owned) {
            owned.discard();
        }
    }

    @Override
    public void swapFrames() {
        RejectedFrame rejected;
        synchronized (frameLock) {
            rejected = submitCurrentFrameLocked(true, resolveSubmissionKind(true));
        }
        releaseRejectedFrame(rejected);
    }

    @Override
    public long swapFramesCapturingAuxEpoch() {
        final long coveredAuxEpoch;
        final RejectedFrame rejected;
        synchronized (frameLock) {
            coveredAuxEpoch = AUX_SUBMISSION_EPOCH.get();
            rejected = submitCurrentFrameLocked(true, resolveSubmissionKind(true));
        }
        releaseRejectedFrame(rejected);
        return coveredAuxEpoch;
    }

    @Override
    public void flushFrameSegment() {
        RejectedFrame rejected;
        synchronized (frameLock) {
            rejected = submitCurrentFrameLocked(false, resolveSubmissionKind(false));
        }
        releaseRejectedFrame(rejected);
    }

    @Override
    public void swapFramesAndSync() {
        claimMainThreadIfNeeded();
        TrackedSubmission previousSubmission;
        RejectedFrame rejected;
        synchronized (frameLock) {
            previousSubmission = lastTrackedSubmission;
            rejected = submitCurrentFrameLocked(true, "FRAME_END");
        }
        releaseRejectedFrame(rejected);
        stallDetector.onSwap();
        if (previousSubmission != null) {
            awaitTrackedSubmission(previousSubmission, "BACKPRESSURE");
        }
    }

    @Override
    public void awaitWindowRestoreSync() {
        if (isRenderThread()) {
            return;
        }
        final TrackedSubmission target;
        synchronized (frameLock) {
            target = lastTrackedSubmission;
        }
        if (target != null) {
            awaitTrackedSubmission(target, "WINDOW_RESTORE_SYNC");
        } else {
            waitUncounted(() -> {});
        }
    }

    private String resolveSubmissionKind(final boolean tracked) {
        if (!tracked) {
            return "SEGMENT";
        }
        return Thread.currentThread() == mainThread ? "FRAME_END" : "EXTERNAL";
    }

    private void recordBlockingSite() {
        String site = SITE_WALKER.walk(frames -> frames
                .filter(f -> !f.getClassName().startsWith("github.kasuminova.flare2d.bridge.opengl."))
                .findFirst()
                .map(f -> f.getClassName() + "." + f.getMethodName() + ":" + f.getLineNumber())
                .orElse("unknown"));
        blockingSites.computeIfAbsent(site, k -> new LongAdder()).increment();
        recentBlockingSite = site;
    }

    public void recordBlockingPname(final String callName, final int pname) {
        final String key = callName + "(0x" + Integer.toHexString(pname).toUpperCase(java.util.Locale.ROOT) + ")";
        blockingPnames.computeIfAbsent(key, k -> new LongAdder()).increment();
        recentBlockingPname = key;
    }

    private String topBlockingSites() {
        return blockingSites.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum()))
                .limit(5)
                .map(e -> e.getKey() + " x" + e.getValue().sum())
                .collect(Collectors.joining(", "));
    }

    private String topBlockingPnames() {
        return blockingPnames.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum()))
                .limit(5)
                .map(e -> e.getKey() + " x" + e.getValue().sum())
                .collect(Collectors.joining(", "));
    }

    private void onStallTrip() {
        final String pnamesSummary = blockingPnames.isEmpty() ? "" : " | 穿透 pname top5: " + topBlockingPnames();
        String diagnostics = stallDetector.tripDiagnostics()
                + " 累计阻塞调用站点 top5: " + topBlockingSites() + pnamesSummary;
        if (stallTripCrash) {
            throw new IllegalStateException("[SSOptimizer] " + diagnostics);
        }
        long now = System.nanoTime();
        if (now - lastStallWarnNanos >= STALL_WARN_COOLDOWN_NANOS) {
            lastStallWarnNanos = now;
            LOGGER.warn("[SSOptimizer] " + diagnostics
                    + "（调用仍被正确服务，仅失去管线并行收益）");
        }
    }

    static boolean parseStallTripCrash(String value) {
        if ("crash".equalsIgnoreCase(value)) {
            return true;
        }
        if (!"warn".equalsIgnoreCase(value)) {
            LOGGER.warn("[SSOptimizer] 无法识别的 stall 熔断策略 '" + value + "'，按 warn 处理（可选 warn/crash）");
        }
        return false;
    }

    private void awaitTrackedSubmission(final TrackedSubmission target, final String reason) {
        final CompletableFuture<@Nullable Void> completion = target.completion();
        if (completion.isDone()) {
            // 已完成的快速检查不累计虚构等待，直接校验可能存在的异常结果。
            awaitCompletion(completion);
            return;
        }
        final long frameId = FlareTelemetryContext.currentFrameId();
        final boolean recordWait = WAIT_PROBE.isEnabled();
        final FlareJfrEvents.FlareWaitEvent waitEvent = recordWait ? new FlareJfrEvents.FlareWaitEvent() : null;
        if (waitEvent != null) {
            waitEvent.reason = reason;
            waitEvent.frameId = frameId;
            waitEvent.targetKind = "SUBMISSION";
            waitEvent.targetId = target.submissionId();
            waitEvent.begin();
        }
        final long startNs = System.nanoTime();
        String result = "SATISFIED";
        try {
            awaitCompletion(completion);
        } catch (final RuntimeException | Error failure) {
            result = "FAILED";
            throw failure;
        } finally {
            final long elapsedNs = Math.max(0L, System.nanoTime() - startNs);
            if ("BACKPRESSURE".equals(reason)) {
                logicBackpressureWaitNanos += elapsedNs;
            }
            FlareTelemetryContext.recordWaitTotal("FRAME", frameId, reason, elapsedNs);
            if (waitEvent != null) {
                waitEvent.result = result;
                waitEvent.end();
                if (waitEvent.shouldCommit()) {
                    waitEvent.commit();
                }
            }
        }
    }

    private static void awaitCompletion(CompletableFuture<@Nullable Void> completion) {
        try {
            completion.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("[SSOptimizer] 等待渲染帧完成时被中断", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("[SSOptimizer] 渲染线程执行上一帧命令失败", e.getCause());
        }
    }

    @Override
    public <T extends @Nullable Object> T get(Callable<T> getter) {
        return getInternal(getter, true, true);
    }

    @Override
    public <T extends @Nullable Object> T getUncounted(Callable<T> getter) {
        return getInternal(getter, false, true);
    }

    @Override
    public <T extends @Nullable Object> T getUncountedUnrecorded(Callable<T> getter) {
        return getInternal(getter, false, false);
    }

    private <T extends @Nullable Object> T getInternal(Callable<T> getter, boolean countStall, boolean recordWaitTelemetry) {
        if (isRenderThread()) {
            // 渲染线程上的同步调用必须直接执行，否则提交队列会自死锁。
            try {
                return getter.call();
            } catch (Exception e) {
                throw new IllegalStateException("[SSOptimizer] 渲染线程内同步执行任务失败", e);
            }
        }
        if (countStall && GlBridgeRuntime.isLoadingFinished()) {
            totalBlockingCalls.increment();
            recordBlockingSite();
            if (stallDetector.onStall()) {
                onStallTrip();
            }
        }
        final long frameId = recordWaitTelemetry ? FlareTelemetryContext.currentFrameId() : FlareTelemetryContext.MISSING_ID;
        final String waitReason = countStall ? "SYNC_READBACK" : "QUEUE_SYNC";
        final boolean recordWait = recordWaitTelemetry && WAIT_PROBE.isEnabled();
        final FlareJfrEvents.FlareWaitEvent waitEvent = recordWait ? new FlareJfrEvents.FlareWaitEvent() : null;
        if (waitEvent != null) {
            waitEvent.reason = waitReason;
            waitEvent.frameId = frameId;
            waitEvent.targetKind = "QUEUE";
            waitEvent.targetId = queueId;
            waitEvent.begin();
        }
        final long waitStartNs = recordWaitTelemetry ? System.nanoTime() : 0L;
        String waitResult = "SATISFIED";
        SyncTask<T> task = new SyncTask<>(getter);
        try {
            offerOrThrow(task);
            return task.result.get();
        } catch (InterruptedException e) {
            waitResult = "INTERRUPTED";
            Thread.currentThread().interrupt();
            throw new IllegalStateException("[SSOptimizer] 阻塞式 GL 调用被中断", e);
        } catch (ExecutionException e) {
            waitResult = "FAILED";
            throw new IllegalStateException("[SSOptimizer] 渲染线程执行阻塞式调用失败", e.getCause());
        } catch (RuntimeException | Error e) {
            waitResult = "FAILED";
            throw e;
        } finally {
            if (recordWaitTelemetry) {
                final long elapsedNs = Math.max(0L, System.nanoTime() - waitStartNs);
                FlareTelemetryContext.recordWaitTotal("FRAME", frameId, waitReason, elapsedNs);
                if (waitEvent != null) {
                    waitEvent.result = waitResult;
                    waitEvent.end();
                    if (waitEvent.shouldCommit()) {
                        waitEvent.commit();
                    }
                }
            }
        }
    }

    @Override
    public void wait(Runnable task) {
        get((Callable<@Nullable Void>) () -> {
            task.run();
            return null;
        });
    }

    @Override
    public void waitUncounted(Runnable task) {
        getUncounted((Callable<@Nullable Void>) () -> {
            task.run();
            return null;
        });
    }

    @Override
    public boolean isRenderThread() {
        return Thread.currentThread() == renderThread;
    }

    @Override
    public long sampleRenderIdleNanos() {
        final long now = System.nanoTime();
        for (int attempt = 0; attempt < 8; attempt++) {
            final long seq1 = renderIdleSeq;
            if ((seq1 & 1L) != 0L) {
                Thread.onSpinWait();
                continue;
            }
            final long accumulated = renderIdleAccumulatedNanos;
            final long started = renderIdleWindowStartNanos;
            VarHandle.loadLoadFence();
            if (seq1 == renderIdleSeq) {
                return started != 0L ? accumulated + Math.max(0L, now - started) : accumulated;
            }
        }
        return renderIdleAccumulatedNanos;
    }

    @Override
    public long logicBackpressureWaitNanos() {
        return logicBackpressureWaitNanos;
    }

    public void beginPresentIdleOnRenderThread() {
        if (isRenderThread()) {
            beginRenderIdle();
        }
    }

    public void endPresentIdleOnRenderThread() {
        if (isRenderThread()) {
            endRenderIdle();
        }
    }

    private void beginRenderIdle() {
        if (renderIdleWindowStartNanos != 0L) {
            return;
        }
        final long now = System.nanoTime();
        final long seq = renderIdleSeq;
        renderIdleSeq = seq + 1L;
        VarHandle.storeStoreFence();
        renderIdleWindowStartNanos = now != 0L ? now : 1L;
        renderIdleSeq = seq + 2L;
    }

    private void endRenderIdle() {
        final long started = renderIdleWindowStartNanos;
        if (started == 0L) {
            return;
        }
        final long now = System.nanoTime();
        final long seq = renderIdleSeq;
        renderIdleSeq = seq + 1L;
        VarHandle.storeStoreFence();
        renderIdleAccumulatedNanos += Math.max(0L, now - started);
        renderIdleWindowStartNanos = 0L;
        renderIdleSeq = seq + 2L;
    }

    public static boolean isMainThread() {
        return Thread.currentThread() == mainThread;
    }

    public static long auxSubmissionEpoch() {
        return AUX_SUBMISSION_EPOCH.get();
    }

    public static void resetAuxSubmissionEpochForTesting() {
        AUX_SUBMISSION_EPOCH.set(0);
    }

    @Override
    public void claimMainThread() {
        claimMainThreadIfNeeded();
    }

    private void claimMainThreadIfNeeded() {
        final Thread current = Thread.currentThread();
        if (current == renderThread) {
            return;
        }
        final Thread existing = mainThread;
        if (existing != current) {
            mainThread = current;
            LOGGER.debug("[SSOptimizer] 主录制线程认领：\"" + existing.getName()
                    + "\" -> \"" + current.getName() + "\"");
        }
    }

    public void shutdown() {
        synchronized (frameLock) {
            shutdownRequested = true;
            if (!running) {
                return;
            }
            running = false;
        }
        renderThread.interrupt();
    }

    private @Nullable RejectedFrame submitCurrentFrameLocked(final boolean trackForSync, final String kind) {
        ensureRunning();
        RenderFrame submitted = Objects.requireNonNull(currentFrame);
        long sequence = submitted.sequence();
        long submissionId = FlareTelemetryContext.nextSubmissionId();
        long frameId = FlareTelemetryContext.currentFrameId();
        CompletableFuture<@Nullable Void> completion = submitted.completionFuture();
        RenderFrame next = framePool.acquire();
        final long enqueuedNanos = System.nanoTime();
        try {
            offerLocked(new FrameTask(submitted, submissionId, frameId, trackForSync, enqueuedNanos));
        } catch (RuntimeException | Error failure) {
            next.assignSequence(sequence);
            currentFrame = next;
            emitSubmissionEvent(submissionId, frameId, kind, trackForSync, "REJECTED");
            return new RejectedFrame(submitted, failure);
        }
        lastSubmittedSequence = sequence;
        next.assignSequence(frameSequenceCounter++);
        currentFrame = next;
        if (trackForSync) {
            lastTrackedSubmission = new TrackedSubmission(submissionId, completion);
        }
        emitSubmissionEvent(submissionId, frameId, kind, trackForSync, "ENQUEUED");
        return null;
    }

    private void emitSubmissionEvent(final long submissionId,
                                     final long frameId,
                                     final String kind,
                                     final boolean tracked,
                                     final String status) {
        if (!SUBMISSION_PROBE.isEnabled()) {
            return;
        }
        final FlareJfrEvents.FlareSubmissionEvent event = new FlareJfrEvents.FlareSubmissionEvent();
        event.queueId = queueId;
        event.submissionId = submissionId;
        event.frameId = frameId;
        event.kind = kind;
        event.tracked = tracked;
        event.depth = submissionQueue.size();
        event.status = status;
        event.commit();
    }

    private void releaseRejectedFrame(@Nullable RejectedFrame rejected) {
        if (rejected == null) {
            return;
        }
        Throwable failure = rejected.failure();
        discardFrame(rejected.frame(), failure);
        if (failure instanceof RuntimeException exception) {
            throw exception;
        }
        throw (Error) failure;
    }

    private record RejectedFrame(
            RenderFrame frame,
            Throwable failure
    ) {
    }

    public long lastSubmittedSequence() {
        return lastSubmittedSequence;
    }

    private void ensureRunning() {
        if (!running) {
            throw new QueueClosedException();
        }
    }

    private void offerOrThrow(RenderTask task) {
        synchronized (frameLock) {
            offerLocked(task);
        }
    }

    private void offerLocked(RenderTask task) {
        ensureRunning();
        if (!submissionQueue.offer(task)) {
            IllegalStateException failure = new IllegalStateException(String.format(
                    "[SSOptimizer] 渲染提交队列已满（容量 %d）", SUBMISSION_QUEUE_CAPACITY));
            LOGGER.error(failure.getMessage(), failure);
            throw failure;
        }
    }

    private void renderLoop() {
        Throwable termination = new QueueClosedException();
        try {
            while (running) {
                RenderTask task;
                beginRenderIdle();
                try {
                    task = submissionQueue.take();
                } catch (InterruptedException e) {
                    if (!running) {
                        return;
                    }
                    LOGGER.warn("[SSOptimizer] 渲染线程被中断，继续运行", e);
                    continue;
                } finally {
                    endRenderIdle();
                }
                if (running) {
                    final String taskKind = task.taskKind();
                    final long dequeuedNanos = System.nanoTime();
                    final long queueDelayNs = task.hasEnqueuedNanos()
                            ? Math.max(0L, dequeuedNanos - task.enqueuedNanos())
                            : 0L;
                    final long baseSeq = renderTaskSeq;
                    renderTaskSeq = baseSeq + 1L;
                    activeRenderTaskKind = taskKind;
                    activeRenderTaskStartedNanos = dequeuedNanos;
                    renderTaskSeq = baseSeq + 2L;
                    try {
                        final ReentrantLock lock = executionLock;
                        if (lock != null) {
                            final long lockWaitStartNs = System.nanoTime();
                            lock.lock();
                            final long lockWaitNs = Math.max(0L, System.nanoTime() - lockWaitStartNs);
                            heldExecutionLock = lock;
                            try {
                                task.run(queueDelayNs, lockWaitNs);
                            } finally {
                                final ReentrantLock toUnlock = heldExecutionLock;
                                heldExecutionLock = null;
                                if (toUnlock != null) {
                                    toUnlock.unlock();
                                }
                            }
                        } else {
                            task.run(queueDelayNs, 0L);
                        }
                    } finally {
                        lastRenderTaskFinishedNanos = System.nanoTime();
                        renderTaskSeq = baseSeq + 4L;
                    }
                } else {
                    task.discard(termination);
                }
            }
        } catch (Throwable failure) {
            termination = failure;
            LOGGER.error("[SSOptimizer] 渲染线程异常退出", failure);
        } finally {
            try {
                final FlareGlHost cleanupHost = (org.lwjgl.opengl.Display.isCreated()
                        && org.lwjgl.opengl.Display.isCurrent()) ? flareHost : null;
                gpuTimer.close(cleanupHost);
            } catch (Throwable cleanupError) {
                LOGGER.warn("[SSOptimizer] 渲染线程退出清理 GPU 计时查询失败", cleanupError);
            }
            discardPending(termination);
        }
    }

    private void discardPending(Throwable failure) {
        RenderFrame recorded;
        synchronized (frameLock) {
            running = false;
            recorded = currentFrame;
            currentFrame = null;
        }
        discardFrame(recorded, failure);
        RenderTask task;
        while ((task = submissionQueue.poll()) != null) {
            task.discard(failure);
        }
    }

    private static final class QueueClosedException extends IllegalStateException {

        QueueClosedException() {
            super("[SSOptimizer] 渲染队列已关闭");
        }

    }

    private interface RenderTask {

        String taskKind();

        boolean hasEnqueuedNanos();

        long enqueuedNanos();

        void run(long queueDelayNs, long lockWaitNs);

        void discard(Throwable failure);

    }

    private final class FrameTask implements RenderTask {

        private final RenderFrame frame;
        private final long        submissionId;
        private final long        frameId;
        private final boolean     tracked;
        private final long        enqueuedNanos;

        FrameTask(final RenderFrame frame,
                  final long submissionId,
                  final long frameId,
                  final boolean tracked,
                  final long enqueuedNanos) {
            this.frame = frame;
            this.submissionId = submissionId;
            this.frameId = frameId;
            this.tracked = tracked;
            this.enqueuedNanos = enqueuedNanos;
        }

        @Override
        public String taskKind() {
            return "FRAME";
        }

        @Override
        public boolean hasEnqueuedNanos() {
            return true;
        }

        @Override
        public long enqueuedNanos() {
            return enqueuedNanos;
        }

        @Override
        public void run(final long queueDelayNs, final long lockWaitNs) {
            final long frameSequence = frame.sequence();
            final List<Object> entries = frame.entries();
            final List<FrameFence> fences = frame.fences();
            final CompletableFuture<@Nullable Void> completion = frame.completionFuture();
            try {
                executePayload(frameSequence, submissionId, frameId, tracked, 0,
                        queueDelayNs, lockWaitNs, entries, fences, completion, 0, 0, frame, null);
            } finally {
                framePool.release(frame);
            }
        }

        @Override
        public void discard(Throwable failure) {
            emitSubmissionEvent(submissionId, frameId, "DISCARD", tracked, "DISCARDED");
            discardFrame(frame, failure);
        }

    }

    /**
     * 挂起续跑任务：独立持有未消费条目列表、双层游标、剩余 fence 与帧完成凭证，
     * 不引用已归还帧池的 {@link RenderFrame}，多次挂起直接推进游标复入队列。
     */
    private final class ContinuationTask implements RenderTask {

        private final long    frameSequence;
        private final long    submissionId;
        private final long    frameId;
        private final boolean tracked;

        private final List<Object>     entries;
        private final List<FrameFence> fences;

        private final CompletableFuture<@Nullable Void> completion;

        private int     sliceIndex;
        private int     entryIndex;
        private int     innerIndex;
        private boolean hasEnqueuedNanos;
        private long    enqueuedNanos;

        ContinuationTask(final long frameSequence,
                         final long submissionId,
                         final long frameId,
                         final boolean tracked,
                         final int sliceIndex,
                         final List<Object> entries,
                         final List<FrameFence> fences,
                         final CompletableFuture<@Nullable Void> completion,
                         final int entryIndex,
                         final int innerIndex) {
            this.frameSequence = frameSequence;
            this.submissionId = submissionId;
            this.frameId = frameId;
            this.tracked = tracked;
            this.sliceIndex = sliceIndex;
            this.entries = entries;
            this.fences = fences;
            this.completion = completion;
            this.entryIndex = entryIndex;
            this.innerIndex = innerIndex;
        }

        void updateCursor(final int nextEntryIndex, final int nextInnerIndex) {
            this.sliceIndex++;
            this.entryIndex = nextEntryIndex;
            this.innerIndex = nextInnerIndex;
        }

        void markEnqueued(final long nanos) {
            this.enqueuedNanos = nanos;
            this.hasEnqueuedNanos = true;
        }

        @Override
        public String taskKind() {
            return "CONTINUATION";
        }

        @Override
        public boolean hasEnqueuedNanos() {
            return hasEnqueuedNanos;
        }

        @Override
        public long enqueuedNanos() {
            return enqueuedNanos;
        }

        @Override
        public void run(final long queueDelayNs, final long lockWaitNs) {
            executePayload(frameSequence, submissionId, frameId, tracked, sliceIndex,
                    queueDelayNs, lockWaitNs, entries, fences, completion, entryIndex, innerIndex, null, this);
        }

        @Override
        public void discard(Throwable failure) {
            emitSubmissionEvent(submissionId, frameId, "DISCARD", tracked, "DISCARDED");
            try {
                discardEntries(entries, entryIndex, innerIndex, failure);
                signalFences(fences, failure);
            } finally {
                completion.completeExceptionally(failure);
            }
        }

    }

    private void executePayload(final long frameSequence,
                                final long submissionId,
                                final long frameId,
                                final boolean tracked,
                                final int sliceIndex,
                                final long queueDelayNs,
                                final long initialLockWaitNs,
                                final List<Object> entries,
                                final List<FrameFence> fences,
                                final CompletableFuture<@Nullable Void> completion,
                                final int startEntryIndex,
                                final int startInnerIndex,
                                final @Nullable RenderFrame owningFrame,
                                final @Nullable ContinuationTask activeContinuation) {
        ContinuationTask requeued = null;
        boolean probing = false;
        boolean hasAfterRunOrRequeueNanos = false;
        long afterRunOrRequeueNanos = 0L;
        activeReplayYieldLockWaitNs = 0L;
        final Cursor cursor = new Cursor(startEntryIndex, startInnerIndex);
        final boolean recordReplay = REPLAY_PROBE.isEnabled();
        final FlareJfrEvents.FlareReplayEvent replayEvent = recordReplay ? new FlareJfrEvents.FlareReplayEvent() : null;
        if (replayEvent != null) {
            replayEvent.queueId = queueId;
            replayEvent.submissionId = submissionId;
            replayEvent.sliceIndex = sliceIndex;
            replayEvent.begin();
        }
        String outcome = "COMPLETED";
        FlareTelemetryContext.setActiveReplaySubmissionId(submissionId);
        final ReplaySession session = replaySession;
        final FlareGlHost host = flareHost;
        final boolean diagActive = isDiagnosticsActive();
        if (session != null) {
            session.setDetailedDiagnosticsEnabled(diagActive);
        }
        final boolean gpuTimingActive = isGpuTimingActive();
        if (!gpuTimingActive) {
            if (gpuTimingPreviouslyActive) {
                gpuTimingPreviouslyActive = false;
                gpuTimer.discardInFlightAndResetCounters();
            }
        } else {
            gpuTimingPreviouslyActive = true;
        }
        final boolean gpuTimingStarted = sliceIndex == 0
                && gpuTimingActive
                && host != null
                && org.lwjgl.opengl.Display.isCreated();
        if (gpuTimingStarted) {
            gpuTimer.beginSubmission(host, submissionId, frameId, GPU_SAMPLE_EMITTER);
        }
        try {
            requeued = runOrRequeue(
                    frameSequence, submissionId, frameId, tracked, sliceIndex, entries, fences, completion,
                    cursor, owningFrame, activeContinuation, gpuTimingStarted ? host : null);
            afterRunOrRequeueNanos = System.nanoTime();
            hasAfterRunOrRequeueNanos = true;
            if (requeued != null) {
                outcome = "SUSPENDED";
                if (gpuTimingStarted) {
                    gpuTimer.abortSubmission();
                }
            } else {
                if (gpuTimingStarted) {
                    gpuTimer.endSubmission(host, submissionId, frameId, GPU_SAMPLE_EMITTER);
                }
                probing = true;
                probeFrameErrors();
                completion.complete(null);
            }
        } catch (Throwable failure) {
            if (!hasAfterRunOrRequeueNanos) {
                afterRunOrRequeueNanos = System.nanoTime();
                hasAfterRunOrRequeueNanos = true;
            }
            outcome = "FAILED";
            if (gpuTimingStarted) {
                gpuTimer.abortSubmission();
            }
            try {
                if (requeued == null) {
                    signalFences(fences, failure);
                }
                if (!(failure instanceof QueueClosedException)) {
                    if (!probing) {
                        probeFailedFrame(failure);
                    }
                    final String stage = (activeContinuation != null) ? "渲染帧续跑失败" : "渲染帧执行失败";
                    LOGGER.error("[SSOptimizer] " + stage + " (frame=#" + frameSequence
                            + ", entry=" + cursor.entryIndex + ", inner=" + cursor.innerIndex + ")", failure);
                    runFrameFailureHook();
                }
            } finally {
                completion.completeExceptionally(failure);
            }
        } finally {
            FlareTelemetryContext.setActiveReplaySubmissionId(FlareTelemetryContext.MISSING_ID);
            if (replayEvent != null) {
                replayEvent.outcome = outcome;
                replayEvent.queueDelayNs = queueDelayNs;
                replayEvent.lockWaitNs = initialLockWaitNs + activeReplayYieldLockWaitNs;
                replayEvent.tailOverheadNs = hasAfterRunOrRequeueNanos
                        ? Math.max(0L, System.nanoTime() - afterRunOrRequeueNanos)
                        : 0L;
                replayEvent.end();
                if (replayEvent.shouldCommit()) {
                    replayEvent.commit();
                }
            }
            if (requeued == null) {
                emitSubmissionStats(submissionId);
            }
        }
        if (requeued != null) {
            // 退避休眠放在 replayEvent 闭合之后，避免把 1 ms 退避时间误算进回放执行时长。
            parkWithLockReleased(SUSPEND_REQUEUE_BACKOFF_NANOS);
            try {
                requeued.markEnqueued(System.nanoTime());
                offerOrThrow(requeued);
            } catch (Throwable requeueFailure) {
                requeued.discard(requeueFailure);
                throw requeueFailure;
            }
        }
    }

    private void emitSubmissionStats(final long submissionId) {
        final ReplaySession session = replaySession;
        final long currentBlocking = totalBlockingCalls.sum();
        final int blockingDelta = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, currentBlocking - lastReportedBlockingCalls));
        lastReportedBlockingCalls = currentBlocking;
        final String siteSnapshot = blockingDelta > 0 ? recentBlockingSite : "";
        final String pnameSnapshot = blockingDelta > 0 ? recentBlockingPname : "";
        if (blockingDelta > 0) {
            recentBlockingSite = "";
            recentBlockingPname = "";
        }

        if (!STATS_PROBE.isEnabled()) {
            // 关闭录制时零分配清零累加器，避免后续开启录制把历史计数混入首条提交。
            if (session != null) {
                session.resetSubmissionStats();
            }
            maybeFlushPeriodicDiagnostics(session, flareHost);
            return;
        }
        final FlareReplayStatsSnapshot stats = session != null
                ? session.drainSubmissionStats()
                : FlareReplayStatsSnapshot.EMPTY;
        if (stats.isEmpty() && blockingDelta == 0) {
            maybeFlushPeriodicDiagnostics(session, flareHost);
            return;
        }
        final FlareJfrEvents.FlareStatsEvent event = new FlareJfrEvents.FlareStatsEvent();
        event.submissionId = submissionId;
        event.draws = stats.draws();
        event.batches = stats.batches();
        event.breaksByReason = stats.formatBreaksByReason();
        event.uploadedBytes = stats.uploadedBytes();
        event.wraps = stats.wraps();
        event.fencesCreated = stats.fencesCreated();
        event.fenceWaitNs = stats.fenceWaitNs();
        event.stateChanges = stats.stateChanges();
        event.blockingCalls = blockingDelta;
        event.topBlockingSite = siteSnapshot;
        event.topBlockingPname = pnameSnapshot;
        event.commit();
        maybeFlushPeriodicDiagnostics(session, flareHost);
    }

    private static boolean isGpuTimingActive() {
        return LOG_RENDER_DIAGNOSTICS || GPU_TIMING_PROBE.isEnabled() || DIAGNOSTICS_PROBE.isEnabled();
    }

    private static boolean isDiagnosticsActive() {
        return LOG_RENDER_DIAGNOSTICS || DIAGNOSTICS_PROBE.isEnabled();
    }

    private static void emitGpuTimingEvent(final long submissionId,
                                           final long frameId,
                                           final long cpuTotalNs,
                                           final long cpuModernNs,
                                           final long cpuBatchNs,
                                           final long cpuOtherGlNs,
                                           final long gpuTotalNs,
                                           final boolean stageSampled,
                                           final long gpuModernNs,
                                           final long gpuBatchNs,
                                           final long gpuOtherGlNs) {
        if (!GPU_TIMING_PROBE.isEnabled()) {
            return;
        }
        final FlareJfrEvents.FlareGpuTimingEvent ev = new FlareJfrEvents.FlareGpuTimingEvent();
        ev.submissionId = submissionId;
        ev.frameId = frameId;
        ev.cpuTotalNs = cpuTotalNs;
        ev.cpuModernNs = cpuModernNs;
        ev.cpuBatchNs = cpuBatchNs;
        ev.cpuOtherGlNs = cpuOtherGlNs;
        ev.gpuTotalNs = gpuTotalNs;
        ev.stageSampled = stageSampled;
        ev.gpuModernNs = gpuModernNs;
        ev.gpuBatchNs = gpuBatchNs;
        ev.gpuOtherGlNs = gpuOtherGlNs;
        ev.commit();
    }

    private void maybeFlushPeriodicDiagnostics(final @Nullable ReplaySession session, final @Nullable FlareGlHost host) {
        final boolean active = isDiagnosticsActive();
        if (!active) {
            if (diagnosticsPreviouslyActive) {
                diagnosticsPreviouslyActive = false;
                diagnosticsWindowSubmissions = 0;
                lastDiagnosticsFlushNanos = 0L;
                gpuTimer.resetWindowCounters();
                if (session != null) {
                    session.resetDiagnostics();
                }
            }
            return;
        }
        diagnosticsPreviouslyActive = true;
        diagnosticsWindowSubmissions++;
        final long now = System.nanoTime();
        if (lastDiagnosticsFlushNanos == 0L) {
            lastDiagnosticsFlushNanos = now;
            return;
        }
        if (now - lastDiagnosticsFlushNanos < DIAGNOSTICS_FLUSH_INTERVAL_NS) {
            return;
        }
        if (host != null && org.lwjgl.opengl.Display.isCreated()) {
            gpuTimer.pollCompleted(host, GPU_SAMPLE_EMITTER);
        }
        final String gpuSummary = gpuTimer.drainWindowSummary();
        final FlareReplayDiagnosticsSnapshot diag = session != null
                ? session.drainDiagnostics(DIAGNOSTICS_TOP_LIMIT)
                : FlareReplayDiagnosticsSnapshot.EMPTY;
        final int submissions = diagnosticsWindowSubmissions;
        diagnosticsWindowSubmissions = 0;
        lastDiagnosticsFlushNanos = now;

        if (gpuSummary.isEmpty() && diag.isEmpty()) {
            return;
        }
        if (DIAGNOSTICS_PROBE.isEnabled()) {
            final FlareJfrEvents.FlareDiagnosticsEvent ev = new FlareJfrEvents.FlareDiagnosticsEvent();
            ev.submissions = submissions;
            ev.gpuSummary = gpuSummary;
            ev.topPipelineBreaks = diag.topPipelineBreaks();
            ev.topStateBreaks = diag.topStateBreaks();
            ev.topTextureBreaks = diag.topTextureBreaks();
            ev.topLegacyBreaks = diag.topLegacyBreaks();
            ev.topPipelineWork = diag.topPipelineWork();
            ev.commit();
        }
        if (LOG_RENDER_DIAGNOSTICS) {
            LOGGER.info("[SSOptimizer][RenderDiag] subs=" + submissions
                    + (gpuSummary.isEmpty() ? "" : " | " + gpuSummary)
                    + (diag.topPipelineBreaks().isEmpty() ? "" : "\n  pipeBreaks: " + diag.topPipelineBreaks())
                    + (diag.topStateBreaks().isEmpty() ? "" : "\n  stateBreaks: " + diag.topStateBreaks())
                    + (diag.topTextureBreaks().isEmpty() ? "" : "\n  texBreaks: " + diag.topTextureBreaks())
                    + (diag.topLegacyBreaks().isEmpty() ? "" : "\n  legacyBreaks: " + diag.topLegacyBreaks())
                    + (diag.topPipelineWork().isEmpty() ? "" : "\n  pipelineWork: " + diag.topPipelineWork()));
        }
    }

    private static final class Cursor {

        int entryIndex;
        int innerIndex;

        Cursor(final int entryIndex, final int innerIndex) {
            this.entryIndex = entryIndex;
            this.innerIndex = innerIndex;
        }

    }

    private void runFrameFailureHook() {
        final Runnable hook = frameFailureHook;
        if (hook == null) {
            return;
        }
        try {
            hook.run();
        } catch (Throwable hookError) {
            LOGGER.warn("[SSOptimizer] 帧失败钩子执行异常（已忽略，不影响渲染线程主循环）", hookError);
        }
    }

    private @Nullable ContinuationTask runOrRequeue(final long frameSequence,
                                                    final long submissionId,
                                                    final long frameId,
                                                    final boolean tracked,
                                                    final int sliceIndex,
                                                    final List<Object> entries,
                                                    final List<FrameFence> fences,
                                                    final CompletableFuture<@Nullable Void> completion,
                                                    final Cursor cursor,
                                                    final @Nullable RenderFrame owningFrame,
                                                    final @Nullable ContinuationTask activeContinuation,
                                                    final @Nullable FlareGlHost timingHost) {
        int nextEntry = cursor.entryIndex;
        int nextInner = cursor.innerIndex;
        boolean inMergedRun = false;
        boolean hasOpenModernSession = false;
        Throwable primaryFailure = null;
        final ReplaySession session = replaySession;
        try {
            int entryIdx = cursor.entryIndex;
            int innerIdx = cursor.innerIndex;
            final int totalEntries = entries.size();
            while (entryIdx < totalEntries) {
                ensureRunning();
                cursor.entryIndex = entryIdx;
                cursor.innerIndex = innerIdx;
                final Object topEntry = entries.get(entryIdx);
                final CommandSegment compositeSeg;
                final Object logicalEntry;
                final boolean advanceTopAfter;
                if (topEntry instanceof CommandSegment seg && seg.hasExternalEntries()) {
                    final int segCount = seg.entryCount();
                    if (innerIdx >= segCount) {
                        seg.releaseConsumed();
                        entryIdx++;
                        innerIdx = 0;
                        nextEntry = entryIdx;
                        nextInner = 0;
                        continue;
                    }
                    compositeSeg = seg;
                    logicalEntry = seg.externalEntryAt(innerIdx);
                    advanceTopAfter = (innerIdx + 1 >= segCount);
                } else {
                    compositeSeg = null;
                    logicalEntry = topEntry;
                    advanceTopAfter = true;
                }

                if (logicalEntry instanceof CommandSegment segment) {
                    inMergedRun = false;
                    if (segment.isEmpty()) {
                        nextEntry = (compositeSeg != null) ? entryIdx : (entryIdx + 1);
                        nextInner = (compositeSeg != null) ? (innerIdx + 1) : 0;
                        segment.release();
                    } else {
                        if (session == null) {
                            throw new IllegalStateException("[SSOptimizer] 队列未绑定 ReplaySession，无法回放 CommandSegment");
                        }
                        if (timingHost != null) {
                            gpuTimer.switchStage(timingHost, RenderGpuTimer.STAGE_MODERN);
                        }
                        nextEntry = (compositeSeg != null) ? entryIdx : (entryIdx + 1);
                        nextInner = (compositeSeg != null) ? (innerIdx + 1) : 0;
                        hasOpenModernSession = true;
                        session.executeSegment(segment);
                    }
                } else {
                    final GlCommand command = (GlCommand) Objects.requireNonNull(logicalEntry, "command");
                    if (hasOpenModernSession) {
                        hasOpenModernSession = false;
                        Objects.requireNonNull(session).ensureLegacy();
                    }
                    try {
                        if (command instanceof MergedBatchCommand merged) {
                            if (timingHost != null) {
                                gpuTimer.switchStage(timingHost, RenderGpuTimer.STAGE_BATCH);
                            }
                            final Object nextLogical = peekNextLogicalEntry(
                                    entries, compositeSeg, entryIdx, innerIdx, totalEntries);
                            final boolean runTail = nextLogical == null
                                    || nextLogical.getClass() != command.getClass();
                            nextEntry = (compositeSeg != null) ? entryIdx : (entryIdx + 1);
                            nextInner = (compositeSeg != null) ? (innerIdx + 1) : 0;
                            merged.executeMerged(!inMergedRun, runTail);
                            inMergedRun = !runTail;
                        } else {
                            nextEntry = (compositeSeg != null) ? entryIdx : (entryIdx + 1);
                            nextInner = (compositeSeg != null) ? (innerIdx + 1) : 0;
                            final boolean skipRedundantFlush = ProbeSiteCommand.unwrap(command) instanceof FlushGlCommand
                                    && isPrecedingFlushSubsumedByNext(
                                            peekNextLogicalEntry(
                                                    entries, compositeSeg, entryIdx, innerIdx, totalEntries));
                            if (!skipRedundantFlush) {
                                if (timingHost != null) {
                                    gpuTimer.switchStage(timingHost, RenderGpuTimer.STAGE_OTHER_GL);
                                }
                                command.execute();
                            }
                            inMergedRun = false;
                        }
                    } catch (SuspendFrameException suspend) {
                        if (ProbeSiteCommand.unwrap(command) instanceof DiscardableGlCommand) {
                            throw new IllegalStateException("[SSOptimizer] 持有一次性资源的 GL 命令请求续跑", suspend);
                        }
                        nextEntry = entryIdx;
                        nextInner = innerIdx;
                        final ContinuationTask continuation;
                        if (activeContinuation != null) {
                            activeContinuation.updateCursor(entryIdx, innerIdx);
                            continuation = activeContinuation;
                        } else {
                            if (owningFrame != null) {
                                owningFrame.detachStateForContinuation();
                            }
                            continuation = new ContinuationTask(
                                    frameSequence, submissionId, frameId, tracked, sliceIndex + 1, entries, fences, completion, entryIdx, innerIdx);
                        }
                        return continuation;
                    }
                }

                if (glErrorProbe == GlErrorProbe.COMMAND) {
                    if (hasOpenModernSession) {
                        hasOpenModernSession = false;
                        Objects.requireNonNull(session).ensureLegacy();
                    }
                    boolean hadError = drainGlErrors("命令 " + probeEntryName(Objects.requireNonNull(logicalEntry)) + " 之后");
                    if (hadError && logicalEntry instanceof ProbeSiteCommand probe) {
                        logProbeRecordingSite(probe);
                    }
                }

                if (advanceTopAfter) {
                    if (compositeSeg != null) {
                        compositeSeg.releaseConsumed();
                    }
                    entryIdx++;
                    innerIdx = 0;
                    nextEntry = entryIdx;
                    nextInner = 0;
                } else {
                    innerIdx++;
                    nextEntry = entryIdx;
                    nextInner = innerIdx;
                }
                final ReentrantLock activeLock = heldExecutionLock;
                if (activeLock != null && !inMergedRun && !hasOpenModernSession && activeLock.hasQueuedThreads()) {
                    yieldExecutionLock(activeLock);
                }
            }
            return null;
        } catch (Throwable failure) {
            primaryFailure = failure;
            discardEntries(entries, nextEntry, nextInner, failure);
            throw failure;
        } finally {
            if (hasOpenModernSession && session != null) {
                if (primaryFailure != null) {
                    try {
                        session.ensureLegacy();
                    } catch (Throwable cleanupFailure) {
                        reportCleanupFailure("[SSOptimizer] 失败帧退出时还原 Flare2D 兼容域状态出错", primaryFailure, cleanupFailure);
                    }
                } else {
                    session.ensureLegacy();
                }
            }
        }
    }

    private static @Nullable Object peekNextLogicalEntry(final List<Object> entries,
                                                         final @Nullable CommandSegment compositeSeg,
                                                         final int entryIdx,
                                                         final int innerIdx,
                                                         final int totalEntries) {
        if (compositeSeg != null && innerIdx + 1 < compositeSeg.entryCount()) {
            return compositeSeg.externalEntryAt(innerIdx + 1);
        }
        final int nextTopIdx = entryIdx + 1;
        if (nextTopIdx >= totalEntries) {
            return null;
        }
        final Object candidate = entries.get(nextTopIdx);
        return (candidate instanceof CommandSegment nextSeg && nextSeg.hasExternalEntries())
                ? peekNextFromTop(entries, nextTopIdx, totalEntries)
                : candidate;
    }

    private static boolean isPrecedingFlushSubsumedByNext(final @Nullable Object nextLogical) {
        return nextLogical instanceof GlCommand nextCmd
                && ProbeSiteCommand.unwrap(nextCmd).subsumesPrecedingFlush();
    }

    private void yieldExecutionLock(final ReentrantLock lock) {
        heldExecutionLock = null;
        lock.unlock();
        try {
            Thread.onSpinWait();
        } finally {
            final long waitStartNs = System.nanoTime();
            lock.lock();
            activeReplayYieldLockWaitNs += Math.max(0L, System.nanoTime() - waitStartNs);
            heldExecutionLock = lock;
        }
    }

    private void parkWithLockReleased(final long nanos) {
        final ReentrantLock lock = heldExecutionLock;
        if (lock == null) {
            LockSupport.parkNanos(nanos);
            return;
        }
        heldExecutionLock = null;
        lock.unlock();
        try {
            LockSupport.parkNanos(nanos);
        } finally {
            lock.lock();
            heldExecutionLock = lock;
        }
    }

    /**
     * 跨越后续可能为空的复合 {@link CommandSegment}，前瞻第一条非空逻辑条目。
     */
    private static @Nullable Object peekNextFromTop(final List<Object> entries,
                                                    final int startEntryIndex,
                                                    final int totalEntries) {
        for (int scan = startEntryIndex; scan < totalEntries; scan++) {
            final Object candidate = entries.get(scan);
            if (candidate instanceof CommandSegment nextSeg && nextSeg.hasExternalEntries()) {
                if (!nextSeg.isEmpty()) {
                    return nextSeg.externalEntryAt(0);
                }
                continue;
            }
            return candidate;
        }
        return null;
    }

    private void discardFrame(@Nullable RenderFrame frame, Throwable failure) {
        if (frame == null) {
            return;
        }
        try {
            discardEntries(frame.entries(), 0, 0, failure);
            signalFences(frame.fences(), failure);
        } finally {
            frame.completeExceptionally(failure);
            framePool.release(frame);
        }
    }

    private static void discardEntries(final List<Object> entries,
                                       final int startEntry,
                                       final int startInner,
                                       final Throwable failure) {
        for (int i = startEntry; i < entries.size(); i++) {
            final Object entry = entries.get(i);
            if (entry instanceof CommandSegment segment) {
                if (segment.hasExternalEntries()) {
                    final int innerStart = (i == startEntry) ? startInner : 0;
                    segment.discardFrom(innerStart, failure);
                } else {
                    discardSegment(segment, failure);
                }
            } else if (entry instanceof GlCommand command) {
                discardCommand(command, failure);
            }
        }
    }

    private static void discardSegment(final CommandSegment segment, final Throwable failure) {
        try {
            segment.release();
        } catch (Throwable releaseFailure) {
            reportCleanupFailure("[SSOptimizer] 释放未执行的 Flare2D CommandSegment 失败", failure, releaseFailure);
        }
    }

    private static void discardCommand(GlCommand command, Throwable failure) {
        if (ProbeSiteCommand.unwrap(command) instanceof DiscardableGlCommand owned) {
            try {
                owned.discard();
            } catch (Throwable discardFailure) {
                reportCleanupFailure("[SSOptimizer] 归还未执行的 GL 命令资源失败", failure, discardFailure);
            }
        }
    }

    private static void signalFences(List<FrameFence> fences, Throwable failure) {
        for (FrameFence fence : fences) {
            try {
                fence.signal();
            } catch (Throwable signalFailure) {
                reportCleanupFailure("[SSOptimizer] 唤醒失败渲染帧的 fence 时出错", failure, signalFailure);
            }
        }
    }

    private void probeFailedFrame(Throwable failure) {
        try {
            probeFrameErrors();
        } catch (Throwable probeFailure) {
            reportCleanupFailure("[SSOptimizer] 检查失败渲染帧的 GL 错误时出错", failure, probeFailure);
        }
    }

    private static void reportCleanupFailure(String message, Throwable failure, Throwable cleanupFailure) {
        if (cleanupFailure != failure) {
            failure.addSuppressed(cleanupFailure);
        }
        LOGGER.error(message, cleanupFailure);
    }

    private final class SyncTask<T extends @Nullable Object> implements RenderTask {

        private final Callable<T>          callable;
        private final CompletableFuture<T> result = new CompletableFuture<>();

        private final long enqueuedNanos = System.nanoTime();

        SyncTask(Callable<T> callable) {
            this.callable = callable;
        }

        @Override
        public String taskKind() {
            return "SYNC_CALL";
        }

        @Override
        public boolean hasEnqueuedNanos() {
            return true;
        }

        @Override
        public long enqueuedNanos() {
            return enqueuedNanos;
        }

        @Override
        public void run(final long queueDelayNs, final long lockWaitNs) {
            try {
                final ReplaySession session = replaySession;
                if (session != null) {
                    session.ensureLegacy();
                }
                result.complete(callable.call());
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        }

        @Override
        public void discard(Throwable failure) {
            result.completeExceptionally(failure);
        }

    }

    private void probeFrameErrors() {
        if (glErrorProbe == GlErrorProbe.FRAME) {
            probeFrameSequence++;
            drainGlErrors("帧 #" + probeFrameSequence + " 末尾");
        }
    }

    private boolean drainGlErrors(final String site) {
        final java.util.Map<Integer, Integer> counts = new java.util.LinkedHashMap<>();
        int guard = 0;
        int error;
        while ((error = glErrorSource.getAsInt()) != 0 && guard++ < 64) {
            counts.merge(error, 1, Integer::sum);
        }
        if (counts.isEmpty()) {
            return false;
        }
        final StringBuilder sb = new StringBuilder();
        counts.forEach((code, count) -> sb.append("0x").append(Integer.toHexString(code)).append('x').append(count).append(' '));
        LOGGER.warn("[SSOptimizer] GL 错误探针：" + site + " 排空到滞留 GL 错误: " + sb.toString().trim());
        return true;
    }

    private static String probeEntryName(final Object entry) {
        if (entry instanceof ProbeSiteCommand probe) {
            return probe.delegate().getClass().getSimpleName();
        }
        return entry.getClass().getSimpleName();
    }

    private void logProbeRecordingSite(final ProbeSiteCommand command) {
        final StackTraceElement[] trace = command.recordingSite().getStackTrace();
        final StringBuilder key = new StringBuilder();
        final int depth = Math.min(trace.length, 6);
        for (int i = 0; i < depth; i++) {
            key.append(trace[i].getClassName()).append('#').append(trace[i].getMethodName())
                    .append(':').append(trace[i].getLineNumber()).append(';');
        }
        if (probeSiteKeys.add(key.toString()) && probeSiteKeys.size() <= 32) {
            LOGGER.warn("[SSOptimizer] GL 错误探针：出错命令的录制点堆栈（诊断堆栈，非异常）",
                    command.recordingSite());
        }
    }

    enum GlErrorProbe {

        OFF,
        FRAME,
        COMMAND;

        static GlErrorProbe parse(final String value) {
            return switch (value.trim().toLowerCase(java.util.Locale.ROOT)) {
                case "frame" -> FRAME;
                case "command" -> COMMAND;
                case "off" -> OFF;
                default -> throw new IllegalArgumentException(
                        "[SSOptimizer] 非法 GL 错误探针模式取值: " + value + "（允许 off/frame/command）");
            };
        }

    }

}
