package github.kasuminova.ssoptimizer.bridge.state;

import github.kasuminova.ssoptimizer.bridge.batch.VertexBatchCommand;
import com.fs.graphics.util.GLListManager;
import github.kasuminova.ssoptimizer.util.buffer.BufferSnapshotPool;
import github.kasuminova.ssoptimizer.common.render.queue.DiscardableGlCommand;
import github.kasuminova.ssoptimizer.common.render.queue.GlCommand;
import github.kasuminova.ssoptimizer.common.render.queue.ProbeSiteCommand;
import github.kasuminova.ssoptimizer.common.render.queue.RenderQueue;
import github.kasuminova.ssoptimizer.common.runtime.RenderThreadMode;
import org.apache.log4j.Logger;

import java.util.concurrent.Callable;

public final class GlDispatch {
    private static final Logger LOGGER = Logger.getLogger(GlDispatch.class);
    private static final boolean RENDER_THREAD_ENABLED = RenderThreadMode.isEnabled();

    public static final int STATE_IMPACT_NONE = 0;
    public static final int STATE_IMPACT_TEXTURE_2D = 1 << 0;
    public static final int STATE_IMPACT_BLEND = 1 << 1;
    public static final int STATE_IMPACT_BLEND_FUNC = 1 << 2;
    public static final int STATE_IMPACT_ACTIVE_TEX_2D = 1 << 3;
    public static final int STATE_IMPACT_COLOR_MASK = 1 << 4;
    public static final int STATE_IMPACT_MATRIX_MODE = 1 << 5;
    public static final int STATE_IMPACT_ALL = -1;

    private GlDispatch() {
    }

    /** 接管命令参数快照；提交失败时立即归还。默认保守清空全部录制侧状态去重缓存。 */
    public static void submit(final GlCommand command) {
        submit(command, STATE_IMPACT_ALL);
    }

    /** 接管命令参数快照并按 stateInvalidationMask 精确失效录制侧状态去重槽位。 */
    public static void submit(final GlCommand command, final int stateInvalidationMask) {
        try {
            BridgeSupport.submitWithStateImpact(command, stateInvalidationMask);
        } catch (RuntimeException | Error failure) {
            if (ProbeSiteCommand.unwrap(command) instanceof DiscardableGlCommand owned) {
                try {
                    owned.discard();
                } catch (RuntimeException | Error discardFailure) {
                    if (discardFailure != failure) {
                        failure.addSuppressed(discardFailure);
                    }
                    LOGGER.error("[SSOptimizer] 归还未提交的 GL 命令资源失败", discardFailure);
                }
            }
            throw failure;
        }
    }

    /** 专用绘制命令允许在主线程普通录制段或并行次级切片录制段提交。 */
    public static boolean canSubmitOwnedDraw() {
        if (!RENDER_THREAD_ENABLED || BridgeSupport.installedQueue() == null) {
            return false;
        }
        final RecordingContext context = BridgeSupport.recordingContext();
        if (context.sliceRecorder == null && !BridgeSupport.isMainRecordingThread()) {
            return false;
        }
        return !context.auxNative && !context.isRecordingDisplayList() && !context.vertexStream.hasOpenSegment()
                && !GLListManager.buildingList;
    }

    /** 归还当前绘制引用的资源前，将已录制顶点加入渲染队列。 */
    public static void flushRecordedVertices() {
        BridgeSupport.flushVertexStream();
    }

    /** 非渲染线程调用会先提交当前录制帧并阻塞等待结果，渲染线程调用则直接执行。 */
    public static <T> T allocate(final Callable<T> resourceTask) {
        return BridgeSupport.blockingGetResource(resourceTask);
    }

    /** 队列未安装时返回 false。 */
    public static boolean isRenderThread() {
        final RenderQueue queue = BridgeSupport.installedQueue();
        return queue != null && queue.isRenderThread();
    }

    public static boolean isMainRecordingThread() {
        return BridgeSupport.isMainRecordingThread();
    }

    /** 回调线程不定且必须线程安全；单个监听器异常不影响其他监听器。 */
    public static void registerContextRecreatedListener(final Runnable listener) {
        BridgeSupport.registerContextRecreatedListener(listener);
    }

    public static BufferSnapshotPool snapshotPool() {
        return BridgeSupport.snapshotPool();
    }

    /** native 等绕过合并器的 GL 调用后必须调用，仅渲染线程可用。 */
    public static void onExternalGlStateChange() {
        VertexBatchCommand.onExternalGlStateChange();
    }
}
