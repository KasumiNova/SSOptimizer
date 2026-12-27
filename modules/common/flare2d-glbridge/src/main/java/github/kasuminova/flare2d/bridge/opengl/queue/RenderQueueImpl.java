package github.kasuminova.flare2d.bridge.opengl.queue;

import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.host.ReplaySession;
import github.kasuminova.flare2d.bridge.opengl.runtime.GlBridgeRuntime;
import org.apache.log4j.Logger;
import org.jctools.queues.MpscBlockingConsumerArrayQueue;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntSupplier;
import java.util.stream.Collectors;

/** 单一平台渲染线程持有 GL 上下文；frameLock 保护当前帧指针与提交。 */
public final class RenderQueueImpl implements RenderQueue {
    public static final String RENDER_THREAD_NAME = "SSOptimizer-Render";

    private static final long SUSPEND_REQUEUE_BACKOFF_NANOS = 1_000_000L;

    private static final int SUBMISSION_QUEUE_CAPACITY = 65536;

    private static final StackWalker SITE_WALKER = StackWalker.getInstance();

    private static final long STALL_WARN_COOLDOWN_NANOS = 10_000_000_000L;

    private static final Logger LOGGER = Logger.getLogger(RenderQueueImpl.class);

    /** 首个非渲染线程的 swap 调用者认领主录制线程，aux 不得命中其录制缓存。 */
    private static volatile Thread mainThread = Thread.currentThread();

    /** aux 提交递增该纪元，使主线程仿真 GL 状态失效并重新同步。 */
    private static final java.util.concurrent.atomic.AtomicLong AUX_SUBMISSION_EPOCH =
            new java.util.concurrent.atomic.AtomicLong();

    private final FramePool framePool;
    private final StallDetector stallDetector;
    private final boolean stallTripCrash;
    private volatile long lastStallWarnNanos;
    private final MpscBlockingConsumerArrayQueue<RenderTask> submissionQueue =
            new MpscBlockingConsumerArrayQueue<>(SUBMISSION_QUEUE_CAPACITY);
    private final ConcurrentHashMap<String, LongAdder> blockingSites = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, LongAdder> blockingPnames = new ConcurrentHashMap<>();
    private final Object frameLock = new Object();
    private final Thread renderThread;

    private RenderFrame currentFrame;
    private long frameSequenceCounter;
    private volatile long lastSubmittedSequence = -1;
    /** 必须在 offer 前捕获；帧归还池后 reset 会换发 Future。 */
    private CompletableFuture<Void> lastSubmittedCompletion;

    private volatile boolean running = true;

    private final GlErrorProbe glErrorProbe;
    private final IntSupplier glErrorSource;
    private long probeFrameSequence;
    private final java.util.Set<String> probeSiteKeys = new java.util.HashSet<>();

    private volatile Runnable frameFailureHook;
    /** 可选渲染任务互斥锁：用于在特定驱动上隔离主渲染线程与共享上下文辅助线程的并发 GL 调用。 */
    private volatile ReentrantLock executionLock;
    /** 仅由渲染线程读写，记录当前帧执行期间实际持有的互斥锁，用于安全命令边界让锁与异常释放。 */
    private ReentrantLock heldExecutionLock;
    /** 整帧共享的 Flare2D 连续回放会话；注入后队列直接消费帧内 CommandSegment 并在 Legacy 边界或帧尾按需还原。 */
    private volatile ReplaySession replaySession;

    public void setFrameFailureHook(final Runnable hook) {
        this.frameFailureHook = hook;
    }

    public void setExecutionLock(final ReentrantLock lock) {
        this.executionLock = lock;
    }

    public void setReplaySession(final ReplaySession session) {
        this.replaySession = session;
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
        this.currentFrame = framePool.acquire();
        this.currentFrame.assignSequence(this.frameSequenceCounter++);
        this.renderThread = new Thread(this::renderLoop, RENDER_THREAD_NAME);
        this.renderThread.setDaemon(true);
        this.renderThread.start();
    }

    @Override
    public RenderFrame currentFrame() {
        synchronized (frameLock) {
            ensureRunning();
            return currentFrame;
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
            final int seq = currentFrame.addUnlocked(command);
            if (producer != mainThread && producer != renderThread) {
                AUX_SUBMISSION_EPOCH.incrementAndGet();
            }
            return seq;
        }
    }

    @Override
    public void submitBatch(final List<GlCommand> commands) {
        if (commands == null || commands.isEmpty()) {
            return;
        }
        final CommandEncoder encoder = CommandEncoder.create();
        for (int i = 0; i < commands.size(); i++) {
            final GlCommand command = java.util.Objects.requireNonNull(commands.get(i), "command");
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
                return currentFrame.commitSeq();
            }
        }
        final Thread producer = Thread.currentThread();
        synchronized (frameLock) {
            ensureRunning();
            if (glErrorProbe == GlErrorProbe.COMMAND && segment.hasExternalEntries()) {
                wrapSegmentForCommandProbe(segment);
            }
            final int seq = currentFrame.addSegmentUnlocked(segment);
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
            rejected = submitCurrentFrameLocked(true);
        }
        releaseRejectedFrame(rejected);
    }

    @Override
    public long swapFramesCapturingAuxEpoch() {
        final long coveredAuxEpoch;
        final RejectedFrame rejected;
        synchronized (frameLock) {
            coveredAuxEpoch = AUX_SUBMISSION_EPOCH.get();
            rejected = submitCurrentFrameLocked(true);
        }
        releaseRejectedFrame(rejected);
        return coveredAuxEpoch;
    }

    @Override
    public void flushFrameSegment() {
        RejectedFrame rejected;
        synchronized (frameLock) {
            rejected = submitCurrentFrameLocked(false);
        }
        releaseRejectedFrame(rejected);
    }

    @Override
    public void swapFramesAndSync() {
        claimMainThreadIfNeeded();
        CompletableFuture<Void> previousCompletion;
        RejectedFrame rejected;
        synchronized (frameLock) {
            previousCompletion = lastSubmittedCompletion;
            rejected = submitCurrentFrameLocked(true);
        }
        releaseRejectedFrame(rejected);
        stallDetector.onSwap();
        if (previousCompletion != null) {
            awaitCompletion(previousCompletion);
        }
    }

    private void recordBlockingSite() {
        String site = SITE_WALKER.walk(frames -> frames
                .filter(f -> !f.getClassName().startsWith("github.kasuminova.flare2d.bridge.opengl."))
                .findFirst()
                .map(f -> f.getClassName() + "." + f.getMethodName() + ":" + f.getLineNumber())
                .orElse("unknown"));
        blockingSites.computeIfAbsent(site, k -> new LongAdder()).increment();
    }

    public void recordBlockingPname(final String callName, final int pname) {
        final String key = callName + "(0x" + Integer.toHexString(pname).toUpperCase(java.util.Locale.ROOT) + ")";
        blockingPnames.computeIfAbsent(key, k -> new LongAdder()).increment();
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

    private static void awaitCompletion(CompletableFuture<Void> completion) {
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
    public <T> T get(Callable<T> getter) {
        return getInternal(getter, true);
    }

    @Override
    public <T> T getUncounted(Callable<T> getter) {
        return getInternal(getter, false);
    }

    private <T> T getInternal(Callable<T> getter, boolean countStall) {
        if (isRenderThread()) {
            // 渲染线程上的同步调用必须直接执行，否则提交队列会自死锁。
            try {
                return getter.call();
            } catch (Exception e) {
                throw new IllegalStateException("[SSOptimizer] 渲染线程内同步执行任务失败", e);
            }
        }
        if (countStall && GlBridgeRuntime.isLoadingFinished()) {
            recordBlockingSite();
            if (stallDetector.onStall()) {
                onStallTrip();
            }
        }
        SyncTask<T> task = new SyncTask<>(getter);
        offerOrThrow(task);
        try {
            return task.result.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("[SSOptimizer] 阻塞式 GL 调用被中断", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("[SSOptimizer] 渲染线程执行阻塞式调用失败", e.getCause());
        }
    }

    @Override
    public void wait(Runnable task) {
        get(() -> {
            task.run();
            return null;
        });
    }

    @Override
    public void waitUncounted(Runnable task) {
        getUncounted(() -> {
            task.run();
            return null;
        });
    }

    @Override
    public boolean isRenderThread() {
        return Thread.currentThread() == renderThread;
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
            if (!running) {
                return;
            }
            running = false;
        }
        renderThread.interrupt();
    }

    private RejectedFrame submitCurrentFrameLocked(final boolean trackForSync) {
        ensureRunning();
        RenderFrame submitted = currentFrame;
        long sequence = submitted.sequence();
        CompletableFuture<Void> completion = submitted.completionFuture();
        RenderFrame next = framePool.acquire();
        try {
            offerLocked(new FrameTask(submitted));
        } catch (RuntimeException | Error failure) {
            next.assignSequence(sequence);
            currentFrame = next;
            return new RejectedFrame(submitted, failure);
        }
        lastSubmittedSequence = sequence;
        next.assignSequence(frameSequenceCounter++);
        currentFrame = next;
        if (trackForSync) {
            lastSubmittedCompletion = completion;
        }
        return null;
    }

    private void releaseRejectedFrame(RejectedFrame rejected) {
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

    private record RejectedFrame(RenderFrame frame, Throwable failure) {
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
                try {
                    task = submissionQueue.take();
                } catch (InterruptedException e) {
                    if (!running) {
                        return;
                    }
                    LOGGER.warn("[SSOptimizer] 渲染线程被中断，继续运行", e);
                    continue;
                }
                if (running) {
                    final ReentrantLock lock = executionLock;
                    if (lock != null) {
                        lock.lock();
                        heldExecutionLock = lock;
                        try {
                            task.run();
                        } finally {
                            final ReentrantLock toUnlock = heldExecutionLock;
                            heldExecutionLock = null;
                            if (toUnlock != null) {
                                toUnlock.unlock();
                            }
                        }
                    } else {
                        task.run();
                    }
                } else {
                    task.discard(termination);
                }
            }
        } catch (Throwable failure) {
            termination = failure;
            LOGGER.error("[SSOptimizer] 渲染线程异常退出", failure);
        } finally {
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
        void run();

        void discard(Throwable failure);
    }

    private final class FrameTask implements RenderTask {
        private final RenderFrame frame;

        FrameTask(RenderFrame frame) {
            this.frame = frame;
        }

        @Override
        public void run() {
            final long frameSequence = frame.sequence();
            final List<Object> entries = frame.entries();
            final List<FrameFence> fences = frame.fences();
            final CompletableFuture<Void> completion = frame.completionFuture();
            try {
                executePayload(frameSequence, entries, fences, completion, 0, 0, frame, null);
            } finally {
                framePool.release(frame);
            }
        }

        @Override
        public void discard(Throwable failure) {
            discardFrame(frame, failure);
        }
    }

    /**
     * 挂起续跑任务：独立持有未消费条目列表、双层游标、剩余 fence 与帧完成凭证，
     * 不引用已归还帧池的 {@link RenderFrame}，多次挂起直接推进游标复入队列。
     */
    private final class ContinuationTask implements RenderTask {
        private final long frameSequence;
        private final List<Object> entries;
        private final List<FrameFence> fences;
        private final CompletableFuture<Void> completion;
        private int entryIndex;
        private int innerIndex;

        ContinuationTask(final long frameSequence,
                         final List<Object> entries,
                         final List<FrameFence> fences,
                         final CompletableFuture<Void> completion,
                         final int entryIndex,
                         final int innerIndex) {
            this.frameSequence = frameSequence;
            this.entries = entries;
            this.fences = fences;
            this.completion = completion;
            this.entryIndex = entryIndex;
            this.innerIndex = innerIndex;
        }

        void updateCursor(final int nextEntryIndex, final int nextInnerIndex) {
            this.entryIndex = nextEntryIndex;
            this.innerIndex = nextInnerIndex;
        }

        @Override
        public void run() {
            executePayload(frameSequence, entries, fences, completion, entryIndex, innerIndex, null, this);
        }

        @Override
        public void discard(Throwable failure) {
            try {
                discardEntries(entries, entryIndex, innerIndex, failure);
                signalFences(fences, failure);
            } finally {
                completion.completeExceptionally(failure);
            }
        }
    }

    private void executePayload(final long frameSequence,
                                final List<Object> entries,
                                final List<FrameFence> fences,
                                final CompletableFuture<Void> completion,
                                final int startEntryIndex,
                                final int startInnerIndex,
                                final RenderFrame owningFrame,
                                final ContinuationTask activeContinuation) {
        boolean continued = false;
        boolean probing = false;
        final Cursor cursor = new Cursor(startEntryIndex, startInnerIndex);
        try {
            continued = runOrRequeue(
                    frameSequence, entries, fences, completion, cursor, owningFrame, activeContinuation);
            if (!continued) {
                probing = true;
                probeFrameErrors();
                completion.complete(null);
            }
        } catch (Throwable failure) {
            try {
                if (!continued) {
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

    private boolean runOrRequeue(final long frameSequence,
                                 final List<Object> entries,
                                 final List<FrameFence> fences,
                                 final CompletableFuture<Void> completion,
                                 final Cursor cursor,
                                 final RenderFrame owningFrame,
                                 final ContinuationTask activeContinuation) {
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
                        nextEntry = (compositeSeg != null) ? entryIdx : (entryIdx + 1);
                        nextInner = (compositeSeg != null) ? (innerIdx + 1) : 0;
                        hasOpenModernSession = true;
                        session.executeSegment(segment);
                    }
                } else {
                    final GlCommand command = (GlCommand) logicalEntry;
                    if (hasOpenModernSession) {
                        hasOpenModernSession = false;
                        session.ensureLegacy();
                    }
                    try {
                        if (command instanceof MergedBatchCommand merged) {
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
                            final boolean skipRedundantFlush =
                                    ProbeSiteCommand.unwrap(command) instanceof FlushGlCommand
                                            && isPrecedingFlushSubsumedByNext(
                                                    peekNextLogicalEntry(
                                                            entries, compositeSeg, entryIdx, innerIdx, totalEntries));
                            if (!skipRedundantFlush) {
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
                        parkWithLockReleased(SUSPEND_REQUEUE_BACKOFF_NANOS);
                        final ContinuationTask continuation;
                        if (activeContinuation != null) {
                            activeContinuation.updateCursor(entryIdx, innerIdx);
                            continuation = activeContinuation;
                        } else {
                            if (owningFrame != null) {
                                owningFrame.detachStateForContinuation();
                            }
                            continuation = new ContinuationTask(
                                    frameSequence, entries, fences, completion, entryIdx, innerIdx);
                        }
                        offerOrThrow(continuation);
                        return true;
                    }
                }

                if (glErrorProbe == GlErrorProbe.COMMAND) {
                    if (hasOpenModernSession) {
                        hasOpenModernSession = false;
                        session.ensureLegacy();
                    }
                    boolean hadError = drainGlErrors("命令 " + probeEntryName(logicalEntry) + " 之后");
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
            return false;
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

    private static Object peekNextLogicalEntry(final List<Object> entries,
                                               final CommandSegment compositeSeg,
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

    private static boolean isPrecedingFlushSubsumedByNext(final Object nextLogical) {
        return nextLogical instanceof GlCommand nextCmd
                && ProbeSiteCommand.unwrap(nextCmd).subsumesPrecedingFlush();
    }

    private void yieldExecutionLock(final ReentrantLock lock) {
        heldExecutionLock = null;
        lock.unlock();
        try {
            Thread.onSpinWait();
        } finally {
            lock.lock();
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

    /** 跨越后续可能为空的复合 {@link CommandSegment}，前瞻第一条非空逻辑条目。 */
    private static Object peekNextFromTop(final List<Object> entries,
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

    private void discardFrame(RenderFrame frame, Throwable failure) {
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

    private final class SyncTask<T> implements RenderTask {
        private final Callable<T> callable;
        private final CompletableFuture<T> result = new CompletableFuture<>();

        SyncTask(Callable<T> callable) {
            this.callable = callable;
        }

        @Override
        public void run() {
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
        counts.forEach((code, count) ->
                sb.append("0x").append(Integer.toHexString(code)).append('x').append(count).append(' '));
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
