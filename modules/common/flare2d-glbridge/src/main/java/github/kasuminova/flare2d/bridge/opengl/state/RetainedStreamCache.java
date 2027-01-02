package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.bridge.opengl.batch.VertexStream;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderQueue;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 基于不可变 {@link VertexStream} 字节切片的软件保留列表缓存。
 * 按上下文纪元、纹理删除纪元与帧龄自动失效，供上层游戏列表适配器复用。
 */
public final class RetainedStreamCache {

    public static final int TEXTURED_LIST_MAX_AGE_FRAMES = 60;

    private static final List<Runnable> RESET_LISTENERS = new CopyOnWriteArrayList<>();

    private static volatile int listEpoch         = 1;
    private static volatile int texturedListEpoch = 1;
    private static volatile int frameSeq          = 1;

    public static final class Entry {

        final int    epoch;
        final int    texturedEpoch;
        final int    createdFrame;
        volatile int lastUsedFrame;

        volatile byte @Nullable [] bytes;

        volatile boolean uncacheable;

        boolean mutatesState;
        boolean mutatesMatrices;
        boolean embedsTextures;
        int     spriteCount;

        VertexStream.@Nullable RetainedSideEffects sideEffects;

        Entry(final int epoch, final int texturedEpoch, final int createdFrame) {
            this.epoch = epoch;
            this.texturedEpoch = texturedEpoch;
            this.createdFrame = createdFrame;
            this.lastUsedFrame = createdFrame;
        }

        public void invalidate() {
            this.uncacheable = true;
            this.bytes = null;
        }

    }

    private RetainedStreamCache() {
    }

    public static void registerResetListener(final Runnable listener) {
        Objects.requireNonNull(listener, "listener");
        if (!RESET_LISTENERS.contains(listener)) {
            RESET_LISTENERS.add(listener);
        }
    }

    public static boolean isRecording() {
        final RenderQueue queue = BridgeSupport.installedQueue();
        if (queue == null || queue.isRenderThread()) {
            return false;
        }
        return BridgeSupport.recordingContext().recordingRetainedList;
    }

    public static boolean isMainRecordingContext(final RecordingContext ctx) {
        return !ctx.auxNative && BridgeSupport.isMainRecordingThread();
    }

    public static @Nullable Entry beginCapture(final @Nullable Runnable onMainFlagSet) {
        final RenderQueue queue = BridgeSupport.installedQueue();
        if (queue == null || queue.isRenderThread()) {
            return null;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        if (ctx.recordingRetainedList) {
            throw new IllegalStateException("禁止嵌套录制保留流列表");
        }
        if (ctx.auxNative || ctx.isRecordingDisplayList() || BridgeSupport.isCompilingDisplayList()) {
            return null;
        }
        ctx.stateDedup.invalidate();
        final Entry entry = new Entry(listEpoch, texturedListEpoch, frameSeq);
        final VertexStream stream = ctx.vertexStream;
        ctx.recordingRetainedList = true;
        ctx.retainedListStartPos = stream.length();
        ctx.retainedListStartStateSeq = stream.stateOpSeq();
        ctx.retainedListStartMatrixSeq = stream.matrixOpSeq();
        ctx.retainedListStartTexSeq = stream.textureOpSeq();
        ctx.retainedListStartSpriteCount = stream.spriteCount();
        ctx.retainedListUncacheable = stream.hasOpenSegment();
        ctx.activeRetainedListToken = entry;
        if (onMainFlagSet != null && isMainRecordingContext(ctx)) {
            onMainFlagSet.run();
        }
        return entry;
    }

    public static void endCapture(final @Nullable Runnable onMainFlagClear) {
        final RenderQueue queue = BridgeSupport.installedQueue();
        if (queue == null || queue.isRenderThread()) {
            return;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        if (!ctx.recordingRetainedList) {
            if (onMainFlagClear != null && isMainRecordingContext(ctx) && !ctx.isRecordingDisplayList()) {
                onMainFlagClear.run();
            }
            return;
        }
        final Object rawEntry = ctx.activeRetainedListToken;
        ctx.recordingRetainedList = false;
        ctx.activeRetainedListToken = null;
        if (onMainFlagClear != null && isMainRecordingContext(ctx)) {
            onMainFlagClear.run();
        }
        boolean invalidateAfter = true;
        if (rawEntry instanceof Entry entry) {
            final VertexStream stream = ctx.vertexStream;
            if (!ctx.retainedListUncacheable
                    && !stream.hasOpenSegment()
                    && stream.length() > ctx.retainedListStartPos) {
                final boolean mutatesState = stream.stateOpSeq() != ctx.retainedListStartStateSeq;
                entry.mutatesState = mutatesState;
                entry.mutatesMatrices = stream.matrixOpSeq() != ctx.retainedListStartMatrixSeq;
                entry.embedsTextures = stream.textureOpSeq() != ctx.retainedListStartTexSeq;
                entry.spriteCount = Math.max(0, stream.spriteCount() - ctx.retainedListStartSpriteCount);
                final byte[] captured = stream.copyRange(ctx.retainedListStartPos, stream.length());
                entry.sideEffects = VertexStream.scanRetainedSideEffects(
                        captured, captured.length, GlCapRegistry::bitIndexOf);
                // volatile bytes 最后发布，保证工作线程读到非空字节数组时能看到完整元数据。
                entry.bytes = captured;
                invalidateAfter = mutatesState;
            } else {
                entry.uncacheable = true;
            }
        }
        clearCaptureFields(ctx);
        if (invalidateAfter) {
            ctx.stateDedup.invalidate();
        }
    }

    public static boolean replay(final @Nullable Entry entry) {
        if (entry == null) {
            return false;
        }
        final byte[] bytes = entry.bytes;
        if (entry.uncacheable || bytes == null || bytes.length == 0) {
            return false;
        }
        if (entry.epoch != listEpoch) {
            entry.invalidate();
            return false;
        }
        final int curFrame = frameSeq;
        if (entry.embedsTextures) {
            if (entry.texturedEpoch != texturedListEpoch
                    || (curFrame - entry.lastUsedFrame) > 1
                    || (curFrame - entry.createdFrame) >= TEXTURED_LIST_MAX_AGE_FRAMES) {
                entry.invalidate();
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
        if (entry.lastUsedFrame != curFrame) {
            entry.lastUsedFrame = curFrame;
        }
        final VertexStream stream = ctx.vertexStream;
        stream.appendRawBytes(
                bytes, bytes.length, entry.mutatesState, entry.mutatesMatrices, entry.embedsTextures, entry.spriteCount);
        if (entry.mutatesState || entry.mutatesMatrices) {
            ctx.stateDedup.invalidate();
            if (entry.sideEffects != null) {
                ctx.simulatedState.invalidateAfterRetainedListReplay(entry.sideEffects);
            } else {
                ctx.simulatedState.invalidateAfterRetainedListReplay(
                        entry.mutatesState, entry.mutatesMatrices, entry.embedsTextures);
            }
        }
        if (stream.length() >= BridgeSupport.deferredGlEndThresholdBytes) {
            BridgeSupport.flushVertexStream(ctx);
        }
        return true;
    }

    public static void invalidate(final @Nullable Entry entry) {
        if (entry != null) {
            entry.invalidate();
        }
    }

    public static void nextFrame(final @Nullable Runnable onMainFlagClear) {
        frameSeq++;
        clearIncompleteCaptureIfActive(onMainFlagClear);
    }

    public static void reset() {
        listEpoch++;
        texturedListEpoch++;
        frameSeq++;
        for (final Runnable listener : RESET_LISTENERS) {
            listener.run();
        }
        clearIncompleteCaptureIfActive(null);
    }

    public static void invalidateTextured() {
        texturedListEpoch++;
    }

    public static void clearIncompleteCaptureIfActive(final @Nullable Runnable onMainFlagClear) {
        final RenderQueue queue = BridgeSupport.installedQueue();
        if (queue == null || queue.isRenderThread()) {
            return;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        if (ctx.recordingRetainedList) {
            if (ctx.activeRetainedListToken instanceof Entry entry) {
                entry.invalidate();
            }
            ctx.recordingRetainedList = false;
            ctx.activeRetainedListToken = null;
            clearCaptureFields(ctx);
            if (onMainFlagClear != null && isMainRecordingContext(ctx)) {
                onMainFlagClear.run();
            }
            ctx.stateDedup.invalidate();
        }
    }

    private static void clearCaptureFields(final RecordingContext ctx) {
        ctx.retainedListStartPos = 0;
        ctx.retainedListStartStateSeq = 0;
        ctx.retainedListStartMatrixSeq = 0;
        ctx.retainedListStartTexSeq = 0;
        ctx.retainedListStartSpriteCount = 0;
        ctx.retainedListUncacheable = false;
    }

}
