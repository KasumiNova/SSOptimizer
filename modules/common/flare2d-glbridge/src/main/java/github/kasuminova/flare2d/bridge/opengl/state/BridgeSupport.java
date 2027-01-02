package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.bridge.opengl.batch.ClientPointerState;
import github.kasuminova.flare2d.bridge.opengl.batch.DrawCommand;
import github.kasuminova.flare2d.bridge.opengl.batch.ImmediateVertexSink;
import github.kasuminova.flare2d.bridge.opengl.batch.LegacyFixedFunctionDraw;
import github.kasuminova.flare2d.bridge.opengl.batch.PointerSnapshotGroup;
import github.kasuminova.flare2d.bridge.opengl.batch.VertexBatchCommand;
import github.kasuminova.flare2d.bridge.opengl.batch.VertexStream;
import github.kasuminova.flare2d.bridge.opengl.batch.VertexStreamBufferPool;
import github.kasuminova.flare2d.bridge.opengl.draw.GluSphereMeshCache;
import github.kasuminova.flare2d.bridge.opengl.memory.NativeSyncOpsImpl;
import github.kasuminova.flare2d.bridge.opengl.memory.RealSyncOps;
import github.kasuminova.flare2d.bridge.opengl.memory.RealSyncOpsImpl;
import github.kasuminova.flare2d.bridge.opengl.mirror.Display;
import github.kasuminova.flare2d.bridge.opengl.mirror.GL11;
import github.kasuminova.flare2d.bridge.opengl.mirror.GL14;
import github.kasuminova.flare2d.bridge.opengl.queue.DiscardableGlCommand;
import github.kasuminova.flare2d.bridge.opengl.queue.GlCommand;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderFrame;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderQueue;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderQueueImpl;
import github.kasuminova.flare2d.bridge.opengl.runtime.GlBridgeNativeRuntime;
import github.kasuminova.flare2d.bridge.opengl.runtime.GlBridgeRuntime;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.parallel.CommandEncoderPool;
import github.kasuminova.flare2d.state.BlendEquation;
import github.kasuminova.flare2d.state.BlendFactor;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.util.buffer.BufferSnapshotPool;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferLease;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import org.apache.log4j.Logger;
import org.jctools.queues.SpscArrayQueue;
import org.jspecify.annotations.Nullable;
import org.lwjgl.LWJGLException;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.ShortBuffer;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * OpenGL 桥接入口共享的队列、录制上下文、阻塞通道与快照池。录制侧状态按生产者线程隔离，
 * 真实 GL 调用在渲染线程执行；aux 原生线程直接操作其共享上下文。
 */
public final class BridgeSupport {

    private static final Logger LOGGER = Logger.getLogger(BridgeSupport.class);

    private static final int MAX_LEAKED_PRIMITIVE_WARN_LOGS = 8;

    private static final AtomicInteger LEAKED_PRIMITIVE_WARN_COUNT = new AtomicInteger();

    public static volatile boolean stateDedupEnabled = true;

    public static volatile boolean shadowStateDedupEnabled = true;

    public static volatile boolean deferredGlEndEnabled = true;

    public static volatile boolean streamMatrixOpsEnabled = true;

    public static volatile boolean streamStateOpsEnabled = true;

    public static volatile int deferredGlEndThresholdBytes = 1 << 20;

    private static volatile BufferSnapshotPool pool = new BufferSnapshotPool();

    private static volatile CommandPool<DrawCommand>          drawCommands   = new CommandPool<>(DrawCommand::new);
    private static volatile CommandPool<VertexBatchCommand>   vertexBatches  = new CommandPool<>(VertexBatchCommand::new);
    private static volatile CommandPool<PointerSnapshotGroup> snapshotGroups = new CommandPool<>(PointerSnapshotGroup::new);

    private static volatile VertexStreamBufferPool vertexStreamBuffers = new VertexStreamBufferPool();
    private static final CommandEncoderPool        SERIAL_CAPTURE_POOL = new CommandEncoderPool(512, 64, 0, 0);

    private static final ThreadLocal<RecordingContext> RECORDING_CONTEXT = ThreadLocal.withInitial(RecordingContext::new);

    /**
     * 仅主录制线程在帧边界写入，其他线程仅在 owner 匹配时读取。
     */
    private static volatile @Nullable RecordingContext mainRecordingContext;

    public static final int  BUFFER_ID_STASH_BATCH      = 512;
    public static final int  BUFFER_ID_STASH_LOW_WATER  = 256;
    public static final int  TEXTURE_ID_STASH_BATCH     = 1024;
    public static final int  TEXTURE_ID_STASH_LOW_WATER = 512;
    private static final int VAO_ID_STASH_BATCH         = 64;
    private static final int VAO_ID_STASH_LOW_WATER     = 32;
    private static final int FBO_ID_STASH_BATCH         = 32;
    private static final int FBO_ID_STASH_LOW_WATER     = 16;
    private static final int RBO_ID_STASH_BATCH         = 32;
    private static final int RBO_ID_STASH_LOW_WATER     = 16;
    private static final int SAMPLER_ID_STASH_BATCH     = 32;
    private static final int SAMPLER_ID_STASH_LOW_WATER = 16;

    private static final GlIdStash BUFFER_ID_STASH  = new GlIdStash(
            "glGenBuffers", BUFFER_ID_STASH_BATCH, BUFFER_ID_STASH_LOW_WATER, false,
            org.lwjgl.opengl.GL15::glGenBuffers,
            org.lwjgl.opengl.GL15::glGenBuffers,
            org.lwjgl.opengl.GL11::glGetError);
    private static final GlIdStash TEXTURE_ID_STASH = new GlIdStash(
            "glGenTextures", TEXTURE_ID_STASH_BATCH, TEXTURE_ID_STASH_LOW_WATER, false,
            org.lwjgl.opengl.GL11::glGenTextures,
            org.lwjgl.opengl.GL11::glGenTextures,
            org.lwjgl.opengl.GL11::glGetError);
    private static final GlIdStash VAO_ID_STASH     = new GlIdStash(
            "glGenVertexArrays", VAO_ID_STASH_BATCH, VAO_ID_STASH_LOW_WATER, true,
            BridgeSupport::genVertexArrayOnRenderThread,
            BridgeSupport::genVertexArraysOnRenderThread,
            org.lwjgl.opengl.GL11::glGetError);
    private static final GlIdStash FBO_ID_STASH     = new GlIdStash(
            "glGenFramebuffers", FBO_ID_STASH_BATCH, FBO_ID_STASH_LOW_WATER, true,
            BridgeSupport::genFramebufferOnRenderThread,
            BridgeSupport::genFramebuffersOnRenderThread,
            org.lwjgl.opengl.GL11::glGetError);
    private static final GlIdStash RBO_ID_STASH     = new GlIdStash(
            "glGenRenderbuffers", RBO_ID_STASH_BATCH, RBO_ID_STASH_LOW_WATER, true,
            BridgeSupport::genRenderbufferOnRenderThread,
            BridgeSupport::genRenderbuffersOnRenderThread,
            org.lwjgl.opengl.GL11::glGetError);
    private static final GlIdStash SAMPLER_ID_STASH = new GlIdStash(
            "glGenSamplers", SAMPLER_ID_STASH_BATCH, SAMPLER_ID_STASH_LOW_WATER, true,
            BridgeSupport::genSamplerOnRenderThread,
            BridgeSupport::genSamplersOnRenderThread,
            org.lwjgl.opengl.GL11::glGetError);
    private static volatile int    executedArrayBufferBinding;

    private static final FlareGlHost FLARE_HOST = FlareGlHost.createLwjgl3();

    private static final RenderExecutionState   EXECUTION_STATE = new RenderExecutionState(FLARE_HOST.stateTracker());
    private static final SharedGlHandleRegistry SHARED_HANDLES  = new SharedGlHandleRegistry();

    private static final int    CLIENT_ATTRIB_STACK_MAX = 64;
    private static final int[]  clientAttribMasks       = new int[CLIENT_ATTRIB_STACK_MAX];
    private static final int[]  clientAttribArrayBuffer = new int[CLIENT_ATTRIB_STACK_MAX];
    private static volatile int clientAttribDepth;

    private static volatile long lastContextReadyAuxEpoch;

    /**
     * 生产队列上只有渲染线程可写执行侧簿记，aux 原生线程的绑定属于各自共享上下文。
     */
    private static boolean isBookkeepingThread() {
        final RenderQueue q = queue;
        return !(q instanceof RenderQueueImpl) || q.isRenderThread();
    }

    private static final int BIND_TRACE_CAPACITY = 64;
    private static final int BIND_TRACE_MASK     = BIND_TRACE_CAPACITY - 1;

    private static final BindTraceEvent[] BIND_TRACE     = createBindTrace();
    private static final AtomicLong       BIND_TRACE_SEQ = new AtomicLong();

    private static volatile java.util.function.IntSupplier arrayBufferBindingProbe = () -> org.lwjgl.opengl.GL11
            .glGetInteger(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER_BINDING);

    private static final class BindTraceEvent {

        public long seq;
        public int  buffer;

        public @Nullable String origin;
        public @Nullable String recordThread;

    }

    private static BindTraceEvent[] createBindTrace() {
        final BindTraceEvent[] events = new BindTraceEvent[BIND_TRACE_CAPACITY];
        for (int i = 0; i < events.length; i++) {
            events[i] = new BindTraceEvent();
        }
        return events;
    }

    private static volatile int    displayListCompileDepth;
    private static volatile Object mainGlContextToken = new Object();

    private static final boolean    FORCE_DISABLE_PERSISTENT_BUFFER = Boolean.getBoolean("ssoptimizer.render.disablePersistentBuffer");
    private static volatile boolean persistentBufferMappingDisabled = FORCE_DISABLE_PERSISTENT_BUFFER;

    private static volatile GlDriverProfile driverProfile = GlDriverProfile.UNKNOWN;

    /**
     * Windows Intel 驱动专用：在渲染线程任务与 aux 原生线程 GL 调用之间建立互斥。
     */
    private static volatile @Nullable ReentrantLock sharedContextLock;
    private static volatile @Nullable RenderQueue   queue;

    private static volatile long    frameSubmitSeq;
    private static volatile boolean auxResyncLogged;

    private static volatile java.util.function.Supplier<GlStateSnapshot> stateSnapshotSource = GlStateSnapshot::capture;

    private static volatile RealSyncOps syncOps = RealSyncOpsImpl.INSTANCE;

    private static final java.util.List<Runnable> CONTEXT_RECREATED_LISTENERS = new java.util.concurrent.CopyOnWriteArrayList<>();

    private BridgeSupport() {
    }

    public static void install(@Nullable RenderQueue renderQueue) {
        if (queue != renderQueue) {
            UniformLookup.clear();
        }
        queue = renderQueue;
        if (renderQueue instanceof RenderQueueImpl) {
            final RenderQueueImpl impl = (RenderQueueImpl) renderQueue;
            impl.setFrameFailureHook(BridgeSupport::reconcileArrayBufferBindingAfterFailure);
            impl.setExecutionLock(sharedContextLock);
            impl.setReplaySession(FLARE_HOST.replaySession());
            impl.setFlareHost(FLARE_HOST);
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
            impl.setFlareHost(null);
        }
        sharedContextLock = null;
        queue = null;
        CONTEXT_RECREATED_LISTENERS.clear();
        RECORDING_CONTEXT.remove();
        mainRecordingContext = null;
        executedArrayBufferBinding = 0;
        EXECUTION_STATE.onContextRecreated();
        SHARED_HANDLES.clear();
        LEAKED_PRIMITIVE_WARN_COUNT.set(0);
        VertexStream.consumeLastBeginTrace();
        FLARE_HOST.onContextRecreated();
        VertexBatchCommand.onContextRecreated();
        GluSphereMeshCache.onContextRecreated();
        RetainedStreamCache.reset();
        clientAttribDepth = 0;
        lastContextReadyAuxEpoch = 0L;
        BIND_TRACE_SEQ.set(0);
        for (final BindTraceEvent event : BIND_TRACE) {
            event.seq = 0;
            event.buffer = 0;
            event.origin = null;
            event.recordThread = null;
        }
        arrayBufferBindingProbe = () -> org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER_BINDING);
        resetMainGlContext();
        frameSubmitSeq = 0;
        stateSnapshotSource = GlStateSnapshot::capture;
        syncOps = RealSyncOpsImpl.INSTANCE;
        auxResyncLogged = false;
        REJECT_REASON_LOGGED_MASK.set(0);
        RenderQueueImpl.resetAuxSubmissionEpochForTesting();
        drawCommands = new CommandPool<>(DrawCommand::new);
        vertexBatches = new CommandPool<>(VertexBatchCommand::new);
        snapshotGroups = new CommandPool<>(PointerSnapshotGroup::new);
        vertexStreamBuffers = new VertexStreamBufferPool();
        resetAllIdStashes();
    }

    public static RenderQueue queue() {
        RenderQueue q = queue;
        if (q == null) {
            throw new IllegalStateException("[SSOptimizer] bridge 的 RenderQueue 未安装（install 未被调用）");
        }
        return q;
    }

    /**
     * 提交前必须先刷出挂起的顶点流，避免本帧内容越过帧边界。
     */
    public static void swapFrames() {
        ensureNotCapturingSerial("swapFrames");
        flushVertexStream();
        queue().swapFrames();
        frameSubmitSeq++;
        refreshMainRecordingContext();
    }

    /**
     * 将当前已录制命令立即派发给渲染线程，不覆盖帧尾 swapFramesAndSync 等待的上一帧完成锚点。
     */
    public static void flushFrameSegment() {
        ensureNotCapturingSerial("flushFrameSegment");
        flushVertexStream();
        queue().flushFrameSegment();
        frameSubmitSeq++;
        refreshMainRecordingContext();
    }

    public static void swapFramesAndSync() {
        ensureNotCapturingSerial("swapFramesAndSync");
        closeLeakedOpenPrimitiveIfNeeded(recordingContext(), "swapFramesAndSync");
        flushVertexStream();
        queue().swapFramesAndSync();
        frameSubmitSeq++;
        refreshMainRecordingContext();
    }

    public static boolean isCapturingSerialSegment() {
        return recordingContext().serialCaptureEncoder != null;
    }

    /**
     * 在主录制线程内将 {@code action} 产生的全部传统命令、顶点流与子 {@link CommandSegment}
     * 捕获为单层只读复合 {@link CommandSegment}，用于与并行编码重叠执行并在并行结束后按序拼接。
     * 若 {@code action} 未录制任何命令则返回 {@code null}；抛出异常时自动释放已捕获资源并原样抛出。
     */
    public static @Nullable CommandSegment captureSerialSegment(final Runnable action) {
        java.util.Objects.requireNonNull(action, "action");
        if (!isMainRecordingThread()) {
            throw new IllegalStateException("[SSOptimizer] captureSerialSegment 仅允许在主录制线程调用");
        }
        final RecordingContext ctx = recordingContext();
        if (ctx.auxNative) {
            throw new IllegalStateException("[SSOptimizer] 禁止在 aux 原生线程调用 captureSerialSegment");
        }
        if (ctx.isRecordingDisplayList() || isCompilingDisplayList()) {
            throw new IllegalStateException("[SSOptimizer] 禁止在显示列表编译窗口调用 captureSerialSegment");
        }
        if (ctx.serialCaptureEncoder != null) {
            throw new IllegalStateException("[SSOptimizer] 禁止嵌套调用 captureSerialSegment");
        }
        closeLeakedOpenPrimitiveIfNeeded(ctx, "captureSerialSegment");
        flushVertexStream(ctx);
        ctx.stateDedup.invalidate();

        final CommandEncoder capture = SERIAL_CAPTURE_POOL.acquire();
        ctx.serialCaptureEncoder = capture;
        boolean succeeded = false;
        try {
            action.run();
            closeLeakedOpenPrimitiveIfNeeded(ctx, "captureSerialSegment 结束");
            flushVertexStream(ctx);
            succeeded = true;
        } finally {
            ctx.serialCaptureEncoder = null;
            ctx.stateDedup.invalidate();
            if (!succeeded) {
                ctx.vertexStream.discardPending();
                ctx.vertexStreamStartsOpen = false;
                if (!capture.isEmpty()) {
                    SERIAL_CAPTURE_POOL.sealToPool(capture).release();
                } else {
                    SERIAL_CAPTURE_POOL.releaseUnused(capture);
                }
            }
        }
        if (capture.isEmpty()) {
            SERIAL_CAPTURE_POOL.releaseUnused(capture);
            return null;
        }
        return SERIAL_CAPTURE_POOL.sealToPool(capture);
    }

    private static void ensureNotCapturingSerial(final String opName) {
        if (recordingContext().serialCaptureEncoder != null) {
            throw new IllegalStateException("[SSOptimizer] 禁止在串行段捕获窗口内执行 " + opName);
        }
    }

    private static void recordIntoSerialCapture(final CommandEncoder capture, final GlCommand command) {
        capture.recordExternal(command, BridgeSupport::discardCapturedCommand);
    }

    private static void appendIntoSerialCapture(final CommandEncoder capture, final CommandSegment segment) {
        if (segment.isEmpty()) {
            segment.release();
            return;
        }
        if (!segment.hasExternalEntries()) {
            capture.appendSegment(segment);
            return;
        }
        final int count = segment.entryCount();
        int index = 0;
        try {
            for (; index < count; index++) {
                final Object entry = segment.externalEntryAt(index);
                if (entry instanceof CommandSegment child) {
                    appendIntoSerialCapture(capture, child);
                } else if (entry instanceof GlCommand command) {
                    recordIntoSerialCapture(capture, command);
                } else {
                    throw new IllegalStateException("[SSOptimizer] 串行捕获段不支持未知外部条目: " + entry);
                }
            }
            segment.releaseConsumed();
        } catch (Throwable failure) {
            segment.discardFrom(index, failure);
            throw failure;
        }
    }

    private static void discardCapturedCommand(final Object payload) {
        if (payload instanceof DiscardableGlCommand owned) {
            owned.discard();
        }
    }

    public static void recordBlockingGlPname(final String callName, final int pname) {
        final RenderQueue q = queue;
        if (q instanceof RenderQueueImpl impl && !q.isRenderThread()) {
            impl.recordBlockingPname(callName, pname);
        }
    }

    /**
     * 判断主录制线程自上次显式冲刷或 fence 冲刷后是否尚未录制任何新 GL 命令。
     */
    public static boolean isMainStreamAlreadyFlushed(final RecordingContext ctx) {
        return ctx.vertexStream.isEmpty()
                && ctx.lastFlushedFrameSubmitSeq == frameSubmitSeq
                && ctx.lastFlushedCommitSeq == currentDedupFrame(ctx).commitSeq();
    }

    /**
     * 记录主录制线程当前录制位置已发出一次真实管线冲刷。
     */
    public static void markMainStreamFlushed(final RecordingContext ctx) {
        ctx.lastFlushedFrameSubmitSeq = frameSubmitSeq;
        ctx.lastFlushedCommitSeq = currentDedupFrame(ctx).commitSeq();
    }

    /**
     * 帧边界重置去重缓存，状态命令不得跨帧去重。
     */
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
        if (!stateDedupEnabled || ctx.auxNative || ctx.serialCaptureEncoder != null
                || ctx.isRecordingDisplayList() || isCompilingDisplayList()
                || !isMainRecordingThread() || queue().isRenderThread()) {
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
        RetainedStreamCache.invalidateTextured();
    }

    public static void onDeleteTextures(IntBuffer textures) {
        StateDedup dedup = recordingContext().stateDedup;
        for (int i = textures.position(); i < textures.limit(); i++) {
            dedup.onDeleteTexture(textures.get(i));
        }
        RetainedStreamCache.invalidateTextured();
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

    public static void invalidateStateStencilFunc() {
        recordingContext().stateDedup.invalidateStencilFunc();
    }

    public static void invalidateStateStencilOp() {
        recordingContext().stateDedup.invalidateStencilOp();
    }

    public static void invalidateStateMatrixMode() {
        recordingContext().stateDedup.invalidateMatrixMode();
    }

    public static RenderFrame currentDedupFrame(RecordingContext ctx) {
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
                && ctx.serialCaptureEncoder == null
                && !ctx.isRecordingDisplayList()
                && !isCompilingDisplayList()
                && isMainRecordingThread()
                && queue != null
                && !queue.isRenderThread();
    }

    public static void submitWithStateImpact(GlCommand command, int stateInvalidationMask) {
        final RecordingContext ctx = recordingContext();
        if (ctx.recordingRetainedList) {
            ctx.retainedListUncacheable = true;
        }
        flushVertexStream(ctx);
        if (ctx.auxNative) {
            runWithSharedContextLock(command::execute);
            ctx.stateDedup.invalidate();
            return;
        }
        final CommandEncoder serialCapture = ctx.serialCaptureEncoder;
        if (serialCapture != null) {
            recordIntoSerialCapture(serialCapture, command);
            ctx.stateDedup.invalidate();
            return;
        }
        if (stateInvalidationMask == GlDispatch.STATE_IMPACT_ALL
                || !stateDedupEnabled
                || ctx.isRecordingDisplayList()
                || isCompilingDisplayList()
                || !isMainRecordingThread()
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
     * <p>禁止在共享上下文辅助线程（{@code auxNative}）或显示列表编译窗口内调用；
     * 若此前外部渲染遗留了未闭合的 {@code glBegin} 图元，会输出告警并补发一次 {@code glEnd} 闭合后继续提交。
     * 若段内包含 {@code recordLegacy} 动作，会自动使录制侧状态去重失效以避免错误跳过后续传统状态调用。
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
        final boolean onRenderThread = queue().isRenderThread();
        if (onRenderThread ? isCompilingDisplayList() : ctx.isRecordingDisplayList()) {
            throw new IllegalStateException("[SSOptimizer] 禁止在显示列表编译窗口提交 Flare2D CommandSegment");
        }
        closeLeakedOpenPrimitiveIfNeeded(ctx, "submitCommandSegment");
        if (ctx.recordingRetainedList) {
            ctx.retainedListUncacheable = true;
        }
        flushVertexStream(ctx);
        if (onRenderThread) {
            if (FLARE_HOST.replaySession().hasActiveRenderPass()) {
                throw new IllegalStateException("[SSOptimizer] 渲染线程当前处于活动 RenderPass 内，禁止嵌套执行独立 CommandSegment");
            }
            ctx.stateDedup.invalidate();
            FLARE_HOST.execute(segment);
            return;
        }
        final CommandEncoder serialCapture = ctx.serialCaptureEncoder;
        if (serialCapture != null) {
            appendIntoSerialCapture(serialCapture, segment);
            ctx.stateDedup.invalidate();
            return;
        }
        final RenderFrame frame = currentDedupFrame(ctx);
        final int seqBefore = frame.commitSeq();
        final int committedSeq = queue().submitSegmentAndGetSeq(segment);
        ctx.stateDedup.onMainCommandSubmitted(frame, seqBefore, committedSeq);
        if (segment.containsLegacyActions() || segment.hasExternalEntries()) {
            ctx.stateDedup.invalidate();
        }
    }

    /**
     * 在帧呈递等阶段边界闭合当前线程残留的未配对 glBegin 图元并记录诊断告警。
     */
    public static void closeLeakedOpenPrimitive(final String site) {
        closeLeakedOpenPrimitiveIfNeeded(recordingContext(), site);
    }

    private static void closeLeakedOpenPrimitiveIfNeeded(final RecordingContext ctx, final String site) {
        if (!ctx.vertexStream.hasOpenSegment()) {
            return;
        }
        final Throwable originTrace = ctx.vertexStream.consumeOpenBeginTrace();
        if (LEAKED_PRIMITIVE_WARN_COUNT.get() < MAX_LEAKED_PRIMITIVE_WARN_LOGS) {
            final int count = LEAKED_PRIMITIVE_WARN_COUNT.incrementAndGet();
            if (count <= MAX_LEAKED_PRIMITIVE_WARN_LOGS) {
                if (originTrace != null) {
                    LOGGER.warn("[SSOptimizer] 在 " + site
                            + " 检测到未闭合的 glBegin 图元，可能由上游渲染遗漏 glEnd 导致；已自动补发 glEnd 闭合（第 "
                            + count + " 次）。捕获到的上游 glBegin 源头调用栈：", originTrace);
                } else if (count < MAX_LEAKED_PRIMITIVE_WARN_LOGS) {
                    VertexStream.armNextBeginTrace();
                    LOGGER.warn("[SSOptimizer] 在 " + site
                            + " 检测到未闭合的 glBegin 图元，可能由上游渲染遗漏 glEnd 导致；已自动补发 glEnd 闭合（第 "
                            + count + " 次），已开启下一次 glBegin 源头采样", new Throwable("未闭合 glBegin 诊断堆栈"));
                } else {
                    LOGGER.warn("[SSOptimizer] 在 " + site
                            + " 检测到未闭合的 glBegin 图元，可能由上游渲染遗漏 glEnd 导致；已自动补发 glEnd 闭合（第 "
                            + count + " 次）", new Throwable("未闭合 glBegin 诊断堆栈"));
                }
            }
        }
        ctx.vertexStream.end();
    }

    public static void enqueueMultiTexCoord1f(final int target, final float s) {
        final RecordingContext ctx = recordingContext();
        if (ctx.vertexStream.hasOpenSegment()) {
            ctx.vertexStream.multiTexCoord1f(target, s);
            return;
        }
        final RenderQueue q = queue;
        if (q != null && q.isRenderThread()) {
            if (!ctx.vertexStream.isEmpty()) {
                flushVertexStream(ctx);
            }
            org.lwjgl.opengl.GL13.glMultiTexCoord1f(target, s);
            return;
        }
        if (ctx.isRecordingDisplayList() || isCompilingDisplayList()) {
            if (!ctx.vertexStream.isEmpty()) {
                flushVertexStream(ctx);
            }
            enqueue(ctx, () -> org.lwjgl.opengl.GL13.glMultiTexCoord1f(target, s));
            return;
        }
        ctx.vertexStream.multiTexCoord1f(target, s);
        if (ctx.auxNative || ctx.vertexStream.length() >= deferredGlEndThresholdBytes) {
            flushVertexStream(ctx);
        }
    }

    public static void enqueueMultiTexCoord2f(final int target, final float s, final float t) {
        final RecordingContext ctx = recordingContext();
        if (ctx.vertexStream.hasOpenSegment()) {
            ctx.vertexStream.multiTexCoord2f(target, s, t);
            return;
        }
        final RenderQueue q = queue;
        if (q != null && q.isRenderThread()) {
            if (!ctx.vertexStream.isEmpty()) {
                flushVertexStream(ctx);
            }
            org.lwjgl.opengl.GL13.glMultiTexCoord2f(target, s, t);
            return;
        }
        if (ctx.isRecordingDisplayList() || isCompilingDisplayList()) {
            if (!ctx.vertexStream.isEmpty()) {
                flushVertexStream(ctx);
            }
            enqueue(ctx, () -> org.lwjgl.opengl.GL13.glMultiTexCoord2f(target, s, t));
            return;
        }
        ctx.vertexStream.multiTexCoord2f(target, s, t);
        if (ctx.auxNative || ctx.vertexStream.length() >= deferredGlEndThresholdBytes) {
            flushVertexStream(ctx);
        }
    }

    /**
     * 命令须排在当前顶点流之后；aux 线程在自己的共享上下文执行。
     */
    public static void enqueue(RecordingContext ctx, GlCommand command) {
        enqueueReturningSeq(ctx, command);
    }

    private static int enqueueReturningSeq(RecordingContext ctx, GlCommand command) {
        if (ctx.recordingRetainedList) {
            ctx.retainedListUncacheable = true;
        }
        flushVertexStream(ctx);
        if (ctx.auxNative) {
            runWithSharedContextLock(command::execute);
            return -1;
        }
        final CommandEncoder serialCapture = ctx.serialCaptureEncoder;
        if (serialCapture != null) {
            recordIntoSerialCapture(serialCapture, command);
            return -1;
        }
        if (!isMainRecordingThread()) {
            queue().submit(command);
            ctx.stateDedup.invalidate();
            return -1;
        }
        RenderFrame frame = currentDedupFrame(ctx);
        int seqBefore = frame.commitSeq();
        int committedSeq = queue().submitAndGetSeq(command);
        ctx.stateDedup.onMainCommandSubmitted(frame, seqBefore, committedSeq);
        return committedSeq;
    }

    /**
     * 状态命令去重入队；非主录制线程、编译显示列表、串行捕获、aux 原生线程与渲染线程直调禁止跳过。
     */
    public static void enqueueState(int type, int a, int b, int c, int d, GlCommand command) {
        RecordingContext ctx = recordingContext();
        if (!stateDedupEnabled || ctx.auxNative || ctx.serialCaptureEncoder != null
                || ctx.isRecordingDisplayList()
                || isCompilingDisplayList() || !isMainRecordingThread() || queue().isRenderThread()) {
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
        RecordingContext cached = mainRecordingContext;
        if (cached != null && cached.owner == Thread.currentThread()) {
            return cached;
        }
        return RECORDING_CONTEXT.get();
    }

    public static VertexStream vertexStream() {
        return recordingContext().vertexStream;
    }

    /**
     * 将当前线程挂起顶点流按录制顺序移交渲染线程。
     */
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

    /**
     * aux 原生线程不得挂起矩阵操作，否则后续内联回读会越过未回放命令。
     */
    public static boolean shouldStreamMatrixOps(RecordingContext ctx) {
        return streamMatrixOpsEnabled && !ctx.auxNative;
    }

    public static boolean shouldStreamStateOps(RecordingContext ctx) {
        return streamStateOpsEnabled
                && streamMatrixOpsEnabled
                && stateDedupEnabled
                && !ctx.auxNative
                && ctx.serialCaptureEncoder == null
                && !ctx.vertexStream.hasOpenSegment()
                && !ctx.isRecordingDisplayList()
                && !isCompilingDisplayList()
                && isMainRecordingThread()
                && queue != null
                && !queue.isRenderThread();
    }

    public static boolean shouldStreamUniformOps(RecordingContext ctx) {
        return streamStateOpsEnabled
                && streamMatrixOpsEnabled
                && !ctx.auxNative
                && ctx.serialCaptureEncoder == null
                && !ctx.vertexStream.hasOpenSegment()
                && !ctx.isRecordingDisplayList()
                && !isCompilingDisplayList()
                && isMainRecordingThread()
                && queue != null
                && !queue.isRenderThread();
    }

    private static @Nullable RecordingContext beginStreamUniform() {
        final RecordingContext ctx = recordingContext();
        if (!shouldStreamUniformOps(ctx)) {
            return null;
        }
        if (stateDedupEnabled) {
            ctx.stateDedup.breakAdjacency();
        }
        return ctx;
    }

    private static void finishStreamUniform(final RecordingContext ctx) {
        if (ctx.vertexStream.length() >= deferredGlEndThresholdBytes) {
            flushVertexStream(ctx);
        }
    }

    public static boolean tryStreamUniform1i(int location, int v0) {
        final RecordingContext ctx = beginStreamUniform();
        if (ctx == null) {
            return false;
        }
        ctx.vertexStream.uniform1i(location, v0);
        finishStreamUniform(ctx);
        return true;
    }

    public static boolean tryStreamUniform1f(int location, float v0) {
        final RecordingContext ctx = beginStreamUniform();
        if (ctx == null) {
            return false;
        }
        ctx.vertexStream.uniform1f(location, v0);
        finishStreamUniform(ctx);
        return true;
    }

    public static boolean tryStreamUniform2f(int location, float v0, float v1) {
        final RecordingContext ctx = beginStreamUniform();
        if (ctx == null) {
            return false;
        }
        ctx.vertexStream.uniform2f(location, v0, v1);
        finishStreamUniform(ctx);
        return true;
    }

    public static boolean tryStreamUniform3f(int location, float v0, float v1, float v2) {
        final RecordingContext ctx = beginStreamUniform();
        if (ctx == null) {
            return false;
        }
        ctx.vertexStream.uniform3f(location, v0, v1, v2);
        finishStreamUniform(ctx);
        return true;
    }

    public static boolean tryStreamUniform4f(int location, float v0, float v1, float v2, float v3) {
        final RecordingContext ctx = beginStreamUniform();
        if (ctx == null) {
            return false;
        }
        ctx.vertexStream.uniform4f(location, v0, v1, v2, v3);
        finishStreamUniform(ctx);
        return true;
    }

    /**
     * 将高频状态指令经 StateDedup 过滤后并入 VertexStream，避免打断相邻 Sprite 批流。
     */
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
        final CommandEncoder serialCapture = ctx.serialCaptureEncoder;
        if (serialCapture != null) {
            recordIntoSerialCapture(serialCapture, batch);
            ctx.stateDedup.invalidate();
            return;
        }
        RenderFrame frame = currentDedupFrame(ctx);
        int seqBefore = frame.commitSeq();
        int committedSeq = queue().submitAndGetSeq(batch);
        ctx.stateDedup.onMainCommandSubmitted(frame, seqBefore, committedSeq);
    }

    /**
     * 非渲染线程先刷出顶点流并提交当前帧，保证 getter 读取此前全部命令执行后的状态。
     */
    public static <T extends @Nullable Object> T blockingGet(Callable<T> getter) {
        RenderQueue q = queue();
        if (!q.isRenderThread()) {
            final RecordingContext ctx = recordingContext();
            if (ctx.auxNative) {
                return callWithSharedContextLock(getter);
            }
            if (ctx.serialCaptureEncoder != null) {
                throw new IllegalStateException("[SSOptimizer] 禁止在串行段捕获窗口内执行阻塞查询");
            }
            flushVertexStream();
            swapFrames();
        }
        return q.get(getter);
    }

    private static <T extends @Nullable Object> T callInline(Callable<T> getter) {
        try {
            return getter.call();
        } catch (Exception e) {
            throw new IllegalStateException("[SSOptimizer] aux 原生线程内联执行 GL 任务失败", e);
        }
    }

    public static void blockingWait(Runnable task) {
        RenderQueue q = queue();
        if (!q.isRenderThread()) {
            final RecordingContext ctx = recordingContext();
            if (ctx.auxNative) {
                runWithSharedContextLock(task);
                return;
            }
            if (ctx.serialCaptureEncoder != null) {
                throw new IllegalStateException("[SSOptimizer] 禁止在串行段捕获窗口内执行阻塞等待");
            }
            flushVertexStream();
            swapFrames();
        }
        q.wait(task);
    }

    public static <T extends @Nullable Object> T blockingGetResource(Callable<T> getter) {
        return blockingGetResourceInternal(getter, true);
    }

    /**
     * 语义同 {@link #blockingGetResource}，但外层已负责记录等待事件时跳过内层等待统计，避免双重累加。
     */
    public static <T extends @Nullable Object> T blockingGetResourceUnrecorded(Callable<T> getter) {
        return blockingGetResourceInternal(getter, false);
    }

    private static <T extends @Nullable Object> T blockingGetResourceInternal(Callable<T> getter, boolean recordWait) {
        RenderQueue q = queue();
        if (!q.isRenderThread()) {
            final RecordingContext ctx = recordingContext();
            if (ctx.auxNative) {
                return callWithSharedContextLock(getter);
            }
            if (ctx.serialCaptureEncoder == null) {
                flushVertexStream();
                swapFrames();
            }
        }
        return recordWait ? q.getUncounted(getter) : q.getUncountedUnrecorded(getter);
    }

    public static void blockingWaitResource(Runnable task) {
        RenderQueue q = queue();
        if (!q.isRenderThread()) {
            final RecordingContext ctx = recordingContext();
            if (ctx.auxNative) {
                runWithSharedContextLock(task);
                return;
            }
            if (ctx.serialCaptureEncoder == null) {
                flushVertexStream();
                swapFrames();
            }
        }
        q.waitUncounted(task);
    }

    /**
     * fence 等待前提交当前帧；实际等待由调用线程执行，避免渲染线程自旋造成跨帧死锁。
     */
    public static void flushForFenceWait() {
        RenderQueue q = queue();
        if (!q.isRenderThread()) {
            if (recordingContext().auxNative) {
                return;
            }
            flushVertexStream();
            swapFrames();
        }
    }

    /**
     * stash 空时由渲染线程批量生成，id 唯一性由真实 glGenBuffers 保证。
     */
    public static int acquireBufferId() {
        return BUFFER_ID_STASH.acquireSingle();
    }

    public static void acquireBufferIds(final IntBuffer buffers, final int base, final int count) {
        BUFFER_ID_STASH.acquireInto(buffers, base, count);
    }

    /**
     * stash 空时由渲染线程批量生成纹理名，避免每张贴图逐次跨线程同步等待驱动返回。
     */
    public static int acquireTextureId() {
        return TEXTURE_ID_STASH.acquireSingle();
    }

    /**
     * 绝对写入 textures[base .. base + count)，保持 LWJGL2 不推进 position 的语义。
     */
    public static void acquireTextureIds(IntBuffer textures, int base, int count) {
        TEXTURE_ID_STASH.acquireInto(textures, base, count);
    }

    public static int acquireVertexArrayId() {
        final int id = VAO_ID_STASH.acquireSingle();
        if (id > 0 && isMainRecordingThread()) {
            simulatedState().onGenVertexArray(id);
        }
        return id;
    }

    public static void acquireVertexArrayIds(final IntBuffer arrays) {
        final int base = arrays.position();
        final int count = arrays.remaining();
        VAO_ID_STASH.acquireInto(arrays, base, count);
        if (count > 0 && isMainRecordingThread()) {
            final SimulatedGlState sim = simulatedState();
            for (int i = 0; i < count; i++) {
                sim.onGenVertexArray(arrays.get(base + i));
            }
        }
    }

    public static int acquireFramebufferId() {
        return FBO_ID_STASH.acquireSingle();
    }

    public static void acquireFramebufferIds(final IntBuffer framebuffers) {
        FBO_ID_STASH.acquireInto(framebuffers, framebuffers.position(), framebuffers.remaining());
    }

    public static int acquireRenderbufferId() {
        return RBO_ID_STASH.acquireSingle();
    }

    public static void acquireRenderbufferIds(final IntBuffer renderbuffers) {
        RBO_ID_STASH.acquireInto(renderbuffers, renderbuffers.position(), renderbuffers.remaining());
    }

    public static int acquireSamplerId() {
        return SAMPLER_ID_STASH.acquireSingle();
    }

    public static void acquireSamplerIds(final IntBuffer samplers) {
        SAMPLER_ID_STASH.acquireInto(samplers, samplers.position(), samplers.remaining());
    }

    public static void refillIdStashesIfLow() {
        BUFFER_ID_STASH.refillIfLowOnRenderThread();
        TEXTURE_ID_STASH.refillIfLowOnRenderThread();
        VAO_ID_STASH.refillIfLowOnRenderThread();
        FBO_ID_STASH.refillIfLowOnRenderThread();
        RBO_ID_STASH.refillIfLowOnRenderThread();
        SAMPLER_ID_STASH.refillIfLowOnRenderThread();
    }

    private static void resetAllIdStashes() {
        BUFFER_ID_STASH.reset();
        TEXTURE_ID_STASH.reset();
        VAO_ID_STASH.reset();
        FBO_ID_STASH.reset();
        RBO_ID_STASH.reset();
        SAMPLER_ID_STASH.reset();
    }

    private static int genVertexArrayOnRenderThread() {
        final org.lwjgl.opengl.ContextCapabilities caps = org.lwjgl.opengl.GLContext.getCapabilities();
        return caps.OpenGL30
                ? org.lwjgl.opengl.GL30.glGenVertexArrays()
                : org.lwjgl.opengl.ARBVertexArrayObject.glGenVertexArrays();
    }

    private static void genVertexArraysOnRenderThread(final IntBuffer ids) {
        final org.lwjgl.opengl.ContextCapabilities caps = org.lwjgl.opengl.GLContext.getCapabilities();
        if (caps.OpenGL30) {
            org.lwjgl.opengl.GL30.glGenVertexArrays(ids);
        } else {
            org.lwjgl.opengl.ARBVertexArrayObject.glGenVertexArrays(ids);
        }
    }

    private static int genFramebufferOnRenderThread() {
        final org.lwjgl.opengl.ContextCapabilities caps = org.lwjgl.opengl.GLContext.getCapabilities();
        if (caps.OpenGL30) {
            return org.lwjgl.opengl.GL30.glGenFramebuffers();
        }
        return caps.GL_ARB_framebuffer_object
                ? org.lwjgl.opengl.ARBFramebufferObject.glGenFramebuffers()
                : org.lwjgl.opengl.EXTFramebufferObject.glGenFramebuffersEXT();
    }

    private static void genFramebuffersOnRenderThread(final IntBuffer ids) {
        final org.lwjgl.opengl.ContextCapabilities caps = org.lwjgl.opengl.GLContext.getCapabilities();
        if (caps.OpenGL30) {
            org.lwjgl.opengl.GL30.glGenFramebuffers(ids);
        } else if (caps.GL_ARB_framebuffer_object) {
            org.lwjgl.opengl.ARBFramebufferObject.glGenFramebuffers(ids);
        } else {
            org.lwjgl.opengl.EXTFramebufferObject.glGenFramebuffersEXT(ids);
        }
    }

    private static int genRenderbufferOnRenderThread() {
        final org.lwjgl.opengl.ContextCapabilities caps = org.lwjgl.opengl.GLContext.getCapabilities();
        if (caps.OpenGL30) {
            return org.lwjgl.opengl.GL30.glGenRenderbuffers();
        }
        return caps.GL_ARB_framebuffer_object
                ? org.lwjgl.opengl.ARBFramebufferObject.glGenRenderbuffers()
                : org.lwjgl.opengl.EXTFramebufferObject.glGenRenderbuffersEXT();
    }

    private static void genRenderbuffersOnRenderThread(final IntBuffer ids) {
        final org.lwjgl.opengl.ContextCapabilities caps = org.lwjgl.opengl.GLContext.getCapabilities();
        if (caps.OpenGL30) {
            org.lwjgl.opengl.GL30.glGenRenderbuffers(ids);
        } else if (caps.GL_ARB_framebuffer_object) {
            org.lwjgl.opengl.ARBFramebufferObject.glGenRenderbuffers(ids);
        } else {
            org.lwjgl.opengl.EXTFramebufferObject.glGenRenderbuffersEXT(ids);
        }
    }

    private static int genSamplerOnRenderThread() {
        final org.lwjgl.opengl.ContextCapabilities caps = org.lwjgl.opengl.GLContext.getCapabilities();
        return caps.OpenGL33
                ? org.lwjgl.opengl.GL33.glGenSamplers()
                : org.lwjgl.opengl.ARBSamplerObjects.glGenSamplers();
    }

    private static void genSamplersOnRenderThread(final IntBuffer ids) {
        final org.lwjgl.opengl.ContextCapabilities caps = org.lwjgl.opengl.GLContext.getCapabilities();
        if (caps.OpenGL33) {
            org.lwjgl.opengl.GL33.glGenSamplers(ids);
        } else {
            org.lwjgl.opengl.ARBSamplerObjects.glGenSamplers(ids);
        }
    }

    public interface ThrowingTask { void run() throws LWJGLException; }

    public interface ThrowingGetter<T extends @Nullable Object> { T get() throws LWJGLException; }

    public static void blockingWaitLwjgl(ThrowingTask task) throws LWJGLException {
        final @Nullable LWJGLException[] failure = new LWJGLException[1];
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

    @SuppressWarnings("NullAway") // 仅在 failure[0] == null 时返回，此时 getter.get() 已成功返回类型为 T 的结果。
    public static <T extends @Nullable Object> T blockingGetLwjgl(ThrowingGetter<T> getter) throws LWJGLException {
        final @Nullable LWJGLException[] failure = new LWJGLException[1];
        final @Nullable T result = blockingGet((Callable<@Nullable T>) () -> {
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

    /**
     * 崩溃恢复切换到安全游戏状态前，在逻辑线程复位未闭合图元、矩阵/属性栈、FBO 绑定与裁剪/模板状态，
     * 避免异常中断渲染后残留的 OpenGL 状态污染后续界面。
     */
    public static void resetStateAfterCrash() {
        final RenderQueue q = queue;
        if (q == null || q.isRenderThread() || !org.lwjgl.opengl.Display.isCreated()) {
            return;
        }
        if (q instanceof RenderQueueImpl impl) {
            final var health = impl.captureHealthSnapshot();
            if (!health.renderThreadAlive() || !health.running() || health.shutdownRequested()) {
                return;
            }
        }
        try {
            final RecordingContext ctx = recordingContext();
            closeLeakedOpenPrimitiveIfNeeded(ctx, "crashRecovery");
            if (ctx.vertexStream.hasOpenSegment()) {
                ctx.vertexStream.end();
            }
            if (GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_LIST_MODE) != 0) {
                GL11.glEndList();
            }

            final int attribDepth = Math.min(64, Math.max(0,
                    GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_ATTRIB_STACK_DEPTH)));
            for (int i = 0; i < attribDepth; i++) {
                GL11.glPopAttrib();
            }

            final int clientAttribDepth = Math.min(64, Math.max(0,
                    GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_CLIENT_ATTRIB_STACK_DEPTH)));
            for (int i = 0; i < clientAttribDepth; i++) {
                GL11.glPopClientAttrib();
            }

            resetMatrixStackAfterCrash(org.lwjgl.opengl.GL11.GL_PROJECTION,
                    org.lwjgl.opengl.GL11.GL_PROJECTION_STACK_DEPTH);
            resetMatrixStackAfterCrash(org.lwjgl.opengl.GL11.GL_TEXTURE,
                    org.lwjgl.opengl.GL11.GL_TEXTURE_STACK_DEPTH);
            resetMatrixStackAfterCrash(org.lwjgl.opengl.GL11.GL_MODELVIEW,
                    org.lwjgl.opengl.GL11.GL_MODELVIEW_STACK_DEPTH);

            enqueue(() -> {
                final org.lwjgl.opengl.ContextCapabilities caps = org.lwjgl.opengl.GLContext.getCapabilities();
                if (caps.OpenGL20) {
                    org.lwjgl.opengl.GL20.glUseProgram(0);
                    EXECUTION_STATE.onUseProgram(0);
                }
                if (caps.OpenGL13) {
                    org.lwjgl.opengl.GL13.glActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0);
                    EXECUTION_STATE.onActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0);
                }
                if (caps.OpenGL30) {
                    org.lwjgl.opengl.GL30.glBindFramebuffer(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER, 0);
                    EXECUTION_STATE.onBindFramebuffer(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER, 0);
                } else if (caps.GL_EXT_framebuffer_object) {
                    org.lwjgl.opengl.EXTFramebufferObject.glBindFramebufferEXT(
                            org.lwjgl.opengl.EXTFramebufferObject.GL_FRAMEBUFFER_EXT, 0);
                    EXECUTION_STATE.onBindFramebuffer(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER, 0);
                }
            });
            ctx.simulatedState.onUseProgram(0);
            ctx.simulatedState.onActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0);
            ctx.simulatedState.onBindFramebuffer(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER, 0);

            GL11.glDisable(org.lwjgl.opengl.GL11.GL_SCISSOR_TEST);
            GL11.glDisable(org.lwjgl.opengl.GL11.GL_STENCIL_TEST);
            GL11.glDisable(org.lwjgl.opengl.GL11.GL_DEPTH_TEST);
            GL11.glColorMask(true, true, true, true);
            GL11.glDepthMask(true);
            GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
            GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0);
            flushFrameSegment();
            q.waitUncounted(() -> {
                for (int i = 0; i < 8 && org.lwjgl.opengl.GL11.glGetError() != org.lwjgl.opengl.GL11.GL_NO_ERROR; i++) {
                    // 清空崩溃前残留的 OpenGL 错误标志。
                }
            });
        } catch (final Throwable t) {
            LOGGER.warn("[SSOptimizer] 崩溃恢复复位 OpenGL 状态失败", t);
        }
    }

    private static void resetMatrixStackAfterCrash(final int matrixMode, final int stackDepthPname) {
        GL11.glMatrixMode(matrixMode);
        final int depth = Math.min(64, Math.max(1, GL11.glGetInteger(stackDepthPname)));
        for (int i = depth; i > 1; i--) {
            GL11.glPopMatrix();
        }
        GL11.glLoadIdentity();
    }

    public static SimulatedGlState simulatedState() {
        return recordingContext().simulatedState;
    }

    /**
     * 当辅助线程提交纪元前进时，提交当前前缀并回读完整驱动状态，将本地仿真状态与切帧时刻覆盖的纪元绑定。
     * 主录制线程的仿真状态不包含辅助线程的写入。
     */
    public static void resyncSimulatedStateIfAuxDirty() {
        final RecordingContext ctx = recordingContext();
        final long epoch = RenderQueueImpl.auxSubmissionEpoch();
        if (ctx.auxStateEpoch == epoch) {
            return;
        }
        final RenderQueue q = queue();
        final GlStateSnapshot snapshot;
        final long coveredEpoch;
        if (q.isRenderThread()) {
            snapshot = q.getUncounted(stateSnapshotSource::get);
            ctx.simulatedState.adoptSnapshot(snapshot);
            ctx.stateDedup.invalidate();
            return;
        }
        if (ctx.auxNative) {
            snapshot = callWithSharedContextLock(stateSnapshotSource::get);
            ctx.simulatedState.adoptSnapshot(snapshot);
            ctx.stateDedup.invalidate();
            return;
        }
        flushVertexStream();
        coveredEpoch = q.swapFramesCapturingAuxEpoch();
        frameSubmitSeq++;
        refreshMainRecordingContext();
        snapshot = q.getUncounted(stateSnapshotSource::get);
        ctx.simulatedState.adoptSnapshot(snapshot);
        ctx.stateDedup.invalidate();
        ctx.auxStateEpoch = coveredEpoch;
        if (!auxResyncLogged) {
            auxResyncLogged = true;
            LOGGER.debug("[SSOptimizer] 检测到辅助线程提交 GL 命令，已按提交纪元同步主线程 GL 状态快照");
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

    public static boolean isPersistentBufferMappingDisabled() {
        return persistentBufferMappingDisabled;
    }

    private static final long AUX_GL_SYNC_SLOW_THRESHOLD_NANOS = 500_000L;

    private static final github.kasuminova.flare2d.bridge.opengl.telemetry.FlareJfrEvents.FlareAuxGlSyncEvent AUX_GL_SYNC_PROBE = new github.kasuminova.flare2d.bridge.opengl.telemetry.FlareJfrEvents.FlareAuxGlSyncEvent();

    public static boolean isSharedContextLockActive() {
        return sharedContextLock != null;
    }

    public static void runWithSharedContextLock(final Runnable action) {
        final ReentrantLock lock = sharedContextLock;
        if (lock == null) {
            action.run();
            return;
        }
        final long lockWaitNs = acquireSharedContextLockTimed(lock);
        String outcome = "OK";
        try {
            action.run();
        } catch (final RuntimeException | Error failure) {
            outcome = "FAILED";
            throw failure;
        } finally {
            lock.unlock();
            if (lockWaitNs >= AUX_GL_SYNC_SLOW_THRESHOLD_NANOS) {
                emitAuxGlSyncEvent("sharedContextLock", lockWaitNs, outcome);
            }
        }
    }

    public static <T extends @Nullable Object> T callWithSharedContextLock(final Callable<T> action) {
        final ReentrantLock lock = sharedContextLock;
        if (lock == null) {
            return callInline(action);
        }
        final long lockWaitNs = acquireSharedContextLockTimed(lock);
        String outcome = "OK";
        try {
            return callInline(action);
        } catch (final RuntimeException | Error failure) {
            outcome = "FAILED";
            throw failure;
        } finally {
            lock.unlock();
            if (lockWaitNs >= AUX_GL_SYNC_SLOW_THRESHOLD_NANOS) {
                emitAuxGlSyncEvent("sharedContextLock", lockWaitNs, outcome);
            }
        }
    }

    public static void runWithSharedContextLockLwjgl(final ThrowingTask action) throws LWJGLException {
        final ReentrantLock lock = sharedContextLock;
        if (lock == null) {
            action.run();
            return;
        }
        final long lockWaitNs = acquireSharedContextLockTimed(lock);
        String outcome = "OK";
        try {
            action.run();
        } catch (final LWJGLException | RuntimeException | Error failure) {
            outcome = "FAILED";
            throw failure;
        } finally {
            lock.unlock();
            if (lockWaitNs >= AUX_GL_SYNC_SLOW_THRESHOLD_NANOS) {
                emitAuxGlSyncEvent("sharedContextLock", lockWaitNs, outcome);
            }
        }
    }

    /**
     * 在共享上下文原生线程上执行同步类 GL 调用；仅当总耗时或等锁耗时达到阈值时提交 JFR 事件。
     */
    public static void runAuxSyncGl(final String operation, final Runnable action) {
        if (!AUX_GL_SYNC_PROBE.isEnabled()) {
            runWithSharedContextLock(action);
            return;
        }
        final ReentrantLock lock = sharedContextLock;
        final long startNs = System.nanoTime();
        long lockWaitNs = 0L;
        String outcome = "OK";
        if (lock != null) {
            lock.lock();
            lockWaitNs = Math.max(0L, System.nanoTime() - startNs);
        }
        try {
            action.run();
        } catch (final RuntimeException | Error failure) {
            outcome = "FAILED";
            throw failure;
        } finally {
            if (lock != null) {
                lock.unlock();
            }
            final long totalNs = Math.max(0L, System.nanoTime() - startNs);
            if (totalNs >= AUX_GL_SYNC_SLOW_THRESHOLD_NANOS || lockWaitNs >= AUX_GL_SYNC_SLOW_THRESHOLD_NANOS) {
                emitAuxGlSyncEvent(operation, totalNs, lockWaitNs, outcome);
            }
        }
    }

    /**
     * 在共享上下文原生线程上执行带返回值的同步类 GL 调用；仅当总耗时或等锁耗时达到阈值时提交 JFR 事件。
     */
    public static <T extends @Nullable Object> T callAuxSyncGl(final String operation, final Callable<T> action) {
        if (!AUX_GL_SYNC_PROBE.isEnabled()) {
            return callWithSharedContextLock(action);
        }
        final ReentrantLock lock = sharedContextLock;
        final long startNs = System.nanoTime();
        long lockWaitNs = 0L;
        String outcome = "OK";
        if (lock != null) {
            lock.lock();
            lockWaitNs = Math.max(0L, System.nanoTime() - startNs);
        }
        try {
            return callInline(action);
        } catch (final RuntimeException | Error failure) {
            outcome = "FAILED";
            throw failure;
        } finally {
            if (lock != null) {
                lock.unlock();
            }
            final long totalNs = Math.max(0L, System.nanoTime() - startNs);
            if (totalNs >= AUX_GL_SYNC_SLOW_THRESHOLD_NANOS || lockWaitNs >= AUX_GL_SYNC_SLOW_THRESHOLD_NANOS) {
                emitAuxGlSyncEvent(operation, totalNs, lockWaitNs, outcome);
            }
        }
    }

    private static long acquireSharedContextLockTimed(final ReentrantLock lock) {
        if (!AUX_GL_SYNC_PROBE.isEnabled()) {
            lock.lock();
            return 0L;
        }
        final long startNs = System.nanoTime();
        lock.lock();
        return Math.max(0L, System.nanoTime() - startNs);
    }

    private static void emitAuxGlSyncEvent(final String operation, final long lockWaitNs, final String outcome) {
        emitAuxGlSyncEvent(operation, lockWaitNs, lockWaitNs, outcome);
    }

    private static void emitAuxGlSyncEvent(final String operation,
                                           final long durationNs,
                                           final long lockWaitNs,
                                           final String outcome) {
        if (!AUX_GL_SYNC_PROBE.isEnabled()) {
            return;
        }
        final Thread current = Thread.currentThread();
        final github.kasuminova.flare2d.bridge.opengl.telemetry.FlareJfrEvents.FlareAuxGlSyncEvent event = new github.kasuminova.flare2d.bridge.opengl.telemetry.FlareJfrEvents.FlareAuxGlSyncEvent();
        event.operation = operation;
        event.threadName = current.getName();
        event.javaThreadId = current.threadId();
        event.durationNs = durationNs;
        event.lockWaitNs = lockWaitNs;
        event.outcome = outcome;
        event.commit();
    }

    private static void applySharedContextLock(final @Nullable ReentrantLock lock) {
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
        persistentBufferMappingDisabled = FORCE_DISABLE_PERSISTENT_BUFFER;
        FLARE_HOST.setPersistentBufferMappingDisabled(FORCE_DISABLE_PERSISTENT_BUFFER);
        FLARE_HOST.setLegacyFallbackEnabled(false);
        applySharedContextLock(null);
    }

    /**
     * 仅在渲染线程真实 GL 上下文就绪后调用，探测当前驱动档案并记录日志。
     */
    public static void probeDriverProfileOnRenderThread() {
        final String osName = System.getProperty("os.name", "");
        final String vendor = org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_VENDOR);
        final String renderer = org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_RENDERER);
        final String version = org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_VERSION);
        final GlDriverProfile detected = GlDriverProfile.detect(osName, vendor, renderer, version);
        driverProfile = detected;
        final boolean forceModernOnIntel = GlBridgeRuntime.isForceModernPipelineOnIntel();
        final boolean disablePersistent = detected.avoidPersistentBufferMapping() || FORCE_DISABLE_PERSISTENT_BUFFER;
        persistentBufferMappingDisabled = disablePersistent;
        FLARE_HOST.setPersistentBufferMappingDisabled(disablePersistent);
        FLARE_HOST.setLegacyFallbackEnabled(detected.isWindowsIntel() && !forceModernOnIntel);
        final boolean sharedLockActive = detected.requireSharedContextLock();
        applySharedContextLock(sharedLockActive ? new ReentrantLock(true) : null);
        github.kasuminova.flare2d.bridge.opengl.telemetry.FlareTelemetryContext.notifyDriverProbed(
                vendor,
                renderer,
                version,
                FLARE_HOST.activeTierLabel(),
                detected.profileTag(),
                sharedLockActive,
                NativeProcessScheduling.queryCurrentThreadPriority());
        final String persistLabel = disablePersistent ? "非持久缓冲" : "持久映射缓冲";
        if (detected.isWindowsIntel()) {
            if (forceModernOnIntel) {
                LOGGER.info("[SSOptimizer] 渲染线程 OpenGL 驱动 (" + detected.summary()
                        + ")：已启用 render.forceModernPipelineOnIntel 验证开关，Flare2D 管线强制走 Tier 1 现代着色器"
                        + "（共享上下文互斥 + " + persistLabel + " + " + detected.maxSafeAtlasTextureSize() + " 图集上限）");
            } else {
                LOGGER.info("[SSOptimizer] 渲染线程 OpenGL 驱动 (" + detected.summary()
                        + ")：已启用 Windows Intel 核显/独显兼容保护（共享上下文互斥 + Flare2D Tier 2A/2B 兼容加速"
                        + " + Sprite VBO/" + persistLabel + " + " + detected.maxSafeAtlasTextureSize() + " 图集上限）");
            }
        } else {
            LOGGER.info("[SSOptimizer] 渲染线程 OpenGL 驱动 (" + detected.summary() + "，" + persistLabel + ")");
        }
    }

    /**
     * 返回当前主窗口像素缩放因子，供业务模块无需直接依赖 {@code mirror.Display}。
     */
    public static float displayPixelScaleFactor() {
        return Display.getPixelScaleFactor();
    }

    /**
     * 经桥接队列安全删除一个 OpenGL 纹理对象，供业务模块无需直接依赖 {@code mirror.GL11}。
     */
    public static void deleteTextureAsync(final int textureId) {
        if (textureId > 0) {
            GL11.glDeleteTextures(textureId);
        }
    }

    /**
     * 记录在渲染线程或共享上下文直接创建的 2D 纹理，避免业务模块引用 {@code GL_TEXTURE_2D}。
     */
    public static void onExecutedCreateTexture2d(final int textureId) {
        onExecutedCreateTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, textureId);
    }

    /**
     * 在渲染线程同步固定管线尾部颜色与可选纹理坐标，供与原版固定管线交错的现代绘制器调用，
     * 避免业务模块直接依赖 {@link LegacyFixedFunctionDraw}。
     */
    public static void syncLegacyTrailingVertexState(final byte r, final byte g, final byte b, final byte a,
                                                     final boolean updateTexCoord, final float u, final float v) {
        LegacyFixedFunctionDraw.color4ub(r, g, b, a);
        if (updateTexCoord) {
            LegacyFixedFunctionDraw.texCoord2f(u, v);
        }
        GlDispatch.onExternalGlStateChange();
    }

    private static final java.util.concurrent.atomic.AtomicInteger REJECT_REASON_LOGGED_MASK = new java.util.concurrent.atomic.AtomicInteger();

    private static @Nullable BlendMode rejectRecordingBlend(final RecordingContext ctx, final int reasonBit, final String detail) {
        if (!ctx.auxNative) {
            final int prev = REJECT_REASON_LOGGED_MASK.getAndUpdate(v -> v | reasonBit);
            if ((prev & reasonBit) == 0) {
                LOGGER.warn("[SSOptimizer] 现代标准 2D 前置状态检查拒绝（同因仅记录一次）：" + detail);
            }
        }
        return null;
    }

    /**
     * 诊断当前录制线程为何无法提交 Flare2D 自有绘制，返回可读的拒因文本供节流日志定位。
     */
    public static String diagnoseOwnedDrawRejection(final boolean requireTexture2dEnabled) {
        if (queue == null) {
            return "noQueue";
        }
        if (!isMainRecordingThread()) {
            return "notMainRecordingThread(" + Thread.currentThread().getName() + ")";
        }
        final RecordingContext ctx = recordingContext();
        if (ctx.auxNative) {
            return "auxNative";
        }
        if (ctx.isRecordingDisplayList()) {
            return "displayList";
        }
        if (ctx.vertexStream.hasOpenSegment()) {
            return "openPrimitive";
        }
        if (ctx.recordingRetainedList) {
            return "retainedList";
        }
        final SimulatedGlState sim = ctx.simulatedState;
        if (sim.fastCurrentProgram() != 0) {
            return "program=" + sim.fastCurrentProgram();
        }
        if (!sim.isProgramPipelineZeroFast()) {
            return "programPipeline=" + sim.getInteger(org.lwjgl.opengl.GL41.GL_PROGRAM_PIPELINE_BINDING);
        }
        if (!sim.isActiveTextureZeroFast()) {
            return "activeTexture=" + sim.getInteger(org.lwjgl.opengl.GL13.GL_ACTIVE_TEXTURE);
        }
        if (requireTexture2dEnabled) {
            if (!sim.isTexture2dEnabledFast()) {
                return "GL_TEXTURE_2D=" + sim.getBoolean(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
            }
            if (!sim.isTextureMatrixIdentity()) {
                return "textureMatrix!=identity";
            }
        }
        if (!sim.isFogDisabledFast()) {
            return "GL_FOG=" + sim.getBoolean(org.lwjgl.opengl.GL11.GL_FOG);
        }
        if (!sim.isLightingDisabledFast()) {
            return "GL_LIGHTING=" + sim.getBoolean(org.lwjgl.opengl.GL11.GL_LIGHTING);
        }
        if (!sim.areClipPlanesDisabledFast()) {
            return "GL_CLIP_PLANE";
        }
        if (!sim.areTexGenDisabledFast()) {
            return "GL_TEXTURE_GEN";
        }
        if (!sim.areNonZeroTexture2dDisabledFast()) {
            return "nonZeroTex2dEnabled";
        }
        if (!sim.isTexEnvDefaultFast()) {
            return "GL_TEXTURE_ENV!=default";
        }
        if (!sim.isPolygonModeFillFast()) {
            return "GL_POLYGON_MODE!=GL_FILL";
        }
        if (sim.alphaTestCompatibilityFast() < 0) {
            final Boolean alphaTest = sim.getBoolean(org.lwjgl.opengl.GL11.GL_ALPHA_TEST);
            if (alphaTest == null) {
                return "GL_ALPHA_TEST=null";
            }
            return "GL_ALPHA_TEST(func=" + sim.getInteger(org.lwjgl.opengl.GL11.GL_ALPHA_TEST_FUNC)
                    + ",ref=" + sim.getFloat(org.lwjgl.opengl.GL11.GL_ALPHA_TEST_REF) + ")";
        }
        if (!sim.isBlendEnableKnownFast()) {
            return "GL_BLEND=null";
        }
        if (sim.isBlendEnabledFast() && !sim.isBlendFuncAllValidFast()) {
            return "GL_BLEND_FUNC=unknown";
        }
        return "unknown";
    }

    /**
     * 在录制线程将已展开的 2D 纹理四边形提交到兼容顶点流。
     * 当现代录制前置检查不满足时供粒子批处理保留绘制输出；若上游遗留了未闭合的 {@code glBegin}，会先告警并闭合再提交。
     */
    public static void recordLegacyTexturedQuads(final FloatBuffer positions,
                                                 final FloatBuffer texCoords,
                                                 final ByteBuffer colors,
                                                 final int quadCount) {
        if (quadCount <= 0 || queue == null) {
            return;
        }
        final RecordingContext ctx = recordingContext();
        closeLeakedOpenPrimitiveIfNeeded(ctx, "recordLegacyTexturedQuads");
        final int vertexCount = Math.multiplyExact(quadCount, 4);
        GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
        try {
            for (int v = 0; v < vertexCount; v++) {
                final int cBase = v << 2;
                final int pBase = v << 1;
                GL11.glColor4ub(
                        colors.get(cBase),
                        colors.get(cBase + 1),
                        colors.get(cBase + 2),
                        colors.get(cBase + 3));
                GL11.glTexCoord2f(texCoords.get(pBase), texCoords.get(pBase + 1));
                GL11.glVertex2f(positions.get(pBase), positions.get(pBase + 1));
            }
        } finally {
            GL11.glEnd();
        }
    }

    /**
     * 在录制线程依据当前 {@link SimulatedGlState} 检查现代管线前置条件并构造兼容混合模式；
     * 若当前状态绑定了自定义程序、激活了非零纹理单元、开启了雾效/光照、使用了非单位纹理矩阵
     * 或不满足纹理启用条件，则返回 {@code null}。
     */
    public static @Nullable BlendMode resolveRecordingBlendMode(final boolean requireTexture2dEnabled) {
        return resolveRecordingBlendMode(requireTexture2dEnabled, false);
    }

    /**
     * 在录制线程依据当前 {@link SimulatedGlState} 检查现代管线前置条件并构造兼容混合模式；
     * 若当前状态绑定了自定义程序、激活了非零纹理单元、开启了雾效/光照、使用了非单位纹理矩阵
     * 或不满足纹理启用条件，则返回 {@code null}。
     *
     * @param allowUnknownBlendFunc 调用方会在后续显式覆写 {@code blendSrc/blendDst} 时设为 {@code true}，
     *                              允许当前旧的混合因子处于未知态时依然通过前置检查。
     */
    public static @Nullable BlendMode resolveRecordingBlendMode(final boolean requireTexture2dEnabled,
                                                                final boolean allowUnknownBlendFunc) {
        final RecordingContext ctx = recordingContext();
        final SimulatedGlState sim = ctx.simulatedState;
        if (sim.fastCurrentProgram() != 0) {
            return null;
        }
        if (!sim.isProgramPipelineZeroFast()) {
            return rejectRecordingBlend(ctx, 1 << 0,
                    "GL_PROGRAM_PIPELINE_BINDING=" + sim.getInteger(org.lwjgl.opengl.GL41.GL_PROGRAM_PIPELINE_BINDING));
        }
        if (!sim.isActiveTextureZeroFast()) {
            return rejectRecordingBlend(ctx, 1 << 1,
                    "GL_ACTIVE_TEXTURE=" + sim.getInteger(org.lwjgl.opengl.GL13.GL_ACTIVE_TEXTURE));
        }
        if (requireTexture2dEnabled) {
            if (!sim.isTexture2dEnabledFast()) {
                return rejectRecordingBlend(ctx, 1 << 2,
                        "GL_TEXTURE_2D=" + sim.getBoolean(org.lwjgl.opengl.GL11.GL_TEXTURE_2D));
            }
            if (!sim.isTextureMatrixIdentity()) {
                return rejectRecordingBlend(ctx, 1 << 3, "GL_TEXTURE_MATRIX 非单位矩阵或处于未知态");
            }
        }
        if (!sim.isFogDisabledFast()) {
            return rejectRecordingBlend(ctx, 1 << 4, "GL_FOG=" + sim.getBoolean(org.lwjgl.opengl.GL11.GL_FOG));
        }
        if (!sim.isLightingDisabledFast()) {
            return rejectRecordingBlend(ctx, 1 << 5, "GL_LIGHTING=" + sim.getBoolean(org.lwjgl.opengl.GL11.GL_LIGHTING));
        }
        if (!sim.areClipPlanesDisabledFast()) {
            return rejectRecordingBlend(ctx, 1 << 10, "GL_CLIP_PLANE 启用或处于未知态");
        }
        if (!sim.areTexGenDisabledFast()) {
            return rejectRecordingBlend(ctx, 1 << 11, "GL_TEXTURE_GEN 启用或处于未知态");
        }
        if (!sim.areNonZeroTexture2dDisabledFast()) {
            return rejectRecordingBlend(ctx, 1 << 12, "非零纹理单元 GL_TEXTURE_2D 启用或处于未知态");
        }
        if (!sim.isTexEnvDefaultFast()) {
            return rejectRecordingBlend(ctx, 1 << 13, "GL_TEXTURE_ENV 非默认或处于未知态");
        }
        if (!sim.isPolygonModeFillFast()) {
            return rejectRecordingBlend(ctx, 1 << 14, "GL_POLYGON_MODE 非 GL_FILL 或处于未知态");
        }
        if (sim.alphaTestCompatibilityFast() < 0) {
            final Boolean alphaTest = sim.getBoolean(org.lwjgl.opengl.GL11.GL_ALPHA_TEST);
            if (alphaTest == null) {
                return rejectRecordingBlend(ctx, 1 << 6, "GL_ALPHA_TEST=null");
            }
            return rejectRecordingBlend(ctx, 1 << 7,
                    "GL_ALPHA_TEST 启用且参数不兼容（func=" + sim.getInteger(org.lwjgl.opengl.GL11.GL_ALPHA_TEST_FUNC)
                            + ", ref=" + sim.getFloat(org.lwjgl.opengl.GL11.GL_ALPHA_TEST_REF) + "）");
        }
        if (!sim.isBlendEnableKnownFast()) {
            return rejectRecordingBlend(ctx, 1 << 8, "GL_BLEND=null");
        }
        if (!sim.isBlendEnabledFast()) {
            return BlendMode.DISABLED;
        }
        final int eqRgb;
        final int eqAlpha;
        if (sim.isBlendEquationAllValidFast()) {
            eqRgb = sim.blendEquationRgbFast();
            eqAlpha = sim.blendEquationAlphaFast();
        } else {
            eqRgb = BlendMode.INHERIT_EQUATION;
            eqAlpha = BlendMode.INHERIT_EQUATION;
        }
        if (!sim.isBlendFuncAllValidFast()) {
            if (!allowUnknownBlendFunc) {
                return rejectRecordingBlend(ctx, 1 << 9,
                        "GL_BLEND_FUNC 未知（srcRgb=" + sim.getInteger(org.lwjgl.opengl.GL14.GL_BLEND_SRC_RGB)
                                + ", dstRgb=" + sim.getInteger(org.lwjgl.opengl.GL14.GL_BLEND_DST_RGB)
                                + ", srcAlpha=" + sim.getInteger(org.lwjgl.opengl.GL14.GL_BLEND_SRC_ALPHA)
                                + ", dstAlpha=" + sim.getInteger(org.lwjgl.opengl.GL14.GL_BLEND_DST_ALPHA) + "）");
            }
            return cachedBlendMode(
                    org.lwjgl.opengl.GL11.GL_SRC_ALPHA, org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA,
                    org.lwjgl.opengl.GL11.GL_SRC_ALPHA, org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA,
                    eqRgb, eqAlpha);
        }
        return cachedBlendMode(
                sim.blendSrcRgbFast(), sim.blendDstRgbFast(),
                sim.blendSrcAlphaFast(), sim.blendDstAlphaFast(),
                eqRgb, eqAlpha);
    }

    private static BlendMode cachedBlendMode(final int srcRgb, final int dstRgb,
                                             final int srcAlpha, final int dstAlpha,
                                             final int eqRgb, final int eqAlpha) {
        if (srcRgb == srcAlpha && dstRgb == dstAlpha && eqRgb == eqAlpha) {
            if (srcRgb == org.lwjgl.opengl.GL11.GL_SRC_ALPHA) {
                if (dstRgb == org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA) {
                    if (eqRgb == org.lwjgl.opengl.GL14.GL_FUNC_ADD) {
                        return BlendMode.ALPHA;
                    }
                    if (eqRgb == org.lwjgl.opengl.GL14.GL_FUNC_REVERSE_SUBTRACT) {
                        return BlendMode.REVERSE_SUBTRACT_ALPHA;
                    }
                    if (eqRgb == BlendMode.INHERIT_EQUATION) {
                        return BlendMode.ALPHA_INHERIT_EQUATION;
                    }
                } else if (dstRgb == org.lwjgl.opengl.GL11.GL_ONE) {
                    if (eqRgb == org.lwjgl.opengl.GL14.GL_FUNC_ADD) {
                        return BlendMode.ADDITIVE;
                    }
                    if (eqRgb == org.lwjgl.opengl.GL14.GL_FUNC_REVERSE_SUBTRACT) {
                        return BlendMode.REVERSE_SUBTRACT_ADDITIVE;
                    }
                    if (eqRgb == BlendMode.INHERIT_EQUATION) {
                        return BlendMode.ADDITIVE_INHERIT_EQUATION;
                    }
                }
            } else if (srcRgb == org.lwjgl.opengl.GL11.GL_ONE
                    && dstRgb == org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA
                    && eqRgb == org.lwjgl.opengl.GL14.GL_FUNC_ADD) {
                return BlendMode.PREMULTIPLIED_ALPHA;
            }
        }
        return new BlendMode(true, srcRgb, dstRgb, srcAlpha, dstAlpha, eqRgb, eqAlpha);
    }

    /**
     * 返回当前录制线程上记录的 2D 纹理绑定 ID（当前激活纹理单元），未知时返回 0。
     */
    public static int currentRecordingTexture2d() {
        return recordingContext().simulatedState.currentTexture2dBindingFast();
    }

    /**
     * 返回当前录制线程上记录的 2D 纹理绑定 ID（当前激活纹理单元），状态未知时返回 -1。
     */
    public static int currentRecordingTexture2dOrUnknown() {
        return recordingContext().simulatedState.currentTexture2dBindingOrUnknownFast();
    }

    /**
     * 返回当前录制线程上是否开启了混合。
     */
    public static boolean isRecordingBlendEnabled() {
        return recordingContext().simulatedState.isBlendEnabledFast();
    }

    /**
     * 返回当前录制线程上是否开启了 2D 纹理采样。
     */
    public static boolean isRecordingTexture2dEnabled() {
        return recordingContext().simulatedState.isTexture2dEnabledFast();
    }

    /**
     * 返回当前录制线程上记录的深度遮罩、模板与裁剪是否未处于 Display List 编译期。
     */
    public static boolean isRecordingCompilingDisplayList() {
        return recordingContext().isRecordingDisplayList();
    }

    /**
     * 返回当前录制线程是否绑定了非默认 Draw Framebuffer 且关闭（或未知）了 Alpha 写入掩码。
     */
    public static boolean isRecordingNonDefaultFramebufferWithAlphaMaskDisabled() {
        return recordingContext().simulatedState.isNonDefaultFramebufferWithAlphaMaskDisabledFast();
    }

    public static void onSharedTextureCreated(final int texture) {
        if (texture <= 0) {
            return;
        }
        if (!isMainRecordingThread()) {
            SHARED_HANDLES.markAuxActivity();
        }
        SHARED_HANDLES.addTexture(texture);
    }

    public static void onSharedTextureTarget(final int target, final int texture) {
        if (texture <= 0) {
            return;
        }
        if (target == org.lwjgl.opengl.GL11.GL_TEXTURE_2D) {
            SHARED_HANDLES.markTexture2d(texture);
        } else {
            SHARED_HANDLES.markTextureNon2d(texture);
        }
    }

    public static boolean isSharedTexture2d(final int texture) {
        return SHARED_HANDLES.isTexture2d(texture);
    }

    public static void onSharedTextureDeleted(final int texture) {
        if (texture <= 0) {
            return;
        }
        if (!isMainRecordingThread()) {
            SHARED_HANDLES.markAuxActivity();
        }
        SHARED_HANDLES.removeTexture(texture);
    }

    public static boolean queryIsTexture(final int texture) {
        if (texture <= 0) {
            return false;
        }
        if (isMainRecordingThread()) {
            resyncSimulatedStateIfAuxDirty();
            if (SHARED_HANDLES.isTextureLive(texture)) {
                return true;
            }
            final SimulatedGlState sim = simulatedState();
            if (SHARED_HANDLES.wasTextureDeleted(texture)) {
                sim.onDeleteTexture(texture);
                return false;
            }
            if (sim.isTexture(texture)) {
                return true;
            }
            final long auxEpoch = RenderQueueImpl.auxSubmissionEpoch();
            final boolean hasCrossThreadActivity = auxEpoch != 0L || SHARED_HANDLES.hasAuxActivityObserved();
            if (!hasCrossThreadActivity || SHARED_HANDLES.isTextureKnownAbsent(texture, auxEpoch)) {
                return false;
            }
            final boolean authoritative = blockingGet(() -> org.lwjgl.opengl.GL11.glIsTexture(texture));
            if (authoritative) {
                SHARED_HANDLES.addTexture(texture);
                sim.onGenTexture(texture);
            } else {
                SHARED_HANDLES.markTextureAbsent(texture, auxEpoch);
            }
            return authoritative;
        }
        final boolean live = blockingGet(() -> org.lwjgl.opengl.GL11.glIsTexture(texture));
        if (live && !SHARED_HANDLES.wasTextureDeleted(texture)) {
            SHARED_HANDLES.addTexture(texture);
        }
        return live;
    }

    public static void onSharedProgramCreated(final int program) {
        if (program <= 0) {
            return;
        }
        if (!isMainRecordingThread()) {
            SHARED_HANDLES.markAuxActivity();
        }
        SHARED_HANDLES.addProgram(program);
    }

    public static void onSharedProgramDeleted(final int program) {
        if (program <= 0) {
            return;
        }
        if (!isMainRecordingThread()) {
            SHARED_HANDLES.markAuxActivity();
        }
        SHARED_HANDLES.removeProgram(program);
    }

    public static boolean queryIsProgram(final int program) {
        if (program <= 0) {
            return false;
        }
        if (isMainRecordingThread()) {
            resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = simulatedState();
            if (SHARED_HANDLES.isProgramLive(program)) {
                return true;
            }
            if (SHARED_HANDLES.wasProgramDeleted(program)) {
                sim.onDeleteProgram(program);
                return sim.isProgram(program);
            }
            if (sim.isProgram(program)) {
                return true;
            }
            final long auxEpoch = RenderQueueImpl.auxSubmissionEpoch();
            final boolean hasCrossThreadActivity = auxEpoch != 0L || SHARED_HANDLES.hasAuxActivityObserved();
            if (!hasCrossThreadActivity || SHARED_HANDLES.isProgramKnownAbsent(program, auxEpoch)) {
                return false;
            }
            final boolean authoritative = blockingGet(() -> org.lwjgl.opengl.GL20.glIsProgram(program));
            if (authoritative) {
                SHARED_HANDLES.addProgram(program);
                sim.onCreateProgram(program);
            } else {
                SHARED_HANDLES.markProgramAbsent(program, auxEpoch);
            }
            return authoritative;
        }
        final boolean live = blockingGet(() -> org.lwjgl.opengl.GL20.glIsProgram(program));
        if (live && !SHARED_HANDLES.wasProgramDeleted(program)) {
            SHARED_HANDLES.addProgram(program);
        }
        return live;
    }

    /**
     * 在录制线程同步 2D 纹理启用与混合状态到模拟队列，供与游戏原版交错的绘制边界保持兼容状态一致。
     */
    public static void recordLegacyTextureBlend(final boolean enableTexture2d,
                                                final boolean enableBlend,
                                                final @Nullable BlendFactor src,
                                                final @Nullable BlendFactor dst,
                                                final @Nullable BlendEquation eq) {
        if (enableTexture2d) {
            GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
        } else {
            GL11.glDisable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
        }
        if (enableBlend) {
            GL11.glEnable(org.lwjgl.opengl.GL11.GL_BLEND);
            if (src != null && dst != null) {
                GL11.glBlendFunc(src.glFactor(), dst.glFactor());
            }
            if (eq != null && eq != BlendEquation.INHERIT) {
                GL14.glBlendEquation(eq.glEquation());
            }
        } else {
            GL11.glDisable(org.lwjgl.opengl.GL11.GL_BLEND);
        }
    }

    /**
     * 在录制线程直接记录一条兼容性颜色更新，避免业务模块直接导入 {@code mirror.GL11}。
     */
    public static void recordColor4ub(final byte r, final byte g, final byte b, final byte a) {
        GL11.glColor4ub(r, g, b, a);
    }

    /**
     * 在录制线程记录一条兼容纹理绑定更新（单元 0）。
     */
    public static void recordBindTexture2d(final int textureId) {
        GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, textureId);
    }

    /**
     * 在录制线程记录一条兼容混合因子更新（支持游戏或第三方模组传入的任意 OpenGL 混合因子）。
     */
    public static void recordLegacyBlendFunc(final int srcFactor, final int dstFactor) {
        GL11.glBlendFunc(srcFactor, dstFactor);
    }

    /**
     * 在录制线程按固定管线兼容路径打开 {@code GL_QUADS} 图元。
     */
    public static void recordLegacyBeginQuads() {
        GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
    }

    /**
     * 在录制线程按固定管线兼容路径闭合当前打开的图元。
     */
    public static void recordLegacyEndQuads() {
        GL11.glEnd();
    }

    /**
     * 返回当前录制线程的兼容顶点流是否处于未闭合的 {@code glBegin} 图元中。
     */
    public static boolean hasOpenRecordingPrimitive() {
        return recordingContext().vertexStream.hasOpenSegment();
    }

    /**
     * 在录制线程压栈当前矩阵。
     */
    public static void recordPushMatrix() {
        GL11.glPushMatrix();
    }

    /**
     * 在录制线程弹栈当前矩阵。
     */
    public static void recordPopMatrix() {
        GL11.glPopMatrix();
    }

    /**
     * 在录制线程应用平移变换。
     */
    public static void recordTranslatef(final float x, final float y, final float z) {
        GL11.glTranslatef(x, y, z);
    }

    /**
     * 在录制线程关闭兼容域模板测试（用于与游戏原版 {@code ship.clipToBounds} 配套收尾）。
     */
    public static void recordDisableStencilTest() {
        GL11.glDisable(org.lwjgl.opengl.GL11.GL_STENCIL_TEST);
    }

    /**
     * 在录制线程临时进入模板值写 1 且带 Alpha 剔除的状态，用于包裹游戏原版
     * {@code ship.renderSlotCovers} 这类会继续发出兼容 GL 绘制的方法。
     */
    public static void recordStencilWriteOneBegin() {
        GL11.glEnable(org.lwjgl.opengl.GL11.GL_STENCIL_TEST);
        GL11.glEnable(org.lwjgl.opengl.GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(org.lwjgl.opengl.GL11.GL_NOTEQUAL, 0.0f);
        GL11.glStencilFunc(org.lwjgl.opengl.GL11.GL_NEVER, 1, 1);
        GL11.glStencilOp(org.lwjgl.opengl.GL11.GL_REPLACE,
                org.lwjgl.opengl.GL11.GL_REPLACE,
                org.lwjgl.opengl.GL11.GL_REPLACE);
    }

    /**
     * 退出由 {@link #recordStencilWriteOneBegin()} 开启的兼容域模板与 Alpha 测试状态。
     */
    public static void recordStencilWriteOneEnd() {
        GL11.glDisable(org.lwjgl.opengl.GL11.GL_ALPHA_TEST);
        GL11.glDisable(org.lwjgl.opengl.GL11.GL_STENCIL_TEST);
    }

    /**
     * 保存兼容域启用态、颜色缓冲（含混合/颜色掩码）与模板状态。
     */
    public static void recordLegacyDecalAttribPush() {
        GL11.glPushAttrib(org.lwjgl.opengl.GL11.GL_ENABLE_BIT
                | org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT
                | org.lwjgl.opengl.GL11.GL_STENCIL_BUFFER_BIT);
    }

    /**
     * 还原由 {@link #recordLegacyDecalAttribPush()} 保存的兼容域状态。
     */
    public static void recordLegacyDecalAttribPop() {
        GL11.glPopAttrib();
    }

    /**
     * 在录制线程更新兼容域颜色通道写入掩码。
     */
    public static void recordColorMask(final boolean red, final boolean green,
                                       final boolean blue, final boolean alpha) {
        GL11.glColorMask(red, green, blue, alpha);
    }

    /**
     * 在录制线程使用兼容顶点流清空当前局部坐标系 [-halfSize, halfSize] 区域内的模板值为 0。
     */
    public static void recordLegacyStencilClearSquare(final float halfSize) {
        GL11.glPushAttrib(org.lwjgl.opengl.GL11.GL_ENABLE_BIT
                | org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT
                | org.lwjgl.opengl.GL11.GL_STENCIL_BUFFER_BIT);
        try {
            GL11.glDisable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
            GL11.glDisable(org.lwjgl.opengl.GL11.GL_BLEND);
            GL11.glDisable(org.lwjgl.opengl.GL11.GL_ALPHA_TEST);
            GL11.glColorMask(false, false, false, false);
            GL11.glEnable(org.lwjgl.opengl.GL11.GL_STENCIL_TEST);
            GL11.glStencilMask(0xFF);
            GL11.glStencilFunc(org.lwjgl.opengl.GL11.GL_NEVER, 0, 1);
            GL11.glStencilOp(org.lwjgl.opengl.GL11.GL_REPLACE,
                    org.lwjgl.opengl.GL11.GL_REPLACE,
                    org.lwjgl.opengl.GL11.GL_REPLACE);
            GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
            try {
                GL11.glVertex2f(-halfSize, -halfSize);
                GL11.glVertex2f(-halfSize, halfSize);
                GL11.glVertex2f(halfSize, halfSize);
                GL11.glVertex2f(halfSize, -halfSize);
            } finally {
                GL11.glEnd();
            }
        } finally {
            GL11.glPopAttrib();
        }
    }

    /**
     * 在录制线程开启兼容域模板相等（值为 1）裁剪测试且不修改模板内容。
     */
    public static void recordStencilTestEqualOne() {
        GL11.glEnable(org.lwjgl.opengl.GL11.GL_STENCIL_TEST);
        GL11.glStencilFunc(org.lwjgl.opengl.GL11.GL_EQUAL, 1, 1);
        GL11.glStencilOp(org.lwjgl.opengl.GL11.GL_KEEP,
                org.lwjgl.opengl.GL11.GL_KEEP,
                org.lwjgl.opengl.GL11.GL_KEEP);
    }

    /**
     * 真实主上下文创建成功后调用；窗口显示模式通知不调用此方法。
     */
    public static void onRenderThreadGlContextReady() {
        resetMainGlContext();
        lastContextReadyAuxEpoch = RenderQueueImpl.auxSubmissionEpoch();
        if (!GlBridgeNativeRuntime.ensureQueueGlReady()) {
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
     * 上下文重建后认领主录制线程、复位状态仿真与执行侧簿记、清空旧上下文的 id stash，再通知全部监听器。
     * 调用方须先通过阻塞屏障排干渲染队列，保证渲染线程处于空闲无并发访问状态。
     */
    public static void onContextRecreated() {
        final RenderQueue q = queue;
        final RecordingContext ctx = recordingContext();
        final boolean onRenderThread = q != null && q.isRenderThread();
        if (q != null && !onRenderThread && !ctx.auxNative) {
            q.claimMainThread();
        }
        final long syncedAuxEpoch = lastContextReadyAuxEpoch;
        resetRecordingContextOnContextRecreated(ctx, q, onRenderThread, syncedAuxEpoch);
        final RecordingContext cachedMain = mainRecordingContext;
        if (onRenderThread && cachedMain != null && cachedMain != ctx) {
            resetRecordingContextOnContextRecreated(cachedMain, q, false, syncedAuxEpoch);
        }
        if (!ctx.auxNative && RenderQueueImpl.isMainThread()) {
            mainRecordingContext = ctx;
        }
        executedArrayBufferBinding = 0;
        clientAttribDepth = 0;
        resetAllIdStashes();
        SHARED_HANDLES.clear();
        EXECUTION_STATE.onContextRecreated();
        FLARE_HOST.onContextRecreated();
        VertexBatchCommand.onContextRecreated();
        GluSphereMeshCache.onContextRecreated();
        RetainedStreamCache.reset();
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

    private static void resetRecordingContextOnContextRecreated(final RecordingContext ctx,
                                                                final @Nullable RenderQueue q,
                                                                final boolean onRenderThread,
                                                                final long syncedAuxEpoch) {
        ctx.simulatedState.onContextRecreated();
        if (q != null && !onRenderThread) {
            ctx.dedupFrame = q.currentFrame();
        }
        ctx.stateDedup.invalidate();
        ctx.auxStateEpoch = syncedAuxEpoch;
        ctx.lastFlushedFrameSubmitSeq = -1L;
        ctx.lastFlushedCommitSeq = Integer.MIN_VALUE;
    }

    public static @Nullable RenderQueue installedQueue() {
        return queue;
    }

    /**
     * aux 线程簿记不含主线程状态流，只有主录制线程可直接读取仿真 getter。
     */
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

    public static void onExecutedUseProgram(final int program) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onUseProgram(program);
        }
    }

    public static void onExecutedBindProgramPipeline(final int pipeline) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onBindProgramPipeline(pipeline);
        }
    }

    public static void onExecutedActiveTexture(final int textureUnit) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onActiveTexture(textureUnit);
        }
    }

    public static void onExecutedMatrixMode(final int mode) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onMatrixMode(mode);
        }
    }

    public static void onExecutedMatrixLoadIdentity() {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onMatrixLoadIdentity();
        }
    }

    public static void onExecutedMatrixModified() {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onMatrixModified();
        }
    }

    public static void onExecutedPushMatrix() {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onPushMatrix();
        }
    }

    public static void onExecutedPopMatrix() {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onPopMatrix();
        }
    }

    public static void onExecutedEnable(final int cap) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onEnable(cap);
        }
    }

    public static void onExecutedDisable(final int cap) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onDisable(cap);
        }
    }

    public static void onExecutedCapUnknown(final int cap) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onCapUnknown(cap);
        }
    }

    public static void onExecutedBlendFunc(final int sfactor, final int dfactor) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onBlendFunc(sfactor, dfactor);
        }
    }

    public static void onExecutedBlendFuncSeparate(final int srcRgb, final int dstRgb, final int srcAlpha, final int dstAlpha) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
        }
    }

    public static void onExecutedBlendFuncUnknown() {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onBlendFuncUnknown();
        }
    }

    public static void onExecutedBlendEquation(final int mode) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onBlendEquation(mode);
        }
    }

    public static void onExecutedBlendEquationSeparate(final int modeRgb, final int modeAlpha) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onBlendEquationSeparate(modeRgb, modeAlpha);
        }
    }

    public static void onExecutedBlendEquationUnknown() {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onBlendEquationUnknown();
        }
    }

    public static void onExecutedColorMask(final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onColorMask(red, green, blue, alpha);
        }
    }

    public static void onExecutedColorMaskUnknown() {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onColorMaskUnknown();
        }
    }

    public static void onExecutedStencilFunc(final int func, final int ref, final int readMask) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onStencilFunc(func, ref, readMask);
        }
    }

    public static void onExecutedStencilOp(final int fail, final int depthFail, final int depthPass) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onStencilOp(fail, depthFail, depthPass);
        }
    }

    public static void onExecutedStencilMask(final int writeMask) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onStencilMask(writeMask);
        }
    }

    public static void onExecutedStencilFuncSeparate(final int face, final int func, final int ref, final int readMask) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onStencilFuncSeparate(face, func, ref, readMask);
        }
    }

    public static void onExecutedStencilOpSeparate(final int face, final int fail, final int depthFail, final int depthPass) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onStencilOpSeparate(face, fail, depthFail, depthPass);
        }
    }

    public static void onExecutedStencilMaskSeparate(final int face, final int writeMask) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onStencilMaskSeparate(face, writeMask);
        }
    }

    public static void onExecutedStencilParamsUnknown() {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onStencilParamsUnknown();
        }
    }

    public static void onExecutedClearStencil(final int value) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onClearStencil(value);
        }
    }

    public static void onExecutedAlphaFunc(final int func, final float ref) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onAlphaFunc(func, ref);
        }
    }

    public static void onExecutedTexEnv(final int target, final int pname, final int param) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onTexEnv(target, pname, param);
        }
    }

    public static void onExecutedTexEnvBuffer(final int target, final int pname) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onTexEnvBuffer(target, pname);
        }
    }

    public static void onExecutedPolygonMode(final int face, final int mode) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onPolygonMode(face, mode);
        }
    }

    public static void onExecutedBindVertexArray(final int vao) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onBindVertexArray(vao);
        }
    }

    public static void onExecutedDeleteVertexArray(final int vao) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onDeleteVertexArray(vao);
        }
    }

    public static void onExecutedBindElementArrayBuffer(final int buffer) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onBindElementArrayBuffer(buffer);
        }
    }

    public static void onExecutedBindGenericBuffer(final int target, final int buffer) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onBindGenericBuffer(target, buffer);
        }
    }

    public static void onExecutedDeleteBuffer(final int buffer) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onDeleteBuffer(buffer);
        }
    }

    public static void onExecutedBindFramebuffer(final int target, final int framebuffer) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onBindFramebuffer(target, framebuffer);
        }
    }

    public static void onExecutedDeleteFramebuffer(final int framebuffer) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onDeleteFramebuffer(framebuffer);
        }
    }

    public static void onExecutedBindTexture(final int target, final int texture) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onBindTexture(target, texture);
        }
    }

    public static void onExecutedCreateTexture(final int target, final int texture) {
        if (texture > 0) {
            SHARED_HANDLES.addTexture(texture);
        }
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onCreateTexture(target, texture);
        }
    }

    public static void onExecutedBindTextureUnit(final int unit, final int texture) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onBindTextureUnit(unit, texture);
        }
    }

    public static void onExecutedBindTextures(final int first, final int count, final IntBuffer textures) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onBindTextures(first, count, textures);
        }
    }

    public static void onExecutedDeleteTexture(final int texture) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onDeleteTexture(texture);
        }
    }

    public static void onExecutedPushAttrib(final int mask) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onPushAttrib(mask);
        }
    }

    public static void onExecutedPopAttrib() {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onPopAttrib();
        }
    }

    public static void onExecutedNewList(final int list, final int mode) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onNewList(list, mode);
        }
    }

    public static void onExecutedEndList() {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onEndList();
        }
    }

    public static void onExecutedDeleteLists(final int list, final int range) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onDeleteLists(list, range);
        }
    }

    public static void onExecutedListBase(final int base) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onListBase(base);
        }
    }

    public static void onExecutedCallList(final int list) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onCallList(list);
        }
    }

    public static void onExecutedCallLists(final ByteBuffer lists) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onCallLists(lists);
        }
    }

    public static void onExecutedCallLists(final ShortBuffer lists) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onCallLists(lists);
        }
    }

    public static void onExecutedCallLists(final IntBuffer lists) {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onCallLists(lists);
        }
    }

    public static void onExecutedUnknownExternalState() {
        if (isBookkeepingThread()) {
            EXECUTION_STATE.onUnknownExternalState();
        }
    }

    /**
     * 渲染线程 bind 命令更新绑定并记录溯源；净效果为零的恢复性绑定不得调用此方法。
     */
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

    /**
     * 栈满时与真实 GL 一样保持簿记不变。
     */
    public static void onExecutedPushClientAttrib(int mask) {
        if (!isBookkeepingThread() || clientAttribDepth >= CLIENT_ATTRIB_STACK_MAX) {
            return;
        }
        clientAttribMasks[clientAttribDepth] = mask;
        clientAttribArrayBuffer[clientAttribDepth] = executedArrayBufferBinding;
        clientAttribDepth++;
    }

    /**
     * 栈下溢时与真实 GL 一样保持簿记不变。
     */
    public static void onExecutedPopClientAttrib(String recordThread) {
        if (!isBookkeepingThread() || clientAttribDepth <= 0) {
            return;
        }
        final int mask = clientAttribMasks[--clientAttribDepth];
        if ((mask & org.lwjgl.opengl.GL11.GL_CLIENT_VERTEX_ARRAY_BIT) != 0) {
            executedArrayBufferBinding(clientAttribArrayBuffer[clientAttribDepth],
                    "GL11.glPopClientAttrib", recordThread);
            FLARE_HOST.stateTracker().invalidateLegacyClientActiveTextureUnit();
        }
    }

    public static void onExecutedClientActiveTexture(final int textureUnit) {
        if (isBookkeepingThread()) {
            FLARE_HOST.stateTracker().onLegacyClientActiveTexture(textureUnit);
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

    public static @Nullable String latestBindTraceForTesting() {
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
                                                   @Nullable SpscArrayQueue<byte[]> inbox) {
        return vertexStreamBuffers.acquire(minCapacity, inbox);
    }

    public static VertexStreamBufferPool vertexStreamBufferPool() {
        return vertexStreamBuffers;
    }

    /**
     * inbox 中的缓冲仍计入已借出数量，只有归还到全局池时才递减 inFlight。
     */
    public static void releaseVertexStreamBuffer(byte[] data,
                                                 @Nullable SpscArrayQueue<byte[]> returnTo) {
        if (returnTo == null || !returnTo.offer(data)) {
            vertexStreamBuffers.release(data);
        }
    }

    /**
     * 同一生产者线程内扩容替换旧缓冲时优先放回 L1 线程本地缓存，满时回退全局池。
     */
    public static void releaseVertexStreamBufferLocal(final byte[] data) {
        vertexStreamBuffers.releaseLocal(data);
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

    public interface SnapshotCommand { void execute(ByteBuffer snapshot); }

    /**
     * 录制时深拷贝源 buffer，命令执行结束后无论成败都归还快照。
     */
    public static void enqueueSnapshot(ByteBuffer src, SnapshotCommand command) {
        enqueueSnapshotCommand(pool.snapshotLease(src), command);
    }

    public static void enqueueSnapshot(DoubleBuffer src, SnapshotCommand command) {
        enqueueSnapshotCommand(pool.snapshotLease(src), command);
    }

    public static void enqueueSnapshot(FloatBuffer src, SnapshotCommand command) {
        enqueueSnapshotCommand(pool.snapshotLease(src), command);
    }

    public static void enqueueSnapshot(IntBuffer src, SnapshotCommand command) {
        enqueueSnapshotCommand(pool.snapshotLease(src), command);
    }

    public static void enqueueSnapshot(LongBuffer src, SnapshotCommand command) {
        enqueueSnapshotCommand(pool.snapshotLease(src), command);
    }

    public static void enqueueSnapshot(ShortBuffer src, SnapshotCommand command) {
        enqueueSnapshotCommand(pool.snapshotLease(src), command);
    }

    /**
     * 将未压缩 2D 纹理的绑定、过滤参数、像素解包状态与像素上传合并为单条渲染线程命令，
     * 避免多线程并发向渲染队列提交纹理时发生绑定交错。非主录制线程调用或
     * {@code restoreBinding} 为 {@code true} 时，渲染线程会在上传结束后还原进入前的纹理绑定；
     * 若在渲染线程直接调用，则先退出现代域并当场同步上传。
     */
    public static void enqueueTexture2dUpload(final int target,
                                              final int textureId,
                                              final String resourcePath,
                                              final int internalFormat,
                                              final int width,
                                              final int height,
                                              final int format,
                                              final int type,
                                              final int minFilter,
                                              final int magFilter,
                                              final boolean generateMipmaps,
                                              final ByteBuffer pixels,
                                              final boolean restoreBinding) {
        if (textureId <= 0) {
            throw new IllegalArgumentException("纹理句柄非法: path=" + resourcePath + ", textureId=" + textureId);
        }
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("纹理尺寸非法: path=" + resourcePath + ", size=" + width + "x" + height);
        }
        java.util.Objects.requireNonNull(pixels, "pixels");

        final boolean onRenderThread = queue != null && queue.isRenderThread();
        final boolean mainThread = !onRenderThread && isMainRecordingThread();
        final boolean effectiveRestoreBinding = onRenderThread ? restoreBinding : (restoreBinding || !mainThread);
        final int bindingPname = resolveRequiredBindingPname(target, effectiveRestoreBinding, resourcePath);

        onSharedTextureCreated(textureId);
        if (onRenderThread) {
            if (FLARE_HOST.replaySession().hasActiveRenderPass()) {
                throw new IllegalStateException("[SSOptimizer] 渲染线程处于活动 RenderPass 内，禁止直接上传纹理: " + resourcePath);
            }
            FLARE_HOST.replaySession().ensureLegacy();
            if (pixels.isDirect()) {
                executeTexture2dUploadOnGlThread(
                        target, textureId, resourcePath, internalFormat, width, height, format, type,
                        minFilter, magFilter, generateMipmaps, pixels.slice(), bindingPname);
            } else {
                try (DirectBufferLease lease = DirectBufferPool.global().borrow(pixels.remaining())) {
                    final ByteBuffer direct = lease.buffer();
                    direct.put(pixels.slice());
                    direct.flip();
                    executeTexture2dUploadOnGlThread(
                            target, textureId, resourcePath, internalFormat, width, height, format, type,
                            minFilter, magFilter, generateMipmaps, direct, bindingPname);
                }
            }
            return;
        }

        enqueueSnapshot(pixels, snapshot -> executeTexture2dUploadOnGlThread(
                target, textureId, resourcePath, internalFormat, width, height, format, type,
                minFilter, magFilter, generateMipmaps, snapshot, bindingPname));

        recordAtomicTextureUploadState(mainThread, bindingPname != 0, target, textureId, internalFormat, width, height);
    }

    /**
     * 将压缩纹理的绑定与整条 mip 链封装为单条异步渲染线程命令上传，在渲染线程本地保护并恢复
     * {@code GL_PIXEL_UNPACK_BUFFER}、先上传全部层级校验无驱动错误后再更新采样与 mip 参数。
     * 非主录制线程调用或 {@code restoreBinding} 为 {@code true} 时，渲染线程会在上传结束后
     * 还原进入前的纹理绑定；若在渲染线程直接调用，则先退出现代域并当场同步上传。
     */
    public static void enqueueCompressedTextureUpload(final int target,
                                                      final int textureId,
                                                      final String resourcePath,
                                                      final int minFilter,
                                                      final int magFilter,
                                                      final int internalFormat,
                                                      final int[] levelWidths,
                                                      final int[] levelHeights,
                                                      final int[] levelOffsets,
                                                      final int[] levelLengths,
                                                      final byte[] rawData,
                                                      final int dataOffset,
                                                      final int dataLength,
                                                      final boolean restoreBinding) {
        enqueueCompressedTextureUpload(
                target, textureId, resourcePath, minFilter, magFilter, internalFormat,
                levelWidths, levelHeights, levelOffsets, levelLengths,
                rawData, dataOffset, dataLength, restoreBinding, null);
    }

    public static void enqueueCompressedTextureUpload(final int target,
                                                      final int textureId,
                                                      final String resourcePath,
                                                      final int minFilter,
                                                      final int magFilter,
                                                      final int internalFormat,
                                                      final int[] levelWidths,
                                                      final int[] levelHeights,
                                                      final int[] levelOffsets,
                                                      final int[] levelLengths,
                                                      final byte[] rawData,
                                                      final int dataOffset,
                                                      final int dataLength,
                                                      final boolean restoreBinding,
                                                      final @Nullable Runnable onComplete) {
        if (textureId <= 0) {
            throw new IllegalArgumentException("压缩纹理句柄非法: path=" + resourcePath + ", textureId=" + textureId);
        }
        java.util.Objects.requireNonNull(levelWidths, "levelWidths");
        java.util.Objects.requireNonNull(levelHeights, "levelHeights");
        java.util.Objects.requireNonNull(levelOffsets, "levelOffsets");
        java.util.Objects.requireNonNull(levelLengths, "levelLengths");
        java.util.Objects.requireNonNull(rawData, "rawData");
        if (dataOffset < 0 || dataLength < 0 || dataOffset > rawData.length - dataLength) {
            throw new IllegalArgumentException("压缩纹理数据区越界: path=" + resourcePath
                    + ", dataOffset=" + dataOffset + ", dataLength=" + dataLength
                    + ", rawLength=" + rawData.length);
        }
        final int[] widths = levelWidths.clone();
        final int[] heights = levelHeights.clone();
        final int[] offsets = levelOffsets.clone();
        final int[] lengths = levelLengths.clone();
        final int levelCount = widths.length;
        if (levelCount == 0) {
            throw new IllegalArgumentException("压缩纹理至少需要 1 个 mip 层级: " + resourcePath);
        }
        if (heights.length != levelCount
                || offsets.length != levelCount
                || lengths.length != levelCount) {
            throw new IllegalArgumentException("压缩纹理 mip 元数据数组长度不一致: " + resourcePath);
        }
        for (int level = 0; level < levelCount; level++) {
            if (widths[level] <= 0 || heights[level] <= 0) {
                throw new IllegalArgumentException("压缩纹理 mip 尺寸非法: path=" + resourcePath
                        + ", level=" + level + ", size=" + widths[level] + "x" + heights[level]);
            }
            final int offset = offsets[level];
            final int length = lengths[level];
            if (offset < 0 || length < 0 || offset > dataLength - length) {
                throw new IllegalArgumentException("压缩纹理 mip 数据窗口越界: path=" + resourcePath
                        + ", level=" + level + ", offset=" + offset + ", length=" + length
                        + ", dataLength=" + dataLength);
            }
        }

        final boolean onRenderThread = queue != null && queue.isRenderThread();
        final boolean mainThread = !onRenderThread && isMainRecordingThread();
        final boolean effectiveRestoreBinding = onRenderThread ? restoreBinding : (restoreBinding || !mainThread);
        final int bindingPname = resolveRequiredBindingPname(target, effectiveRestoreBinding, resourcePath);

        onSharedTextureCreated(textureId);
        if (onRenderThread) {
            if (FLARE_HOST.replaySession().hasActiveRenderPass()) {
                throw new IllegalStateException("[SSOptimizer] 渲染线程处于活动 RenderPass 内，禁止直接上传压缩纹理: " + resourcePath);
            }
            FLARE_HOST.replaySession().ensureLegacy();
            try (DirectBufferLease lease = DirectBufferPool.global().borrow(dataLength)) {
                final ByteBuffer direct = lease.buffer();
                direct.put(rawData, dataOffset, dataLength);
                direct.flip();
                executeCompressedTextureUploadOnGlThread(
                        target, textureId, resourcePath, minFilter, magFilter, internalFormat,
                        widths, heights, offsets, lengths, levelCount, direct, bindingPname);
            } finally {
                if (onComplete != null) {
                    onComplete.run();
                }
            }
            return;
        }

        enqueueSnapshotCommand(
                pool.snapshotLease(ByteBuffer.wrap(rawData, dataOffset, dataLength)),
                snapshot -> executeCompressedTextureUploadOnGlThread(
                        target, textureId, resourcePath, minFilter, magFilter, internalFormat,
                        widths, heights, offsets, lengths, levelCount, snapshot, bindingPname),
                onComplete);

        recordAtomicTextureUploadState(
                mainThread, bindingPname != 0, target, textureId, internalFormat, widths[0], heights[0]);
    }

    private static void executeTexture2dUploadOnGlThread(final int target,
                                                         final int textureId,
                                                         final String resourcePath,
                                                         final int internalFormat,
                                                         final int width,
                                                         final int height,
                                                         final int format,
                                                         final int type,
                                                         final int minFilter,
                                                         final int magFilter,
                                                         final boolean generateMipmaps,
                                                         final ByteBuffer pixels,
                                                         final int bindingPname) {
        final org.lwjgl.opengl.ContextCapabilities caps = org.lwjgl.opengl.GLContext.getCapabilities();
        drainStaleGlErrors(resourcePath);

        final int prevBinding = bindingPname != 0 ? org.lwjgl.opengl.GL11.glGetInteger(bindingPname) : 0;
        final boolean pboSupported = caps != null && caps.OpenGL15
                && (caps.OpenGL21 || caps.GL_ARB_pixel_buffer_object);
        final int prevPbo = pboSupported
                ? org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL21.GL_PIXEL_UNPACK_BUFFER_BINDING)
                : 0;
        final int prevRowLength = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_UNPACK_ROW_LENGTH);
        final int prevSkipRows = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_UNPACK_SKIP_ROWS);
        final int prevSkipPixels = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_UNPACK_SKIP_PIXELS);
        final int prevAlignment = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_UNPACK_ALIGNMENT);

        boolean boundTarget = false;
        boolean unboundPbo = false;
        try {
            org.lwjgl.opengl.GL11.glBindTexture(target, textureId);
            boundTarget = true;
            if (prevPbo != 0) {
                org.lwjgl.opengl.GL15.glBindBuffer(org.lwjgl.opengl.GL21.GL_PIXEL_UNPACK_BUFFER, 0);
                unboundPbo = true;
            }
            if (prevRowLength != 0) {
                org.lwjgl.opengl.GL11.glPixelStorei(org.lwjgl.opengl.GL11.GL_UNPACK_ROW_LENGTH, 0);
            }
            if (prevSkipRows != 0) {
                org.lwjgl.opengl.GL11.glPixelStorei(org.lwjgl.opengl.GL11.GL_UNPACK_SKIP_ROWS, 0);
            }
            if (prevSkipPixels != 0) {
                org.lwjgl.opengl.GL11.glPixelStorei(org.lwjgl.opengl.GL11.GL_UNPACK_SKIP_PIXELS, 0);
            }
            if (prevAlignment != 1) {
                org.lwjgl.opengl.GL11.glPixelStorei(org.lwjgl.opengl.GL11.GL_UNPACK_ALIGNMENT, 1);
            }
            org.lwjgl.opengl.GL11.glTexParameteri(target, org.lwjgl.opengl.GL11.GL_TEXTURE_MIN_FILTER, minFilter);
            org.lwjgl.opengl.GL11.glTexParameteri(target, org.lwjgl.opengl.GL11.GL_TEXTURE_MAG_FILTER, magFilter);
            if (caps != null && caps.OpenGL14) {
                org.lwjgl.opengl.GL11.glTexParameteri(
                        target,
                        org.lwjgl.opengl.GL14.GL_GENERATE_MIPMAP,
                        generateMipmaps ? org.lwjgl.opengl.GL11.GL_TRUE : org.lwjgl.opengl.GL11.GL_FALSE);
            }
            org.lwjgl.opengl.GL11.glTexImage2D(
                    target, 0, internalFormat, width, height, 0, format, type, pixels);
            final int err = org.lwjgl.opengl.GL11.glGetError();
            if (err != org.lwjgl.opengl.GL11.GL_NO_ERROR) {
                LOGGER.warn("[SSOptimizer] 纹理上传失败：path=" + resourcePath
                        + ", target=0x" + Integer.toHexString(target)
                        + ", textureId=" + textureId
                        + ", size=" + width + "x" + height
                        + ", internalFormat=0x" + Integer.toHexString(internalFormat)
                        + ", format=0x" + Integer.toHexString(format)
                        + ", type=0x" + Integer.toHexString(type)
                        + ", glError=0x" + Integer.toHexString(err));
            }
        } finally {
            if (prevRowLength != 0) {
                org.lwjgl.opengl.GL11.glPixelStorei(org.lwjgl.opengl.GL11.GL_UNPACK_ROW_LENGTH, prevRowLength);
            }
            if (prevSkipRows != 0) {
                org.lwjgl.opengl.GL11.glPixelStorei(org.lwjgl.opengl.GL11.GL_UNPACK_SKIP_ROWS, prevSkipRows);
            }
            if (prevSkipPixels != 0) {
                org.lwjgl.opengl.GL11.glPixelStorei(org.lwjgl.opengl.GL11.GL_UNPACK_SKIP_PIXELS, prevSkipPixels);
            }
            if (prevAlignment != 1) {
                org.lwjgl.opengl.GL11.glPixelStorei(org.lwjgl.opengl.GL11.GL_UNPACK_ALIGNMENT, prevAlignment);
            }
            if (unboundPbo) {
                org.lwjgl.opengl.GL15.glBindBuffer(org.lwjgl.opengl.GL21.GL_PIXEL_UNPACK_BUFFER, prevPbo);
            }
            if (boundTarget) {
                if (bindingPname != 0) {
                    if (prevBinding != textureId) {
                        org.lwjgl.opengl.GL11.glBindTexture(target, prevBinding);
                    }
                } else {
                    onExecutedBindTexture(target, textureId);
                }
            }
        }
    }

    private static void executeCompressedTextureUploadOnGlThread(final int target,
                                                                 final int textureId,
                                                                 final String resourcePath,
                                                                 final int minFilter,
                                                                 final int magFilter,
                                                                 final int internalFormat,
                                                                 final int[] widths,
                                                                 final int[] heights,
                                                                 final int[] offsets,
                                                                 final int[] lengths,
                                                                 final int levelCount,
                                                                 final ByteBuffer data,
                                                                 final int bindingPname) {
        final org.lwjgl.opengl.ContextCapabilities caps = org.lwjgl.opengl.GLContext.getCapabilities();
        drainStaleGlErrors(resourcePath);

        final int prevBinding = bindingPname != 0 ? org.lwjgl.opengl.GL11.glGetInteger(bindingPname) : 0;
        final boolean pboSupported = caps != null && caps.OpenGL15
                && (caps.OpenGL21 || caps.GL_ARB_pixel_buffer_object);
        final int prevPbo = pboSupported
                ? org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL21.GL_PIXEL_UNPACK_BUFFER_BINDING)
                : 0;

        boolean boundTarget = false;
        boolean unboundPbo = false;
        try {
            org.lwjgl.opengl.GL11.glBindTexture(target, textureId);
            boundTarget = true;
            if (prevPbo != 0) {
                org.lwjgl.opengl.GL15.glBindBuffer(org.lwjgl.opengl.GL21.GL_PIXEL_UNPACK_BUFFER, 0);
                unboundPbo = true;
            }
            for (int level = 0; level < levelCount; level++) {
                final ByteBuffer window = data.duplicate();
                final int offset = offsets[level];
                window.position(offset);
                window.limit(offset + lengths[level]);
                org.lwjgl.opengl.GL13.glCompressedTexImage2D(
                        target, level, internalFormat, widths[level], heights[level], 0, window);
            }
            final int err = org.lwjgl.opengl.GL11.glGetError();
            if (err != org.lwjgl.opengl.GL11.GL_NO_ERROR) {
                LOGGER.warn("[SSOptimizer] 压缩纹理上传失败：path=" + resourcePath
                        + ", target=0x" + Integer.toHexString(target)
                        + ", textureId=" + textureId
                        + ", levels=" + levelCount
                        + ", baseSize=" + widths[0] + "x" + heights[0]
                        + ", internalFormat=0x" + Integer.toHexString(internalFormat)
                        + ", glError=0x" + Integer.toHexString(err));
                return;
            }
            org.lwjgl.opengl.GL11.glTexParameteri(target, org.lwjgl.opengl.GL11.GL_TEXTURE_MIN_FILTER, minFilter);
            org.lwjgl.opengl.GL11.glTexParameteri(target, org.lwjgl.opengl.GL11.GL_TEXTURE_MAG_FILTER, magFilter);
            if (caps != null && caps.OpenGL14) {
                org.lwjgl.opengl.GL11.glTexParameteri(
                        target, org.lwjgl.opengl.GL14.GL_GENERATE_MIPMAP, org.lwjgl.opengl.GL11.GL_FALSE);
            }
            if (caps != null && caps.OpenGL12) {
                org.lwjgl.opengl.GL11.glTexParameteri(target, org.lwjgl.opengl.GL12.GL_TEXTURE_BASE_LEVEL, 0);
                org.lwjgl.opengl.GL11.glTexParameteri(
                        target, org.lwjgl.opengl.GL12.GL_TEXTURE_MAX_LEVEL, levelCount - 1);
            }
        } finally {
            if (unboundPbo) {
                org.lwjgl.opengl.GL15.glBindBuffer(org.lwjgl.opengl.GL21.GL_PIXEL_UNPACK_BUFFER, prevPbo);
            }
            if (boundTarget) {
                if (bindingPname != 0) {
                    if (prevBinding != textureId) {
                        org.lwjgl.opengl.GL11.glBindTexture(target, prevBinding);
                    }
                } else {
                    onExecutedBindTexture(target, textureId);
                }
            }
        }
    }

    private static int resolveRequiredBindingPname(final int target,
                                                   final boolean restoreBinding,
                                                   final String resourcePath) {
        if (!restoreBinding) {
            return 0;
        }
        final int bindingPname = textureBindingPname(target);
        if (bindingPname == 0) {
            throw new IllegalArgumentException("不支持自动恢复绑定的纹理目标: target=0x"
                    + Integer.toHexString(target) + ", path=" + resourcePath);
        }
        return bindingPname;
    }

    private static int textureBindingPname(final int target) {
        return switch (target) {
            case org.lwjgl.opengl.GL11.GL_TEXTURE_2D -> org.lwjgl.opengl.GL11.GL_TEXTURE_BINDING_2D;
            case org.lwjgl.opengl.GL11.GL_TEXTURE_1D -> org.lwjgl.opengl.GL11.GL_TEXTURE_BINDING_1D;
            case org.lwjgl.opengl.GL12.GL_TEXTURE_3D -> org.lwjgl.opengl.GL12.GL_TEXTURE_BINDING_3D;
            case org.lwjgl.opengl.GL13.GL_TEXTURE_CUBE_MAP -> org.lwjgl.opengl.GL13.GL_TEXTURE_BINDING_CUBE_MAP;
            case org.lwjgl.opengl.GL30.GL_TEXTURE_1D_ARRAY -> org.lwjgl.opengl.GL30.GL_TEXTURE_BINDING_1D_ARRAY;
            case org.lwjgl.opengl.GL30.GL_TEXTURE_2D_ARRAY -> org.lwjgl.opengl.GL30.GL_TEXTURE_BINDING_2D_ARRAY;
            case org.lwjgl.opengl.GL31.GL_TEXTURE_RECTANGLE -> org.lwjgl.opengl.GL31.GL_TEXTURE_BINDING_RECTANGLE;
            default -> 0;
        };
    }

    private static void drainStaleGlErrors(final String resourcePath) {
        for (int i = 0; i < 16; i++) {
            final int stale = org.lwjgl.opengl.GL11.glGetError();
            if (stale == org.lwjgl.opengl.GL11.GL_NO_ERROR) {
                break;
            }
            LOGGER.debug("[SSOptimizer] 上传纹理前检测到上游遗留 GL 错误：path=" + resourcePath
                    + ", glError=0x" + Integer.toHexString(stale));
        }
    }

    private static void recordAtomicTextureUploadState(final boolean mainThread,
                                                       final boolean restoredBinding,
                                                       final int target,
                                                       final int textureId,
                                                       final int internalFormat,
                                                       final int width,
                                                       final int height) {
        onSharedTextureTarget(target, textureId);
        if (!mainThread) {
            return;
        }
        final RecordingContext ctx = recordingContext();
        final SimulatedGlState sim = ctx.simulatedState;
        if (restoredBinding) {
            if (!ctx.isRecordingDisplayList() && target == org.lwjgl.opengl.GL11.GL_TEXTURE_2D) {
                sim.onDirectTextureUploaded(textureId, internalFormat, width, height);
            }
            return;
        }
        sim.onBindTexture(target, textureId);
        sim.onTexImage2D(target, 0, internalFormat, width, height);
        ctx.stateDedup.invalidateActiveTex2d();
    }

    private static void enqueueSnapshotCommand(final DirectBufferLease lease, final SnapshotCommand command) {
        enqueueSnapshotCommand(lease, command, null);
    }

    private static void enqueueSnapshotCommand(final DirectBufferLease lease,
                                               final SnapshotCommand command,
                                               final @Nullable Runnable onComplete) {
        try {
            enqueue(new SnapshotGlCommand(lease, command, onComplete));
        } catch (RuntimeException | Error failure) {
            lease.close();
            if (onComplete != null) {
                try {
                    onComplete.run();
                } catch (RuntimeException | Error cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            throw failure;
        }
    }

    private static final class SnapshotGlCommand implements DiscardableGlCommand {

        private @Nullable DirectBufferLease lease;
        private final SnapshotCommand       command;

        private @Nullable Runnable onComplete;

        private SnapshotGlCommand(final DirectBufferLease lease,
                                  final SnapshotCommand command,
                                  final @Nullable Runnable onComplete) {
            this.lease = lease;
            this.command = command;
            this.onComplete = onComplete;
        }

        @Override
        public void execute() {
            final DirectBufferLease active = this.lease;
            final Runnable finish = this.onComplete;
            this.lease = null;
            this.onComplete = null;
            if (active == null) {
                return;
            }
            try {
                command.execute(active.buffer());
            } finally {
                active.close();
                if (finish != null) {
                    finish.run();
                }
            }
        }

        @Override
        public void discard() {
            final DirectBufferLease active = this.lease;
            final Runnable finish = this.onComplete;
            this.lease = null;
            this.onComplete = null;
            try {
                if (active != null) {
                    active.close();
                }
            } finally {
                if (finish != null) {
                    finish.run();
                }
            }
        }

    }

}
