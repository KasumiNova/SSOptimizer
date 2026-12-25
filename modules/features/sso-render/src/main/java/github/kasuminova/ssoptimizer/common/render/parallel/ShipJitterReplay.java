package github.kasuminova.ssoptimizer.common.render.parallel;

import com.fs.graphics.util.GLListManager;
import com.fs.graphics.util.GLListManager.GLListToken;
import github.kasuminova.ssoptimizer.bridge.batch.VertexStream;
import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.state.RecordingContext;
import github.kasuminova.ssoptimizer.common.render.queue.RenderQueue;

/**
 * 替代 {@code Ship} jitter 渲染中局部一次性 {@link GLListManager} 显示列表的线程私有录播器。
 * 将首次绘制生成的 {@link VertexStream} 原始字节段缓存在方法局部令牌中，后续偏移副本直接字节拷贝重放，
 * 既消除每帧 OpenGL Display List 编译销毁开销，又使 jitter 舰船可安全参与多线程并行录制。
 */
public final class ShipJitterReplay {
    static final class CapturedJitterToken extends GLListToken {
        byte[] bytes;
        boolean uncacheable;

        CapturedJitterToken() {
            super(-1);
        }
    }

    private ShipJitterReplay() {
    }

    public static boolean isRecordingJitter() {
        if (BridgeSupport.installedQueue() == null) {
            return false;
        }
        return BridgeSupport.recordingContext().recordingJitterCapture;
    }

    public static boolean callList(final GLListToken token) {
        final RecordingContext ctx = eligibleContext();
        if (ctx == null) {
            return GLListManager.callList(token);
        }
        if (token instanceof CapturedJitterToken captured
                && !captured.uncacheable
                && captured.bytes != null
                && captured.bytes.length > 0) {
            final VertexStream stream = ctx.vertexStream;
            stream.appendRawBytes(captured.bytes, captured.bytes.length);
            ctx.stateDedup.invalidate();
            if (stream.length() >= BridgeSupport.deferredGlEndThresholdBytes) {
                BridgeSupport.flushVertexStream(ctx);
            }
            return true;
        }
        return false;
    }

    public static GLListToken beginList() {
        final RecordingContext ctx = eligibleContext();
        if (ctx == null) {
            return GLListManager.beginList();
        }
        // 捕获段必须自包含全部状态指令，禁止依赖捕获前已有的 shadow state 省略首条状态设置。
        ctx.stateDedup.invalidate();
        final CapturedJitterToken token = new CapturedJitterToken();
        ctx.recordingJitterCapture = true;
        ctx.jitterCaptureStartPos = ctx.vertexStream.length();
        ctx.jitterCaptureUncacheable = ctx.vertexStream.hasOpenSegment();
        ctx.activeJitterToken = token;
        return token;
    }

    public static void endList() {
        final RenderQueue queue = BridgeSupport.installedQueue();
        if (queue == null || queue.isRenderThread()) {
            GLListManager.endList();
            return;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        if (!ctx.recordingJitterCapture) {
            GLListManager.endList();
            return;
        }
        final Object rawToken = ctx.activeJitterToken;
        ctx.recordingJitterCapture = false;
        ctx.activeJitterToken = null;
        if (rawToken instanceof CapturedJitterToken token) {
            final VertexStream stream = ctx.vertexStream;
            if (!ctx.jitterCaptureUncacheable
                    && !stream.hasOpenSegment()
                    && stream.length() > ctx.jitterCaptureStartPos) {
                token.bytes = stream.copyRange(ctx.jitterCaptureStartPos, stream.length());
            } else {
                token.uncacheable = true;
            }
        }
        ctx.jitterCaptureStartPos = 0;
        ctx.jitterCaptureUncacheable = false;
        ctx.stateDedup.invalidate();
    }

    /** 防止抖动渲染体内抛出异常时滞留 recordingJitterCapture 标志。 */
    public static void clearIncompleteCaptureIfActive() {
        final RenderQueue queue = BridgeSupport.installedQueue();
        if (queue == null || queue.isRenderThread()) {
            return;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        if (ctx.recordingJitterCapture) {
            ctx.recordingJitterCapture = false;
            ctx.jitterCaptureStartPos = 0;
            ctx.jitterCaptureUncacheable = false;
            ctx.activeJitterToken = null;
            ctx.stateDedup.invalidate();
        }
    }

    private static RecordingContext eligibleContext() {
        final RenderQueue queue = BridgeSupport.installedQueue();
        if (queue == null || queue.isRenderThread() || GLListManager.buildingList) {
            return null;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        if (ctx.auxNative || ctx.isRecordingDisplayList() || BridgeSupport.isCompilingDisplayList()) {
            return null;
        }
        return ctx;
    }
}
