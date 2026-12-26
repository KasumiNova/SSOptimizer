package github.kasuminova.ssoptimizer.bridge.state;

import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.ssoptimizer.bridge.batch.ClientPointerState;
import github.kasuminova.ssoptimizer.bridge.batch.DrawCommand;
import github.kasuminova.ssoptimizer.bridge.batch.ImmediateVertexSink;
import github.kasuminova.ssoptimizer.bridge.memory.NativeSyncOpsImpl;
import github.kasuminova.ssoptimizer.bridge.batch.PointerSnapshotGroup;
import github.kasuminova.ssoptimizer.bridge.memory.RealSyncOps;
import github.kasuminova.ssoptimizer.bridge.memory.RealSyncOpsImpl;
import github.kasuminova.ssoptimizer.bridge.batch.VertexBatchCommand;
import github.kasuminova.ssoptimizer.bridge.batch.VertexStream;
import github.kasuminova.ssoptimizer.bridge.batch.VertexStreamBufferPool;
import github.kasuminova.ssoptimizer.bridge.draw.GluSphereMeshCache;
import github.kasuminova.ssoptimizer.common.render.queue.DiscardableGlCommand;
import github.kasuminova.ssoptimizer.common.render.queue.GlCommand;
import github.kasuminova.ssoptimizer.common.render.queue.RenderFrame;
import github.kasuminova.ssoptimizer.common.render.queue.RenderQueue;
import github.kasuminova.ssoptimizer.common.render.queue.RenderQueueImpl;
import github.kasuminova.ssoptimizer.common.runtime.NativeRuntime;
import github.kasuminova.ssoptimizer.util.buffer.BufferSnapshotPool;
import org.apache.log4j.Logger;
import org.lwjgl.LWJGLException;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.ShortBuffer;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntSupplier;

/**
 * OpenGL 桥接入口共享的队列、录制上下文、阻塞通道与快照池。录制侧状态按生产者线程隔离，
 * 真实 GL 调用在渲染线程执行；aux 原生线程直接操作其共享上下文。
 */
public final class BridgeSupport {
    private static final Logger LOGGER = Logger.getLogger(BridgeSupport.class);

    public static volatile boolean stateDedupEnabled = true;

    public static volatile boolean shadowStateDedupEnabled = true;

    public static volatile boolean deferredGlEndEnabled = true;

    public static volatile boolean streamMatrixOpsEnabled = true;

    public static volatile boolean streamStateOpsEnabled = true;

    public static volatile int deferredGlEndThresholdBytes = 1 << 20;

    private static volatile BufferSnapshotPool pool = new BufferSnapshotPool();
    private static volatile CommandPool<DrawCommand> drawCommands = new CommandPool<>(DrawCommand::new);
    private static volatile CommandPool<VertexBatchCommand> vertexBatches = new CommandPool<>(VertexBatchCommand::new);
    private static volatile CommandPool<PointerSnapshotGroup> snapshotGroups = new CommandPool<>(PointerSnapshotGroup::new);
    private static volatile VertexStreamBufferPool vertexStreamBuffers = new VertexStreamBufferPool();
    private static final ThreadLocal<RecordingContext> RECORDING_CONTEXT = ThreadLocal.withInitial(RecordingContext::new);
    /** 并行次级切片录制期间专用上下文，彻底隔离主录制线程的仿真状态与未闭合流。 */
    private static final ThreadLocal<RecordingContext> SLICE_RECORDING_CONTEXT = ThreadLocal.withInitial(RecordingContext::new);
    private static volatile boolean parallelRenderActive;
    private static int parallelRenderDepth;
    /** 仅主录制线程在帧边界写入，其他线程仅在 owner 匹配时读取。 */
    private static volatile RecordingContext mainRecordingContext;
    public static final int BUFFER_ID_STASH_BATCH = 512;
    public static final int BUFFER_ID_STASH_LOW_WATER = 256;
    private static volatile ConcurrentLinkedQueue<Integer> bufferIdStash = new ConcurrentLinkedQueue<>();
    private static volatile AtomicInteger bufferIdStashCount = new AtomicInteger();
    public static final int TEXTURE_ID_STASH_BATCH = 1024;
    public static final int TEXTURE_ID_STASH_LOW_WATER = 512;
    private static volatile ConcurrentLinkedQueue<Integer> textureIdStash = new ConcurrentLinkedQueue<>();
    private static volatile AtomicInteger textureIdStashCount = new AtomicInteger();
    private static volatile AtomicBoolean textureIdRefillQueued = new AtomicBoolean();
    private static final ThreadLocal<IntBuffer> BUFFER_ID_SCRATCH = ThreadLocal.withInitial(
            () -> ByteBuffer.allocateDirect(BUFFER_ID_STASH_BATCH * Integer.BYTES)
                    .order(ByteOrder.nativeOrder()).asIntBuffer());
    private static final ThreadLocal<IntBuffer> TEXTURE_ID_SCRATCH = ThreadLocal.withInitial(
            () -> ByteBuffer.allocateDirect(TEXTURE_ID_STASH_BATCH * Integer.BYTES)
                    .order(ByteOrder.nativeOrder()).asIntBuffer());
    private static volatile int executedArrayBufferBinding;
    private static final FlareGlHost FLARE_HOST = FlareGlHost.createLwjgl3();
    private static final RenderExecutionState EXECUTION_STATE =
            new RenderExecutionState(FLARE_HOST.stateTracker());
    private static final int CLIENT_ATTRIB_STACK_MAX = 64;
    private static final int[] clientAttribMasks       = new int[CLIENT_ATTRIB_STACK_MAX];
    private static final int[] clientAttribArrayBuffer = new int[CLIENT_ATTRIB_STACK_MAX];
    private static int clientAttribDepth;

    /** 生产队列上只有渲染线程可写执行侧簿记，aux 原生线程的绑定属于各自共享上下文。 */
    private static boolean isBookkeepingThread() {
        final RenderQueue q = queue;
        return !(q instanceof RenderQueueImpl) || q.isRenderThread();
    }

    private static final int BIND_TRACE_CAPACITY = 64;
    private static final int BIND_TRACE_MASK     = BIND_TRACE_CAPACITY - 1;
    private static final BindTraceEvent[] BIND_TRACE = createBindTrace();
    private static final AtomicLong BIND_TRACE_SEQ = new AtomicLong();
    private static volatile java.util.function.IntSupplier arrayBufferBindingProbe =
            () -> org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER_BINDING);

    private static final class BindTraceEvent {
        public long   seq;
        public int    buffer;
        public String origin;
        public String recordThread;
    }

    private static BindTraceEvent[] createBindTrace() {
        final BindTraceEvent[] events = new BindTraceEvent[BIND_TRACE_CAPACITY];
        for (int i = 0; i < events.length; i++) {
            events[i] = new BindTraceEvent();
        }
        return events;
    }
    private static volatile int displayListCompileDepth;
    private static volatile Object mainGlContextToken = new Object();
    private static volatile GlDriverProfile driverProfile = GlDriverProfile.UNKNOWN;
    /** Windows Intel 驱动专用：在渲染线程任务与 aux 原生线程 GL 调用之间建立互斥。 */
    private static volatile ReentrantLock sharedContextLock;

    private static volatile RenderQueue queue;

    private static volatile long frameSubmitSeq;
    private static volatile java.util.function.Supplier<GlStateSnapshot> stateSnapshotSource =
            GlStateSnapshot::capture;
    private static volatile boolean auxResyncLogged;
    private static volatile RealSyncOps syncOps = RealSyncOpsImpl.INSTANCE;

    private static final java.util.List<Runnable> CONTEXT_RECREATED_LISTENERS =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    private BridgeSupport() {
    }

    public static void install(RenderQueue renderQueue) {
        if (queue != renderQueue) {
            UniformLookup.clear();
        }
        queue = renderQueue;
        if (renderQueue instanceof RenderQueueImpl) {
            final RenderQueueImpl impl = (RenderQueueImpl) renderQueue;
            impl.setFrameFailureHook(BridgeSupport::reconcileArrayBufferBindingAfterFailure);
            impl.setExecutionLock(sharedContextLock);
            impl.setReplaySession(FLARE_HOST.replaySession());
        } else if (renderQueue != null) {
            LOGGER.warn("[SSOptimizer] 命令消费者不是 RenderQueueImpl（"
                    + renderQueue.getClass().getName() + "），帧失败簿记自愈钩子未注册");
        }
    }

    public static void uninstall() {
        if (queue instanceof RenderQueueImpl) {
            final RenderQueueImpl impl = (RenderQueueImpl) queue;
            impl.setFrameFailureHook(null);
            impl.setExecutionLock(null);
            impl.setReplaySession(null);
        }
        sharedContextLock = null;
        queue = null;
        CONTEXT_RECREATED_LISTENERS.clear();
        RECORDING_CONTEXT.remove();
        SLICE_RECORDING_CONTEXT.remove();
        parallelRenderActive = false;
        parallelRenderDepth = 0;
        mainRecordingContext = null;
        executedArrayBufferBinding = 0;
        EXECUTION_STATE.onContextRecreated();
        FLARE_HOST.onContextRecreated();
        VertexBatchCommand.onContextRecreated();
        GluSphereMeshCache.onContextRecreated();
        RetainedListManager.reset();
        clientAttribDepth = 0;
        BIND_TRACE_SEQ.set(0);
        for (final BindTraceEvent event : BIND_TRACE) {
            event.seq = 0;
            event.buffer = 0;
            event.origin = null;
            event.recordThread = null;
        }
        arrayBufferBindingProbe =
                () -> org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER_BINDING);
        resetMainGlContext();
        frameSubmitSeq = 0;
        stateSnapshotSource = GlStateSnapshot::capture;
        syncOps = RealSyncOpsImpl.INSTANCE;
        auxResyncLogged = false;
        RenderQueueImpl.resetAuxSubmissionEpochForTesting();
        drawCommands = new CommandPool<>(DrawCommand::new);
        vertexBatches = new CommandPool<>(VertexBatchCommand::new);
        snapshotGroups = new CommandPool<>(PointerSnapshotGroup::new);
        vertexStreamBuffers = new VertexStreamBufferPool();
        bufferIdStash = new ConcurrentLinkedQueue<>();
        bufferIdStashCount = new AtomicInteger();
        textureIdStash = new ConcurrentLinkedQueue<>();
        textureIdStashCount = new AtomicInteger();
        textureIdRefillQueued = new AtomicBoolean();
    }

    public static RenderQueue queue() {
        RenderQueue q = queue;
        if (q == null) {
            throw new IllegalStateException("[SSOptimizer] bridge 的 RenderQueue 未安装（install 未被调用）");
        }
        return q;
    }

    /** 提交前必须先刷出挂起的顶点流，避免本帧内容越过帧边界。 */
    public static void swapFrames() {
        rejectBlockingInSecondarySlice();
        flushVertexStream();
        queue().swapFrames();
        frameSubmitSeq++;
        refreshMainRecordingContext();
    }

    /** 将当前已录制命令立即派发给渲染线程，不覆盖帧尾 swapFramesAndSync 等待的上一帧完成锚点。 */
    public static void flushFrameSegment() {
        rejectBlockingInSecondarySlice();
        flushVertexStream();
        queue().flushFrameSegment();
        frameSubmitSeq++;
        refreshMainRecordingContext();
    }

    public static void swapFramesAndSync() {
        rejectBlockingInSecondarySlice();
        flushVertexStream();
        queue().swapFramesAndSync();
        frameSubmitSeq++;
        refreshMainRecordingContext();
    }

    public static void enterParallelRenderPhase() {
        parallelRenderDepth++;
        parallelRenderActive = true;
    }

    public static void exitParallelRenderPhase() {
        if (parallelRenderDepth > 0) {
            parallelRenderDepth--;
        }
        if (parallelRenderDepth == 0) {
            parallelRenderActive = false;
        }
    }

    /** 绑定当前线程的次级切片录制上下文；必须与 {@link #endSecondarySlice()} 成对调用。 */
    public static void beginSecondarySlice(final SecondarySliceRecorder recorder) {
        final RecordingContext sliceCtx = SLICE_RECORDING_CONTEXT.get();
        resetSecondarySliceContext(sliceCtx);
        sliceCtx.sliceRecorder = recorder;
    }

    public static void endSecondarySlice() {
        final RecordingContext sliceCtx = SLICE_RECORDING_CONTEXT.get();
        final SecondarySliceRecorder recorder = sliceCtx.sliceRecorder;
        if (recorder != null && !recorder.isFallback()) {
            sliceCtx.simulatedState.exportSecondarySliceDelta(recorder.stateDelta());
        }
        sliceCtx.sliceRecorder = null;
        resetSecondarySliceContext(sliceCtx);
    }

    public static void abortSecondarySlice(final SecondarySliceRecorder recorder, final String reason) {
        final RecordingContext sliceCtx = SLICE_RECORDING_CONTEXT.get();
        resetSecondarySliceContext(sliceCtx);
        recorder.discardRecordedCommands();
        recorder.markFallback(reason);
    }

    private static void resetSecondarySliceContext(final RecordingContext sliceCtx) {
        sliceCtx.vertexStream.discardPending();
        sliceCtx.vertexStreamStartsOpen = false;
        sliceCtx.stateDedup.invalidate();
        sliceCtx.pointerState.resetForSecondarySlice();
        sliceCtx.simulatedState.resetForSecondarySlice();
        sliceCtx.recordingRetainedList = false;
        sliceCtx.retainedListStartPos = 0;
        sliceCtx.retainedListStartStateSeq = 0;
        sliceCtx.retainedListStartMatrixSeq = 0;
        sliceCtx.retainedListStartTexSeq = 0;
        sliceCtx.retainedListStartSpriteCount = 0;
        sliceCtx.retainedListUncacheable = false;
        sliceCtx.activeRetainedListToken = null;
    }

    public static boolean isRecordingSecondarySlice() {
        return parallelRenderActive && SLICE_RECORDING_CONTEXT.get().sliceRecorder != null;
    }

    public static void invalidateMainContextAfterParallelRender() {
        final RecordingContext ctx = recordingContext();
        ctx.stateDedup.invalidate();
        ctx.simulatedState.invalidateAfterParallelRender();
    }

    public static void applySecondarySliceState(final SecondarySliceRecorder recorder) {
        final RecordingContext ctx = recordingContext();
        ctx.stateDedup.invalidate();
        ctx.simulatedState.applySecondarySliceDelta(recorder.stateDelta());
    }

    private static void rejectBlockingInSecondarySlice() {
        if (isRecordingSecondarySlice()) {
            throw ParallelRecordFallbackException.BLOCKING_GL_CALL;
        }
    }

    /** 帧边界重置去重缓存，状态命令不得跨帧去重。 */
    private static void refreshMainRecordingContext() {
        RecordingContext ctx = RECORDING_CONTEXT.get();
        ctx.dedupFrame = queue().currentFrame();
        ctx.stateDedup.invalidate();
        if (RenderQueueImpl.isMainThread()) {
            mainRecordingContext = ctx;
        }
    }

    public static void invalidateStateDedup() {
        recordingContext().stateDedup.invalidate();
    }

    public static void enqueueActiveTexture(int textureEnum, GlCommand command) {
        RecordingContext ctx = recordingContext();
        if (!stateDedupEnabled || ctx.auxNative || ctx.isRecordingDisplayList()
                || isCompilingDisplayList() || queue().isRenderThread()) {
            ctx.stateDedup.invalidate();
            enqueue(ctx, command);
            return;
        }
        RenderFrame frame = currentDedupFrame(ctx);
        int committedSeq = enqueueReturningSeq(ctx, command);
        ctx.stateDedup.onActiveTexture(frame, committedSeq, textureEnum);
    }

    public static void onDeleteTexture(int textureId) {
        recordingContext().stateDedup.onDeleteTexture(textureId);
        RetainedListManager.invalidateTexturedLists();
    }

    public static void onDeleteTextures(IntBuffer textures) {
        StateDedup dedup = recordingContext().stateDedup;
        for (int i = textures.position(); i < textures.limit(); i++) {
            dedup.onDeleteTexture(textures.get(i));
        }
        RetainedListManager.invalidateTexturedLists();
    }

    public static void invalidateStateTex2d() {
        recordingContext().stateDedup.invalidateTex2d();
    }

    public static void invalidateStateCap(int cap) {
        recordingContext().stateDedup.invalidateCap(cap);
    }

    public static void invalidateStateBlend() {
        recordingContext().stateDedup.invalidateBlend();
    }

    public static void invalidateStateColorMask() {
        recordingContext().stateDedup.invalidateColorMask();
    }

    public static void invalidateStateMatrixMode() {
        recordingContext().stateDedup.invalidateMatrixMode();
    }

    public static RenderFrame currentDedupFrame(RecordingContext ctx) {
        if (ctx.sliceRecorder != null) {
            return ctx.sliceRecorder.dedupFrame();
        }
        RenderFrame frame = ctx.dedupFrame;
        if (frame == null) {
            frame = queue().currentFrame();
            ctx.dedupFrame = frame;
        }
        return frame;
    }

    public static boolean canTrackStreamShadowState(RecordingContext ctx) {
        return stateDedupEnabled
                && shadowStateDedupEnabled
                && !ctx.auxNative
                && !ctx.isRecordingDisplayList()
                && !isCompilingDisplayList()
                && queue != null
                && !queue.isRenderThread();
    }

    public static void submitWithStateImpact(GlCommand command, int stateInvalidationMask) {
        final RecordingContext ctx = recordingContext();
        if (ctx.recordingRetainedList) {
            ctx.retainedListUncacheable = true;
        }
        flushVertexStream(ctx);
        if (ctx.sliceRecorder != null) {
            final SecondarySliceRecorder recorder = ctx.sliceRecorder;
            if (stateInvalidationMask == GlDispatch.STATE_IMPACT_ALL || !stateDedupEnabled) {
                recorder.submitAndGetSeq(command);
                ctx.stateDedup.invalidate();
                return;
            }
            final RenderFrame frame = recorder.dedupFrame();
            final int seqBefore = frame.commitSeq();
            final int committedSeq = recorder.submitAndGetSeq(command);
            ctx.stateDedup.onMainCommandSubmitted(frame, seqBefore, committedSeq);
            ctx.stateDedup.applyStateImpact(stateInvalidationMask);
            return;
        }
        if (ctx.auxNative) {
            runWithSharedContextLock(command::execute);
            ctx.stateDedup.invalidate();
            return;
        }
        if (stateInvalidationMask == GlDispatch.STATE_IMPACT_ALL
                || !stateDedupEnabled
                || ctx.isRecordingDisplayList()
                || isCompilingDisplayList()
                || queue().isRenderThread()) {
            queue().submit(command);
            ctx.stateDedup.invalidate();
            return;
        }
        final RenderFrame frame = currentDedupFrame(ctx);
        final int seqBefore = frame.commitSeq();
        final int committedSeq = queue().submitAndGetSeq(command);
        ctx.stateDedup.onMainCommandSubmitted(frame, seqBefore, committedSeq);
        ctx.stateDedup.applyStateImpact(stateInvalidationMask);
    }

    public static void enqueue(GlCommand command) {
        enqueue(recordingContext(), command);
    }

    /**
     * 按当前逻辑位置提交一条 Flare2D 只读 {@link CommandSegment}，
     * 经单条物理队列内整帧共享的 {@code ReplaySession} 连续回放并跨段合批。
     *
     * <p>禁止在共享上下文辅助线程（{@code auxNative}）、显示列表编译窗口或未闭合的
     * {@code glBegin/glEnd} 开放图元内调用；若段内包含 {@code recordLegacy} 动作，
     * 会自动使录制侧状态去重失效以避免错误跳过后续传统状态调用。
     */
    public static void submitCommandSegment(final CommandSegment segment) {
        if (segment == null) {
            return;
        }
        if (segment.isEmpty()) {
            segment.release();
            return;
        }
        final RecordingContext ctx = recordingContext();
        if (ctx.auxNative) {
            throw new IllegalStateException("[SSOptimizer] 禁止在共享上下文辅助线程提交 Flare2D CommandSegment");
        }
        if (ctx.vertexStream.hasOpenSegment()) {
            throw new IllegalStateException("[SSOptimizer] 禁止在开放图元（glBegin/glEnd）窗口提交 Flare2D CommandSegment");
        }
        final boolean onRenderThread = queue().isRenderThread();
        if (onRenderThread ? isCompilingDisplayList() : ctx.isRecordingDisplayList()) {
            throw new IllegalStateException("[SSOptimizer] 禁止在显示列表编译窗口提交 Flare2D CommandSegment");
        }
        if (ctx.recordingRetainedList) {
            ctx.retainedListUncacheable = true;
        }
        flushVertexStream(ctx);
        if (ctx.sliceRecorder != null) {
            final SecondarySliceRecorder recorder = ctx.sliceRecorder;
            final RenderFrame frame = recorder.dedupFrame();
            final int seqBefore = frame.commitSeq();
            final int committedSeq = recorder.submitSegmentAndGetSeq(segment);
            ctx.stateDedup.onMainCommandSubmitted(frame, seqBefore, committedSeq);
            if (segment.containsLegacyActions()) {
                ctx.stateDedup.invalidate();
            }
            return;
        }
        if (onRenderThread) {
            if (FLARE_HOST.replaySession().hasActiveRenderPass()) {
                throw new IllegalStateException("[SSOptimizer] 渲染线程当前处于活动 RenderPass 内，禁止嵌套执行独立 CommandSegment");
            }
            ctx.stateDedup.invalidate();
            FLARE_HOST.execute(segment);
            return;
        }
        final RenderFrame frame = currentDedupFrame(ctx);
        final int seqBefore = frame.commitSeq();
        final int committedSeq = queue().submitSegmentAndGetSeq(segment);
        ctx.stateDedup.onMainCommandSubmitted(frame, seqBefore, committedSeq);
        if (segment.containsLegacyActions()) {
            ctx.stateDedup.invalidate();
        }
    }

    /** 命令须排在当前顶点流之后；aux 线程在自己的共享上下文执行。 */
    public static void enqueue(RecordingContext ctx, GlCommand command) {
        enqueueReturningSeq(ctx, command);
    }

    private static int enqueueReturningSeq(RecordingContext ctx, GlCommand command) {
        if (ctx.recordingRetainedList) {
            ctx.retainedListUncacheable = true;
        }
        flushVertexStream(ctx);
        if (ctx.sliceRecorder != null) {
            final SecondarySliceRecorder recorder = ctx.sliceRecorder;
            final RenderFrame frame = recorder.dedupFrame();
            final int seqBefore = frame.commitSeq();
            final int committedSeq = recorder.submitAndGetSeq(command);
            ctx.stateDedup.onMainCommandSubmitted(frame, seqBefore, committedSeq);
            return committedSeq;
        }
        if (ctx.auxNative) {
            runWithSharedContextLock(command::execute);
            return -1;
        }
        RenderFrame frame = currentDedupFrame(ctx);
        int seqBefore = frame.commitSeq();
        int committedSeq = queue().submitAndGetSeq(command);
        ctx.stateDedup.onMainCommandSubmitted(frame, seqBefore, committedSeq);
        return committedSeq;
    }

    /** 状态命令去重入队；编译显示列表、aux 原生线程与渲染线程直调禁止跳过。 */
    public static void enqueueState(int type, int a, int b, int c, int d, GlCommand command) {
        RecordingContext ctx = recordingContext();
        if (!stateDedupEnabled || ctx.auxNative || ctx.isRecordingDisplayList()
                || isCompilingDisplayList() || queue().isRenderThread()) {
            ctx.stateDedup.invalidate();
            enqueue(ctx, command);
            return;
        }
        RenderFrame frame = currentDedupFrame(ctx);
        StateDedup dedup = ctx.stateDedup;
        // 挂起顶点流含状态操作时：已同步进 shadow-state 的状态或纯矩阵仅打断相邻去重；未跟踪状态则全量失效。
        if (ctx.vertexStream.hasPendingUntrackedStateOps()) {
            dedup.invalidate();
        } else if (ctx.vertexStream.hasPendingMatrixOps()) {
            if (shadowStateDedupEnabled) {
                dedup.breakAdjacency();
            } else {
                dedup.invalidate();
            }
        }
        if (dedup.shouldSkip(frame, type, a, b, c, d, shadowStateDedupEnabled)) {
            return;
        }
        int committedSeq = enqueueReturningSeq(ctx, command);
        dedup.record(frame, committedSeq, type, a, b, c, d);
    }

    public static RecordingContext recordingContext() {
        if (parallelRenderActive) {
            final RecordingContext sliceCtx = SLICE_RECORDING_CONTEXT.get();
            if (sliceCtx.sliceRecorder != null) {
                return sliceCtx;
            }
        }
        RecordingContext cached = mainRecordingContext;
        if (cached != null && cached.owner == Thread.currentThread()) {
            return cached;
        }
        return RECORDING_CONTEXT.get();
    }

    public static VertexStream vertexStream() {
        return recordingContext().vertexStream;
    }

    /** 将当前线程挂起顶点流按录制顺序移交渲染线程。 */
    public static void flushVertexStream() {
        flushVertexStream(recordingContext());
    }

    public static void flushVertexStreamOnGlEnd(RecordingContext ctx) {
        if (shouldFlushOnGlEnd(ctx)) {
            flushVertexStream(ctx);
        }
    }

    public static boolean shouldFlushOnGlEnd(RecordingContext ctx) {
        return !deferredGlEndEnabled
                || ctx.auxNative
                || ctx.vertexStream.length() >= deferredGlEndThresholdBytes;
    }

    /** aux 原生线程不得挂起矩阵操作，否则后续内联回读会越过未回放命令。 */
    public static boolean shouldStreamMatrixOps(RecordingContext ctx) {
        return streamMatrixOpsEnabled && !ctx.auxNative;
    }

    public static boolean shouldStreamStateOps(RecordingContext ctx) {
        return streamStateOpsEnabled
                && streamMatrixOpsEnabled
                && stateDedupEnabled
                && !ctx.auxNative
                && !ctx.vertexStream.hasOpenSegment()
                && !ctx.isRecordingDisplayList()
                && !isCompilingDisplayList()
                && queue != null
                && !queue.isRenderThread();
    }

    public static boolean shouldStreamUniformOps(RecordingContext ctx) {
        return streamStateOpsEnabled
                && streamMatrixOpsEnabled
                && !ctx.auxNative
                && !ctx.vertexStream.hasOpenSegment()
                && !ctx.isRecordingDisplayList()
                && !isCompilingDisplayList()
                && queue != null
                && !queue.isRenderThread();
    }

    private static boolean tryStreamUniform(java.util.function.Consumer<VertexStream> writer) {
        final RecordingContext ctx = recordingContext();
        if (!shouldStreamUniformOps(ctx)) {
            return false;
        }
        if (stateDedupEnabled) {
            ctx.stateDedup.breakAdjacency();
        }
        writer.accept(ctx.vertexStream);
        if (ctx.vertexStream.length() >= deferredGlEndThresholdBytes) {
            flushVertexStream(ctx);
        }
        return true;
    }

    public static boolean tryStreamUniform1i(int location, int v0) {
        return tryStreamUniform(s -> s.uniform1i(location, v0));
    }

    public static boolean tryStreamUniform1f(int location, float v0) {
        return tryStreamUniform(s -> s.uniform1f(location, v0));
    }

    public static boolean tryStreamUniform2f(int location, float v0, float v1) {
        return tryStreamUniform(s -> s.uniform2f(location, v0, v1));
    }

    public static boolean tryStreamUniform3f(int location, float v0, float v1, float v2) {
        return tryStreamUniform(s -> s.uniform3f(location, v0, v1, v2));
    }

    public static boolean tryStreamUniform4f(int location, float v0, float v1, float v2, float v3) {
        return tryStreamUniform(s -> s.uniform4f(location, v0, v1, v2, v3));
    }

    /** 将高频状态指令经 StateDedup 过滤后并入 VertexStream，避免打断相邻 Sprite 批流。 */
    public static void streamStateOp(RecordingContext ctx, int type, int a, int b) {
        streamStateOp(ctx, type, a, b, 0, 0);
    }

    public static void streamStateOp(RecordingContext ctx, int type, int a, int b, int c, int d) {
        final RenderFrame frame = currentDedupFrame(ctx);
        final StateDedup dedup = ctx.stateDedup;
        if (ctx.vertexStream.hasPendingUntrackedStateOps()) {
            dedup.invalidate();
        } else if (ctx.vertexStream.hasPendingMatrixOps()) {
            if (shadowStateDedupEnabled) {
                dedup.breakAdjacency();
            } else {
                dedup.invalidate();
            }
        }
        if (dedup.shouldSkip(frame, type, a, b, c, d, shadowStateDedupEnabled)) {
            return;
        }
        final int colorMaskBits = (a != 0 ? 1 : 0) | (b != 0 ? 2 : 0) | (c != 0 ? 4 : 0) | (d != 0 ? 8 : 0);
        if (shadowStateDedupEnabled) {
            switch (type) {
                case StateDedup.TYPE_ENABLE -> dedup.recordStreamEnable(frame, a);
                case StateDedup.TYPE_DISABLE -> dedup.recordStreamDisable(frame, a);
                case StateDedup.TYPE_BLEND_FUNC -> dedup.recordStreamBlendFunc(frame, a, b);
                case StateDedup.TYPE_BIND_TEXTURE -> dedup.recordStreamBindTexture(frame, b);
                case StateDedup.TYPE_STENCIL_FUNC -> dedup.recordStreamStencilFunc(frame, a, b, c);
                case StateDedup.TYPE_STENCIL_OP -> dedup.recordStreamStencilOp(frame, a, b, c);
                case StateDedup.TYPE_COLOR_MASK -> dedup.recordStreamColorMask(frame, colorMaskBits);
                case StateDedup.TYPE_ALPHA_FUNC -> dedup.recordStreamAlphaFunc(frame, a, b);
                case StateDedup.TYPE_LINE_WIDTH -> dedup.recordStreamLineWidth(frame, a);
                case StateDedup.TYPE_HINT -> dedup.recordStreamHint(frame, a, b);
                default -> dedup.invalidate();
            }
        } else {
            dedup.invalidate();
        }
        switch (type) {
            case StateDedup.TYPE_ENABLE -> ctx.vertexStream.enable(a);
            case StateDedup.TYPE_DISABLE -> ctx.vertexStream.disable(a);
            case StateDedup.TYPE_BLEND_FUNC -> ctx.vertexStream.blendFunc(a, b);
            case StateDedup.TYPE_BIND_TEXTURE -> ctx.vertexStream.bindTexture(b);
            case StateDedup.TYPE_STENCIL_FUNC -> ctx.vertexStream.stencilFunc(a, b, c);
            case StateDedup.TYPE_STENCIL_OP -> ctx.vertexStream.stencilOp(a, b, c);
            case StateDedup.TYPE_COLOR_MASK -> ctx.vertexStream.colorMask(colorMaskBits);
            case StateDedup.TYPE_ALPHA_FUNC -> ctx.vertexStream.alphaFunc(a, Float.intBitsToFloat(b));
            case StateDedup.TYPE_LINE_WIDTH -> ctx.vertexStream.lineWidth(Float.intBitsToFloat(a));
            case StateDedup.TYPE_HINT -> ctx.vertexStream.hint(a, b);
            default -> throw new IllegalArgumentException("不支持流式编码的状态类型: " + type);
        }
        if (ctx.vertexStream.length() >= deferredGlEndThresholdBytes) {
            flushVertexStream(ctx);
        }
    }

    public static void flushVertexStream(RecordingContext ctx) {
        VertexStream stream = ctx.vertexStream;
        if (stream.isEmpty()) {
            return;
        }
        if (ctx.recordingRetainedList) {
            ctx.retainedListUncacheable = true;
        }
        int length = stream.length();
        // 跨批次开放的 begin/end 段必须逐指令回放，不能走数组合并
        final boolean startsOpen = ctx.vertexStreamStartsOpen;
        final boolean endsOpen = stream.hasOpenSegment();
        ctx.vertexStreamStartsOpen = endsOpen;
        byte[] data = stream.transferBuffer();
        if (ctx.auxNative) {
            // VertexArrayBatch 是渲染线程共享单例，aux 线程必须独立逐指令回放
            try {
                runWithSharedContextLock(() -> VertexStream.replayBody(data, length, ImmediateVertexSink.INSTANCE));
            } finally {
                releaseVertexStreamBuffer(data, ctx.returnedVertexBuffers);
            }
            return;
        }
        VertexBatchCommand batch = vertexBatches.acquire();
        batch.setData(data, length, startsOpen || endsOpen, ctx.returnedVertexBuffers);
        if (ctx.sliceRecorder != null) {
            final SecondarySliceRecorder recorder = ctx.sliceRecorder;
            final RenderFrame frame = recorder.dedupFrame();
            final int seqBefore = frame.commitSeq();
            final int committedSeq = recorder.submitAndGetSeq(batch);
            ctx.stateDedup.onMainCommandSubmitted(frame, seqBefore, committedSeq);
            return;
        }
        RenderFrame frame = currentDedupFrame(ctx);
        int seqBefore = frame.commitSeq();
        int committedSeq = queue().submitAndGetSeq(batch);
        ctx.stateDedup.onMainCommandSubmitted(frame, seqBefore, committedSeq);
    }

    /** 非渲染线程先刷出顶点流并提交当前帧，保证 getter 读取此前全部命令执行后的状态。 */
    public static <T> T blockingGet(Callable<T> getter) {
        rejectBlockingInSecondarySlice();
        RenderQueue q = queue();
        if (!q.isRenderThread()) {
            if (recordingContext().auxNative) {
                return callWithSharedContextLock(getter);
            }
            flushVertexStream();
            swapFrames();
        }
        return q.get(getter);
    }

    private static <T> T callInline(Callable<T> getter) {
        try {
            return getter.call();
        } catch (Exception e) {
            throw new IllegalStateException("[SSOptimizer] aux 原生线程内联执行 GL 任务失败", e);
        }
    }

    public static void blockingWait(Runnable task) {
        rejectBlockingInSecondarySlice();
        RenderQueue q = queue();
        if (!q.isRenderThread()) {
            if (recordingContext().auxNative) {
                runWithSharedContextLock(task);
                return;
            }
            flushVertexStream();
            swapFrames();
        }
        q.wait(task);
    }

    public static <T> T blockingGetResource(Callable<T> getter) {
        rejectBlockingInSecondarySlice();
        RenderQueue q = queue();
        if (!q.isRenderThread()) {
            if (recordingContext().auxNative) {
                return callWithSharedContextLock(getter);
            }
            flushVertexStream();
            swapFrames();
        }
        return q.getUncounted(getter);
    }

    public static void blockingWaitResource(Runnable task) {
        rejectBlockingInSecondarySlice();
        RenderQueue q = queue();
        if (!q.isRenderThread()) {
            if (recordingContext().auxNative) {
                runWithSharedContextLock(task);
                return;
            }
            flushVertexStream();
            swapFrames();
        }
        q.waitUncounted(task);
    }

    /** fence 等待前提交当前帧；实际等待由调用线程执行，避免渲染线程自旋造成跨帧死锁。 */
    public static void flushForFenceWait() {
        rejectBlockingInSecondarySlice();
        RenderQueue q = queue();
        if (!q.isRenderThread()) {
            if (recordingContext().auxNative) {
                return;
            }
            flushVertexStream();
            swapFrames();
        }
    }

    /** stash 空时由渲染线程批量生成，id 唯一性由真实 glGenBuffers 保证。 */
    public static int acquireBufferId() {
        rejectBlockingInSecondarySlice();
        if (recordingContext().auxNative) {
            return callWithSharedContextLock(org.lwjgl.opengl.GL15::glGenBuffers);
        }
        Integer stashed = bufferIdStash.poll();
        if (stashed != null) {
            bufferIdStashCount.decrementAndGet();
            return stashed;
        }
        int[] generated = blockingGetResource(() -> {
            // 驱动按平台字节序写入 id，直接缓冲必须使用 nativeOrder
            final IntBuffer ids = acquireScratchIntBuffer(BUFFER_ID_SCRATCH, BUFFER_ID_STASH_BATCH);
            org.lwjgl.opengl.GL15.glGenBuffers(ids);
            final int[] batch = new int[BUFFER_ID_STASH_BATCH];
            ids.get(0, batch, 0, BUFFER_ID_STASH_BATCH);
            validateGeneratedBufferIds(batch, org.lwjgl.opengl.GL11::glGetError);
            return batch;
        });
        for (int i = 1; i < generated.length; i++) {
            bufferIdStash.add(generated[i]);
            bufferIdStashCount.incrementAndGet();
        }
        return generated[0];
    }

    public static void refillBufferIdStashIfLow() {
        if (bufferIdStashCount.get() >= BUFFER_ID_STASH_LOW_WATER) {
            return;
        }
        final int[] generated = new int[BUFFER_ID_STASH_BATCH];
        final IntBuffer ids = acquireScratchIntBuffer(BUFFER_ID_SCRATCH, BUFFER_ID_STASH_BATCH);
        org.lwjgl.opengl.GL15.glGenBuffers(ids);
        ids.get(0, generated, 0, BUFFER_ID_STASH_BATCH);
        validateGeneratedBufferIds(generated, org.lwjgl.opengl.GL11::glGetError);
        for (int id : generated) {
            bufferIdStash.add(id);
            bufferIdStashCount.incrementAndGet();
        }
    }

    /** LWJGL2 不因 GL 错误自动抛异常，必须拒绝分发驱动生成的无效 id。 */
    public static void validateGeneratedBufferIds(int[] batch, IntSupplier glErrorSupplier) {
        validateGeneratedGlIds(batch, "glGenBuffers", glErrorSupplier);
    }

    /** stash 空时由渲染线程批量生成纹理名，避免每张贴图逐次跨线程同步等待驱动返回。 */
    public static int acquireTextureId() {
        rejectBlockingInSecondarySlice();
        if (recordingContext().auxNative) {
            return callWithSharedContextLock(org.lwjgl.opengl.GL11::glGenTextures);
        }
        final ConcurrentLinkedQueue<Integer> stash = textureIdStash;
        final AtomicInteger stashCount = textureIdStashCount;
        final Integer stashed = stash.poll();
        if (stashed != null) {
            if (stashCount.decrementAndGet() < TEXTURE_ID_STASH_LOW_WATER) {
                scheduleAsyncTextureIdRefill();
            }
            return stashed;
        }
        final int[] generated = generateTextureIdBatchBlocking(TEXTURE_ID_STASH_BATCH);
        for (int i = 1; i < generated.length; i++) {
            stash.add(generated[i]);
            stashCount.incrementAndGet();
        }
        return generated[0];
    }

    /** 绝对写入 textures[base .. base + count)，保持 LWJGL2 不推进 position 的语义。 */
    public static void acquireTextureIds(IntBuffer textures, int base, int count) {
        rejectBlockingInSecondarySlice();
        if (count <= 0) {
            return;
        }
        if (recordingContext().auxNative) {
            runWithSharedContextLock(() -> {
                org.lwjgl.opengl.GL11.glGenTextures(textures);
                validateGeneratedGlIds(textures, base, count, "glGenTextures", org.lwjgl.opengl.GL11::glGetError);
            });
            return;
        }
        if (count > TEXTURE_ID_STASH_BATCH) {
            blockingWaitResource(() -> {
                org.lwjgl.opengl.GL11.glGenTextures(textures);
                validateGeneratedGlIds(textures, base, count, "glGenTextures", org.lwjgl.opengl.GL11::glGetError);
            });
            return;
        }
        final ConcurrentLinkedQueue<Integer> stash = textureIdStash;
        final AtomicInteger stashCount = textureIdStashCount;
        int filled = 0;
        while (filled < count) {
            final Integer stashed = stash.poll();
            if (stashed == null) {
                break;
            }
            stashCount.decrementAndGet();
            textures.put(base + filled, stashed);
            filled++;
        }
        if (filled >= count) {
            if (stashCount.get() < TEXTURE_ID_STASH_LOW_WATER) {
                scheduleAsyncTextureIdRefill();
            }
            return;
        }
        final int[] generated = generateTextureIdBatchBlocking(TEXTURE_ID_STASH_BATCH);
        int idx = 0;
        while (filled < count && idx < generated.length) {
            textures.put(base + filled, generated[idx]);
            filled++;
            idx++;
        }
        for (int i = idx; i < generated.length; i++) {
            stash.add(generated[i]);
            stashCount.incrementAndGet();
        }
        if (stashCount.get() < TEXTURE_ID_STASH_LOW_WATER) {
            scheduleAsyncTextureIdRefill();
        }
    }

    private static void scheduleAsyncTextureIdRefill() {
        final RenderQueue q = queue;
        if (q == null || q.isRenderThread()) {
            return;
        }
        final AtomicBoolean flag = textureIdRefillQueued;
        if (flag.compareAndSet(false, true)) {
            try {
                enqueue(() -> {
                    try {
                        refillTextureIdStashIfLow();
                    } finally {
                        flag.set(false);
                    }
                });
            } catch (RuntimeException | Error e) {
                flag.set(false);
                throw e;
            }
        }
    }

    public static void refillTextureIdStashIfLow() {
        final ConcurrentLinkedQueue<Integer> stash = textureIdStash;
        final AtomicInteger stashCount = textureIdStashCount;
        if (stashCount.get() >= TEXTURE_ID_STASH_LOW_WATER) {
            return;
        }
        final int[] generated = new int[TEXTURE_ID_STASH_BATCH];
        final IntBuffer ids = acquireScratchIntBuffer(TEXTURE_ID_SCRATCH, TEXTURE_ID_STASH_BATCH);
        org.lwjgl.opengl.GL11.glGenTextures(ids);
        ids.get(0, generated, 0, TEXTURE_ID_STASH_BATCH);
        validateGeneratedGlIds(generated, "glGenTextures", org.lwjgl.opengl.GL11::glGetError);
        for (int id : generated) {
            stash.add(id);
            stashCount.incrementAndGet();
        }
    }

    private static int[] generateTextureIdBatchBlocking(int batchSize) {
        return blockingGetResource(() -> {
            final IntBuffer ids = acquireScratchIntBuffer(TEXTURE_ID_SCRATCH, batchSize);
            org.lwjgl.opengl.GL11.glGenTextures(ids);
            final int[] batch = new int[batchSize];
            ids.get(0, batch, 0, batchSize);
            validateGeneratedGlIds(batch, "glGenTextures", org.lwjgl.opengl.GL11::glGetError);
            return batch;
        });
    }

    private static IntBuffer acquireScratchIntBuffer(final ThreadLocal<IntBuffer> holder, final int count) {
        IntBuffer buf = holder.get();
        if (buf.capacity() < count) {
            buf = ByteBuffer.allocateDirect(count * Integer.BYTES)
                    .order(ByteOrder.nativeOrder()).asIntBuffer();
            holder.set(buf);
        }
        buf.clear().limit(count);
        return buf;
    }

    private static void validateGeneratedGlIds(IntBuffer ids, int base, int count,
                                               String glCallName, IntSupplier glErrorSupplier) {
        int invalidCount = 0;
        int firstInvalidIndex = -1;
        for (int i = 0; i < count; i++) {
            if (ids.get(base + i) >= 1) {
                continue;
            }
            if (firstInvalidIndex < 0) {
                firstInvalidIndex = i;
            }
            invalidCount++;
        }
        if (invalidCount == 0) {
            return;
        }
        throw new IllegalStateException(String.format(
                "[SSOptimizer] 真实 %s 批发出 %d/%d 个无效 id（首个下标 %d，glGetError=0x%08X）。"
                        + "GL 上下文疑似异常（驱动故障或上下文丢失），拒绝分发死 id。",
                glCallName, invalidCount, count, firstInvalidIndex, glErrorSupplier.getAsInt()));
    }

    private static void validateGeneratedGlIds(int[] batch, String glCallName, IntSupplier glErrorSupplier) {
        int invalidCount = 0;
        int firstInvalidIndex = -1;
        for (int i = 0; i < batch.length; i++) {
            if (batch[i] >= 1) {
                continue;
            }
            if (firstInvalidIndex < 0) {
                firstInvalidIndex = i;
            }
            invalidCount++;
        }
        if (invalidCount == 0) {
            return;
        }
        throw new IllegalStateException(String.format(
                "[SSOptimizer] 真实 %s 批发出 %d/%d 个无效 id（首个下标 %d，glGetError=0x%08X）。"
                        + "GL 上下文疑似异常（驱动故障或上下文丢失），拒绝分发死 id。",
                glCallName, invalidCount, batch.length, firstInvalidIndex, glErrorSupplier.getAsInt()));
    }

    public interface ThrowingTask {
        public void run() throws LWJGLException;
    }

    public interface ThrowingGetter<T> {
        public T get() throws LWJGLException;
    }

    public static void blockingWaitLwjgl(ThrowingTask task) throws LWJGLException {
        LWJGLException[] failure = new LWJGLException[1];
        blockingWait(() -> {
            try {
                task.run();
            } catch (LWJGLException e) {
                failure[0] = e;
            }
        });
        if (failure[0] != null) {
            throw failure[0];
        }
    }

    public static <T> T blockingGetLwjgl(ThrowingGetter<T> getter) throws LWJGLException {
        LWJGLException[] failure = new LWJGLException[1];
        T result = blockingGet(() -> {
            try {
                return getter.get();
            } catch (LWJGLException e) {
                failure[0] = e;
                return null;
            }
        });
        if (failure[0] != null) {
            throw failure[0];
        }
        return result;
    }

    public static ClientPointerState pointerState() {
        return recordingContext().pointerState;
    }

    public static int framebufferBinding() {
        return recordingContext().simulatedState.drawFramebufferBinding();
    }

    public static SimulatedGlState simulatedState() {
        return recordingContext().simulatedState;
    }

    /**
     * aux 纪元变化时通过一次阻塞屏障回读完整状态，每个提交段至多再同步一次。
     * 主录制线程的仿真状态不包含 aux 队列提交。
     */
    public static void resyncSimulatedStateIfAuxDirty() {
        final RecordingContext ctx = recordingContext();
        if (ctx.auxResyncSeq == frameSubmitSeq) {
            return;
        }
        final long epoch = RenderQueueImpl.auxSubmissionEpoch();
        if (ctx.auxStateEpoch == epoch) {
            return;
        }
        final GlStateSnapshot snapshot = blockingGetResource(stateSnapshotSource::get);
        ctx.simulatedState.adoptSnapshot(snapshot);
        ctx.auxStateEpoch = RenderQueueImpl.auxSubmissionEpoch();
        ctx.auxResyncSeq = frameSubmitSeq;
        if (!auxResyncLogged) {
            auxResyncLogged = true;
            LOGGER.debug("[SSOptimizer] 检测到其他线程提交 GL 命令，主线程每帧最多重新读取一次 GL 状态");
        }
    }

    public static void stateSnapshotSourceForTesting(final java.util.function.Supplier<GlStateSnapshot> source) {
        stateSnapshotSource = source;
    }

    public static RealSyncOps syncOps() {
        return syncOps;
    }

    public static void syncOpsForTesting(final RealSyncOps ops) {
        syncOps = ops;
    }

    public static Object mainGlContextToken() {
        return mainGlContextToken;
    }

    public static GlDriverProfile driverProfile() {
        return driverProfile;
    }

    public static void runWithSharedContextLock(final Runnable action) {
        final ReentrantLock lock = sharedContextLock;
        if (lock == null) {
            action.run();
            return;
        }
        lock.lock();
        try {
            action.run();
        } finally {
            lock.unlock();
        }
    }

    public static <T> T callWithSharedContextLock(final Callable<T> action) {
        final ReentrantLock lock = sharedContextLock;
        if (lock == null) {
            return callInline(action);
        }
        lock.lock();
        try {
            return callInline(action);
        } finally {
            lock.unlock();
        }
    }

    public static void runWithSharedContextLockLwjgl(final ThrowingTask action) throws LWJGLException {
        final ReentrantLock lock = sharedContextLock;
        if (lock == null) {
            action.run();
            return;
        }
        lock.lock();
        try {
            action.run();
        } finally {
            lock.unlock();
        }
    }

    private static void applySharedContextLock(final ReentrantLock lock) {
        sharedContextLock = lock;
        final RenderQueue current = queue;
        if (current instanceof RenderQueueImpl impl) {
            impl.setExecutionLock(lock);
        }
    }

    private static void resetMainGlContext() {
        UniformLookup.clear();
        displayListCompileDepth = 0;
        mainGlContextToken = new Object();
        driverProfile = GlDriverProfile.UNKNOWN;
        applySharedContextLock(null);
    }

    /** 仅在渲染线程真实 GL 上下文就绪后调用，探测当前驱动档案并记录日志。 */
    public static void probeDriverProfileOnRenderThread() {
        final String osName = System.getProperty("os.name", "");
        final String vendor = org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_VENDOR);
        final String renderer = org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_RENDERER);
        final String version = org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_VERSION);
        final GlDriverProfile detected = GlDriverProfile.detect(osName, vendor, renderer, version);
        driverProfile = detected;
        applySharedContextLock(detected.requireSharedContextLock() ? new ReentrantLock() : null);
        if (detected.isWindowsIntel()) {
            LOGGER.info("[SSOptimizer] 渲染线程 OpenGL 驱动 (" + detected.summary()
                    + ")：已启用 Windows Intel 核显/独显兼容保护（共享上下文互斥 + 非 Sprite 图元直出"
                    + " + Sprite VBO/非持久缓冲 + " + detected.maxSafeAtlasTextureSize() + " 图集上限）");
        } else {
            LOGGER.info("[SSOptimizer] 渲染线程 OpenGL 驱动 (" + detected.summary() + ")");
        }
    }

    /** 真实主上下文创建成功后调用；窗口显示模式通知不调用此方法。 */
    public static void onRenderThreadGlContextReady() {
        resetMainGlContext();
        if (!NativeRuntime.ensureQueueGlReady()) {
            LOGGER.warn("[SSOptimizer] 渲染线程 glad 未就绪，sync ops 保持 LWJGL 路径");
            return;
        }
        EXECUTION_STATE.configureStackLimits(
                org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_MAX_TEXTURE_STACK_DEPTH),
                org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_MAX_ATTRIB_STACK_DEPTH));
        if (!NativeSyncOpsImpl.isSupported()) {
            LOGGER.warn("[SSOptimizer] 渲染线程驱动缺少 sync/memoryBarrier 函数指针，sync ops 保持 LWJGL 路径");
            return;
        }
        if (syncOps != NativeSyncOpsImpl.INSTANCE) {
            syncOps = NativeSyncOpsImpl.INSTANCE;
            LOGGER.debug("[SSOptimizer] 渲染线程 glad 就绪：sync ops 切换 native 直调");
        }
    }

    /**
     * 上下文重建后复位状态仿真、清空旧上下文的 id stash、重置渲染线程执行态与 FlareDevice，再通知全部监听器。
     * 调用方须先通过阻塞屏障（如 {@code Display.create} / {@code changeWindow} 中的 {@code blockingWaitLwjgl}）
     * 排干渲染队列，保证渲染线程处于空闲无并发访问状态；随后下一帧队列提交建立内存可见性。
     */
    public static void onContextRecreated() {
        simulatedState().onContextRecreated();
        final RecordingContext ctx = recordingContext();
        ctx.stateDedup.invalidate();
        ctx.auxStateEpoch = RenderQueueImpl.auxSubmissionEpoch();
        bufferIdStash = new ConcurrentLinkedQueue<>();
        bufferIdStashCount = new AtomicInteger();
        textureIdStash = new ConcurrentLinkedQueue<>();
        textureIdStashCount = new AtomicInteger();
        textureIdRefillQueued = new AtomicBoolean();
        EXECUTION_STATE.onContextRecreated();
        FLARE_HOST.onContextRecreated();
        VertexBatchCommand.onContextRecreated();
        GluSphereMeshCache.onContextRecreated();
        RetainedListManager.reset();
        // 单个监听器失败不得阻止其他资源持有者清理旧上下文状态
        for (final Runnable listener : CONTEXT_RECREATED_LISTENERS) {
            try {
                listener.run();
            } catch (Throwable t) {
                LOGGER.warn("[SSOptimizer] GL 上下文重建监听器执行失败，继续通知其余监听器", t);
            }
        }
    }

    public static void registerContextRecreatedListener(final Runnable listener) {
        CONTEXT_RECREATED_LISTENERS.add(listener);
    }

    public static RenderQueue installedQueue() {
        return queue;
    }

    /** aux 线程簿记不含主线程状态流，只有主录制线程可直接读取仿真 getter。 */
    public static boolean isMainRecordingThread() {
        return RenderQueueImpl.isMainThread();
    }

    public static int executedArrayBufferBinding() {
        return executedArrayBufferBinding;
    }

    public static RenderExecutionState executionState() {
        return EXECUTION_STATE;
    }

    public static FlareGlHost flareHost() {
        return FLARE_HOST;
    }

    public static FlareDevice flareDevice() {
        return FLARE_HOST.publicDevice();
    }

    public static void onExecutedUseProgram(final int program) { if (isBookkeepingThread()) EXECUTION_STATE.onUseProgram(program); }
    public static void onExecutedBindProgramPipeline(final int pipeline) { if (isBookkeepingThread()) EXECUTION_STATE.onBindProgramPipeline(pipeline); }
    public static void onExecutedActiveTexture(final int textureUnit) { if (isBookkeepingThread()) EXECUTION_STATE.onActiveTexture(textureUnit); }
    public static void onExecutedMatrixMode(final int mode) { if (isBookkeepingThread()) EXECUTION_STATE.onMatrixMode(mode); }
    public static void onExecutedMatrixLoadIdentity() { if (isBookkeepingThread()) EXECUTION_STATE.onMatrixLoadIdentity(); }
    public static void onExecutedMatrixModified() { if (isBookkeepingThread()) EXECUTION_STATE.onMatrixModified(); }
    public static void onExecutedPushMatrix() { if (isBookkeepingThread()) EXECUTION_STATE.onPushMatrix(); }
    public static void onExecutedPopMatrix() { if (isBookkeepingThread()) EXECUTION_STATE.onPopMatrix(); }
    public static void onExecutedEnable(final int cap) { if (isBookkeepingThread()) EXECUTION_STATE.onEnable(cap); }
    public static void onExecutedDisable(final int cap) { if (isBookkeepingThread()) EXECUTION_STATE.onDisable(cap); }
    public static void onExecutedCapUnknown(final int cap) { if (isBookkeepingThread()) EXECUTION_STATE.onCapUnknown(cap); }
    public static void onExecutedBlendFunc(final int sfactor, final int dfactor) { if (isBookkeepingThread()) EXECUTION_STATE.onBlendFunc(sfactor, dfactor); }
    public static void onExecutedBlendFuncSeparate(final int srcRgb, final int dstRgb, final int srcAlpha, final int dstAlpha) { if (isBookkeepingThread()) EXECUTION_STATE.onBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha); }
    public static void onExecutedBlendFuncUnknown() { if (isBookkeepingThread()) EXECUTION_STATE.onBlendFuncUnknown(); }
    public static void onExecutedBlendEquation(final int mode) { if (isBookkeepingThread()) EXECUTION_STATE.onBlendEquation(mode); }
    public static void onExecutedBlendEquationSeparate(final int modeRgb, final int modeAlpha) { if (isBookkeepingThread()) EXECUTION_STATE.onBlendEquationSeparate(modeRgb, modeAlpha); }
    public static void onExecutedBlendEquationUnknown() { if (isBookkeepingThread()) EXECUTION_STATE.onBlendEquationUnknown(); }
    public static void onExecutedColorMask(final boolean red, final boolean green, final boolean blue, final boolean alpha) { if (isBookkeepingThread()) EXECUTION_STATE.onColorMask(red, green, blue, alpha); }
    public static void onExecutedColorMaskUnknown() { if (isBookkeepingThread()) EXECUTION_STATE.onColorMaskUnknown(); }
    public static void onExecutedAlphaFunc(final int func, final float ref) { if (isBookkeepingThread()) EXECUTION_STATE.onAlphaFunc(func, ref); }
    public static void onExecutedTexEnv(final int target, final int pname, final int param) { if (isBookkeepingThread()) EXECUTION_STATE.onTexEnv(target, pname, param); }
    public static void onExecutedTexEnvBuffer(final int target, final int pname) { if (isBookkeepingThread()) EXECUTION_STATE.onTexEnvBuffer(target, pname); }
    public static void onExecutedBindVertexArray(final int vao) { if (isBookkeepingThread()) EXECUTION_STATE.onBindVertexArray(vao); }
    public static void onExecutedDeleteVertexArray(final int vao) { if (isBookkeepingThread()) EXECUTION_STATE.onDeleteVertexArray(vao); }
    public static void onExecutedBindElementArrayBuffer(final int buffer) { if (isBookkeepingThread()) EXECUTION_STATE.onBindElementArrayBuffer(buffer); }
    public static void onExecutedBindGenericBuffer(final int target, final int buffer) { if (isBookkeepingThread()) EXECUTION_STATE.onBindGenericBuffer(target, buffer); }
    public static void onExecutedDeleteBuffer(final int buffer) { if (isBookkeepingThread()) EXECUTION_STATE.onDeleteBuffer(buffer); }
    public static void onExecutedBindFramebuffer(final int target, final int framebuffer) { if (isBookkeepingThread()) EXECUTION_STATE.onBindFramebuffer(target, framebuffer); }
    public static void onExecutedDeleteFramebuffer(final int framebuffer) { if (isBookkeepingThread()) EXECUTION_STATE.onDeleteFramebuffer(framebuffer); }
    public static void onExecutedBindTexture(final int target, final int texture) { if (isBookkeepingThread()) EXECUTION_STATE.onBindTexture(target, texture); }
    public static void onExecutedCreateTexture(final int target, final int texture) { if (isBookkeepingThread()) EXECUTION_STATE.onCreateTexture(target, texture); }
    public static void onExecutedBindTextureUnit(final int unit, final int texture) { if (isBookkeepingThread()) EXECUTION_STATE.onBindTextureUnit(unit, texture); }
    public static void onExecutedBindTextures(final int first, final int count, final IntBuffer textures) { if (isBookkeepingThread()) EXECUTION_STATE.onBindTextures(first, count, textures); }
    public static void onExecutedDeleteTexture(final int texture) { if (isBookkeepingThread()) EXECUTION_STATE.onDeleteTexture(texture); }
    public static void onExecutedPushAttrib(final int mask) { if (isBookkeepingThread()) EXECUTION_STATE.onPushAttrib(mask); }
    public static void onExecutedPopAttrib() { if (isBookkeepingThread()) EXECUTION_STATE.onPopAttrib(); }
    public static void onExecutedNewList(final int list, final int mode) { if (isBookkeepingThread()) EXECUTION_STATE.onNewList(list, mode); }
    public static void onExecutedEndList() { if (isBookkeepingThread()) EXECUTION_STATE.onEndList(); }
    public static void onExecutedDeleteLists(final int list, final int range) { if (isBookkeepingThread()) EXECUTION_STATE.onDeleteLists(list, range); }
    public static void onExecutedListBase(final int base) { if (isBookkeepingThread()) EXECUTION_STATE.onListBase(base); }
    public static void onExecutedCallList(final int list) { if (isBookkeepingThread()) EXECUTION_STATE.onCallList(list); }
    public static void onExecutedCallLists(final ByteBuffer lists) { if (isBookkeepingThread()) EXECUTION_STATE.onCallLists(lists); }
    public static void onExecutedCallLists(final ShortBuffer lists) { if (isBookkeepingThread()) EXECUTION_STATE.onCallLists(lists); }
    public static void onExecutedCallLists(final IntBuffer lists) { if (isBookkeepingThread()) EXECUTION_STATE.onCallLists(lists); }
    public static void onExecutedUnknownExternalState() { if (isBookkeepingThread()) EXECUTION_STATE.onUnknownExternalState(); }

    /** 渲染线程 bind 命令更新绑定并记录溯源；净效果为零的恢复性绑定不得调用此方法。 */
    public static void executedArrayBufferBinding(int buffer, String origin, String recordThread) {
        if (!isBookkeepingThread()) {
            return;
        }
        executedArrayBufferBinding = buffer;
        FLARE_HOST.stateTracker().onLegacyBindBuffer(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER, buffer);
        final long seq = BIND_TRACE_SEQ.incrementAndGet();
        final BindTraceEvent event = BIND_TRACE[(int) (seq & BIND_TRACE_MASK)];
        event.seq = seq;
        event.buffer = buffer;
        event.origin = origin;
        event.recordThread = recordThread;
    }

    /** 栈满时与真实 GL 一样保持簿记不变。 */
    public static void onExecutedPushClientAttrib(int mask) {
        if (!isBookkeepingThread() || clientAttribDepth >= CLIENT_ATTRIB_STACK_MAX) {
            return;
        }
        clientAttribMasks[clientAttribDepth] = mask;
        clientAttribArrayBuffer[clientAttribDepth] = executedArrayBufferBinding;
        clientAttribDepth++;
    }

    /** 栈下溢时与真实 GL 一样保持簿记不变。 */
    public static void onExecutedPopClientAttrib(String recordThread) {
        if (!isBookkeepingThread() || clientAttribDepth <= 0) {
            return;
        }
        final int mask = clientAttribMasks[--clientAttribDepth];
        if ((mask & org.lwjgl.opengl.GL11.GL_CLIENT_VERTEX_ARRAY_BIT) != 0) {
            executedArrayBufferBinding(clientAttribArrayBuffer[clientAttribDepth],
                    "GL11.glPopClientAttrib", recordThread);
        }
    }

    /**
     * 帧失败后回读真实绑定；不一致时输出溯源日志并校准簿记，避免后续 pointer 重放持续误判。
     *
     * @return 是否发生了簿记失真
     */
    public static boolean reconcileArrayBufferBindingAfterFailure() {
        final int real = arrayBufferBindingProbe.getAsInt();
        final int booked = executedArrayBufferBinding;
        if (real == booked) {
            return false;
        }
        executedArrayBufferBinding = real;
        FLARE_HOST.stateTracker().onLegacyBindBuffer(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER, real);
        final StringBuilder dump = new StringBuilder(512);
        dump.append("[SSOptimizer] GL_ARRAY_BUFFER 簿记失真：簿记=").append(booked)
                .append(" 真实=").append(real)
                .append("（已校准簿记=真实值，防止后续帧级联失败）。最近绑定事件（新→旧）：");
        int emitted = 0;
        for (long seq = BIND_TRACE_SEQ.get(); seq >= 1 && emitted < 16; seq--, emitted++) {
            final BindTraceEvent event = BIND_TRACE[(int) (seq & BIND_TRACE_MASK)];
            if (event.seq != seq) {
                break; // 槽位被回绕覆写或从未写入
            }
            dump.append("\n  #").append(event.seq)
                    .append(" buffer=").append(event.buffer)
                    .append(" via=").append(event.origin)
                    .append(" recordedBy=").append(event.recordThread);
        }
        if (emitted == 0) {
            dump.append("（空）");
        }
        dump.append("\n  若事件环无法解释真实值 ").append(real)
                .append("，失真来源在 bridge 之外（native 直调 / 渲染线程直调 LWJGL），请携日志上报。");
        LOGGER.error(dump.toString());
        return true;
    }

    public static void arrayBufferBindingProbeForTesting(final java.util.function.IntSupplier probe) {
        arrayBufferBindingProbe = probe;
    }

    public static String latestBindTraceForTesting() {
        final long seq = BIND_TRACE_SEQ.get();
        if (seq == 0) {
            return null;
        }
        final BindTraceEvent event = BIND_TRACE[(int) (seq & BIND_TRACE_MASK)];
        if (event.seq != seq) {
            return null;
        }
        return event.seq + "|" + event.buffer + "|" + event.origin + "|" + event.recordThread;
    }

    public static void onDisplayListCompileStart() {
        displayListCompileDepth++;
    }

    public static void onDisplayListCompileEnd() {
        if (displayListCompileDepth <= 0) {
            if (displayListCompileDepth < 0) {
                LOGGER.warn("[SSOptimizer] 显示列表编译深度为负（" + displayListCompileDepth + "），已重置为 0");
            }
            displayListCompileDepth = 0;
            return;
        }
        displayListCompileDepth--;
    }

    public static boolean isCompilingDisplayList() {
        return displayListCompileDepth > 0;
    }

    public static BufferSnapshotPool pool() {
        return pool;
    }

    public static DrawCommand acquireDrawCommand() {
        return drawCommands.acquire();
    }

    public static void releaseDrawCommand(DrawCommand command) {
        drawCommands.release(command);
    }

    public static PointerSnapshotGroup acquireSnapshotGroup() {
        return snapshotGroups.acquire();
    }

    public static void releaseSnapshotGroup(PointerSnapshotGroup group) {
        snapshotGroups.release(group);
    }

    public static void releaseVertexBatch(VertexBatchCommand batch) {
        vertexBatches.release(batch);
    }

    public static byte[] acquireVertexStreamBuffer(int minCapacity,
                                            org.jctools.queues.SpscArrayQueue<byte[]> inbox) {
        return vertexStreamBuffers.acquire(minCapacity, inbox);
    }

    public static VertexStreamBufferPool vertexStreamBufferPool() {
        return vertexStreamBuffers;
    }

    /** inbox 中的缓冲仍计入已借出数量，只有归还到全局池时才递减 inFlight。 */
    public static void releaseVertexStreamBuffer(byte[] data,
                                          org.jctools.queues.SpscArrayQueue<byte[]> returnTo) {
        if (returnTo == null || !returnTo.offer(data)) {
            vertexStreamBuffers.release(data);
        }
    }

    public static void resetPoolForTesting() {
        pool = new BufferSnapshotPool();
    }

    public static BufferSnapshotPool snapshotPool() {
        return pool;
    }

    public static void releaseSnapshot(ByteBuffer snapshot) {
        pool.release(snapshot);
    }

    public interface SnapshotCommand {
        public void execute(ByteBuffer snapshot);
    }

    /** 录制时深拷贝源 buffer，命令执行结束后无论成败都归还快照。 */
    public static void enqueueSnapshot(ByteBuffer src, SnapshotCommand command) {
        enqueueSnapshotCommand(pool.snapshot(src), command);
    }

    public static void enqueueSnapshot(DoubleBuffer src, SnapshotCommand command) {
        enqueueSnapshotCommand(pool.snapshot(src), command);
    }

    public static void enqueueSnapshot(FloatBuffer src, SnapshotCommand command) {
        enqueueSnapshotCommand(pool.snapshot(src), command);
    }

    public static void enqueueSnapshot(IntBuffer src, SnapshotCommand command) {
        enqueueSnapshotCommand(pool.snapshot(src), command);
    }

    public static void enqueueSnapshot(LongBuffer src, SnapshotCommand command) {
        enqueueSnapshotCommand(pool.snapshot(src), command);
    }

    public static void enqueueSnapshot(ShortBuffer src, SnapshotCommand command) {
        enqueueSnapshotCommand(pool.snapshot(src), command);
    }

    private static void enqueueSnapshotCommand(ByteBuffer snapshot, SnapshotCommand command) {
        enqueue(new SnapshotGlCommand(snapshot, command));
    }

    private static final class SnapshotGlCommand implements DiscardableGlCommand {
        private ByteBuffer snapshot;
        private final SnapshotCommand command;

        private SnapshotGlCommand(final ByteBuffer snapshot, final SnapshotCommand command) {
            this.snapshot = snapshot;
            this.command = command;
        }

        @Override
        public void execute() {
            final ByteBuffer buf = this.snapshot;
            this.snapshot = null;
            if (buf == null) {
                return;
            }
            try {
                command.execute(buf);
            } finally {
                pool.release(buf);
            }
        }

        @Override
        public void discard() {
            final ByteBuffer buf = this.snapshot;
            this.snapshot = null;
            if (buf != null) {
                pool.release(buf);
            }
        }
    }
}
