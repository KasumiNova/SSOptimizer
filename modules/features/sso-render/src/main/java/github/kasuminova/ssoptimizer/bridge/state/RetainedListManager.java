package github.kasuminova.ssoptimizer.bridge.state;

import com.fs.graphics.util.GLListManager;
import com.fs.graphics.util.GLListManager.GLListToken;
import github.kasuminova.ssoptimizer.bridge.batch.VertexStream;
import github.kasuminova.ssoptimizer.common.render.queue.RenderQueue;

/**
 * 以不可变 {@link VertexStream} 字节切片替代传统 {@link GLListManager} OpenGL Display List。
 * 无需向驱动提交 {@code glGenLists}/{@code glNewList}/{@code glCallList}，也无需每帧复制全局集合清理失效句柄：
 * 令牌随宿主对象被 GC 回收，含纹理的列表按帧龄与纹理删除纪元自动失效，纯几何列表可在多个工作线程间无锁并发重放。
 */
public final class RetainedListManager {
    /** 含纹理引用的长寿命 UI 列表定期重建一次，保证纹理常驻管理器更新最近使用帧。 */
    static final int TEXTURED_LIST_MAX_AGE_FRAMES = 60;

    private static volatile int listEpoch = 1;
    private static volatile int texturedListEpoch = 1;
    private static volatile int frameSeq = 1;

    static final class RetainedListToken extends GLListToken {
        final int epoch;
        final int texturedEpoch;
        final int createdFrame;
        volatile int lastUsedFrame;
        volatile byte[] bytes;
        volatile boolean uncacheable;
        boolean mutatesState;
        boolean mutatesMatrices;
        boolean embedsTextures;
        int spriteCount;

        RetainedListToken(final int epoch, final int texturedEpoch, final int createdFrame) {
            super(-1);
            this.epoch = epoch;
            this.texturedEpoch = texturedEpoch;
            this.createdFrame = createdFrame;
            this.lastUsedFrame = createdFrame;
        }

        void invalidate() {
            this.uncacheable = true;
            this.bytes = null;
        }
    }

    private RetainedListManager() {
    }

    public static boolean isRecordingList() {
        final RenderQueue queue = BridgeSupport.installedQueue();
        if (queue == null) {
            return GLListManager.buildingList;
        }
        if (queue.isRenderThread()) {
            return false;
        }
        return BridgeSupport.recordingContext().recordingRetainedList;
    }

    public static GLListToken beginList() {
        if (GLListManager.suspend) {
            return null;
        }
        final RenderQueue queue = BridgeSupport.installedQueue();
        if (queue == null || queue.isRenderThread()) {
            return null;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        if (ctx.recordingRetainedList) {
            throw new RuntimeException("Can't create nested lists using GLListManager");
        }
        if (ctx.auxNative || ctx.isRecordingDisplayList() || BridgeSupport.isCompilingDisplayList()) {
            return null;
        }
        // 捕获片段必须自包含全部状态指令，禁止依赖捕获前的 shadow state 省略首条状态设置。
        ctx.stateDedup.invalidate();
        final RetainedListToken token = new RetainedListToken(listEpoch, texturedListEpoch, frameSeq);
        final VertexStream stream = ctx.vertexStream;
        ctx.recordingRetainedList = true;
        ctx.retainedListStartPos = stream.length();
        ctx.retainedListStartStateSeq = stream.stateOpSeq();
        ctx.retainedListStartMatrixSeq = stream.matrixOpSeq();
        ctx.retainedListStartTexSeq = stream.textureOpSeq();
        ctx.retainedListStartSpriteCount = stream.spriteCount();
        ctx.retainedListUncacheable = stream.hasOpenSegment();
        ctx.activeRetainedListToken = token;
        if (shouldMirrorGlobalBuildingFlag(ctx)) {
            GLListManager.buildingList = true;
        }
        return token;
    }

    public static void endList() {
        if (GLListManager.suspend) {
            return;
        }
        final RenderQueue queue = BridgeSupport.installedQueue();
        if (queue == null || queue.isRenderThread()) {
            return;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        if (!ctx.recordingRetainedList) {
            if (shouldMirrorGlobalBuildingFlag(ctx) && !ctx.isRecordingDisplayList()) {
                GLListManager.buildingList = false;
            }
            return;
        }
        final Object rawToken = ctx.activeRetainedListToken;
        ctx.recordingRetainedList = false;
        ctx.activeRetainedListToken = null;
        if (shouldMirrorGlobalBuildingFlag(ctx)) {
            GLListManager.buildingList = false;
        }
        boolean invalidateAfter = true;
        if (rawToken instanceof RetainedListToken token) {
            final VertexStream stream = ctx.vertexStream;
            if (!ctx.retainedListUncacheable
                    && !stream.hasOpenSegment()
                    && stream.length() > ctx.retainedListStartPos) {
                final boolean mutatesState = stream.stateOpSeq() != ctx.retainedListStartStateSeq;
                token.mutatesState = mutatesState;
                token.mutatesMatrices = stream.matrixOpSeq() != ctx.retainedListStartMatrixSeq;
                token.embedsTextures = stream.textureOpSeq() != ctx.retainedListStartTexSeq;
                token.spriteCount = Math.max(0, stream.spriteCount() - ctx.retainedListStartSpriteCount);
                // volatile bytes 最后发布，保证工作线程读到非空字节数组时能看到完整元数据。
                token.bytes = stream.copyRange(ctx.retainedListStartPos, stream.length());
                invalidateAfter = mutatesState;
            } else {
                token.uncacheable = true;
            }
        }
        ctx.retainedListStartPos = 0;
        ctx.retainedListStartStateSeq = 0;
        ctx.retainedListStartMatrixSeq = 0;
        ctx.retainedListStartTexSeq = 0;
        ctx.retainedListStartSpriteCount = 0;
        ctx.retainedListUncacheable = false;
        if (invalidateAfter) {
            ctx.stateDedup.invalidate();
        }
    }

    public static boolean callList(final GLListToken rawToken) {
        if (GLListManager.suspend || !(rawToken instanceof RetainedListToken token)) {
            return false;
        }
        final byte[] bytes = token.bytes;
        if (token.uncacheable || bytes == null || bytes.length == 0) {
            return false;
        }
        if (token.epoch != listEpoch) {
            token.invalidate();
            return false;
        }
        final int curFrame = frameSeq;
        if (token.embedsTextures) {
            if (token.texturedEpoch != texturedListEpoch
                    || (curFrame - token.lastUsedFrame) > 1
                    || (curFrame - token.createdFrame) >= TEXTURED_LIST_MAX_AGE_FRAMES) {
                token.invalidate();
                return false;
            }
        }
        final RenderQueue queue = BridgeSupport.installedQueue();
        if (queue == null || queue.isRenderThread()) {
            return false;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        if (ctx.auxNative || ctx.isRecordingDisplayList() || BridgeSupport.isCompilingDisplayList()) {
            return false;
        }
        if (token.lastUsedFrame != curFrame) {
            token.lastUsedFrame = curFrame;
        }
        final VertexStream stream = ctx.vertexStream;
        stream.appendRawBytes(
                bytes, bytes.length, token.mutatesState, token.mutatesMatrices, token.embedsTextures, token.spriteCount);
        if (token.mutatesState || token.mutatesMatrices) {
            ctx.stateDedup.invalidate();
            ctx.simulatedState.invalidateAfterRetainedListReplay(
                    token.mutatesState, token.mutatesMatrices, token.embedsTextures);
        }
        if (stream.length() >= BridgeSupport.deferredGlEndThresholdBytes) {
            BridgeSupport.flushVertexStream(ctx);
        }
        return true;
    }

    public static void invalidateList(final GLListToken rawToken) {
        if (rawToken instanceof RetainedListToken token) {
            token.invalidate();
        }
    }

    public static void nextFrame() {
        frameSeq++;
        clearIncompleteCaptureIfActive();
    }

    public static void reset() {
        listEpoch++;
        texturedListEpoch++;
        frameSeq++;
        GLListManager.buildingList = false;
        clearIncompleteCaptureIfActive();
    }

    /** 任意纹理被删除或驱逐后立即失效含纹理的缓存列表，避免回放过期纹理 ID。 */
    public static void invalidateTexturedLists() {
        texturedListEpoch++;
    }

    /** 防止录制体内抛出异常时滞留 recordingRetainedList 标志。 */
    public static void clearIncompleteCaptureIfActive() {
        final RenderQueue queue = BridgeSupport.installedQueue();
        if (queue == null || queue.isRenderThread()) {
            return;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        if (ctx.recordingRetainedList) {
            if (ctx.activeRetainedListToken instanceof RetainedListToken token) {
                token.invalidate();
            }
            ctx.recordingRetainedList = false;
            ctx.retainedListStartPos = 0;
            ctx.retainedListStartStateSeq = 0;
            ctx.retainedListStartMatrixSeq = 0;
            ctx.retainedListStartTexSeq = 0;
            ctx.retainedListStartSpriteCount = 0;
            ctx.retainedListUncacheable = false;
            ctx.activeRetainedListToken = null;
            if (shouldMirrorGlobalBuildingFlag(ctx)) {
                GLListManager.buildingList = false;
            }
            ctx.stateDedup.invalidate();
        }
    }

    /** 仅主录制线程镜像原版静态标志（如舰队列表中的 Ship.render 贴花次序），隔离辅助线程与并行工作线程。 */
    private static boolean shouldMirrorGlobalBuildingFlag(final RecordingContext ctx) {
        return ctx.sliceRecorder == null && !ctx.auxNative && BridgeSupport.isMainRecordingThread();
    }
}
