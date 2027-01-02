package github.kasuminova.flare2d.bridge.opengl.telemetry;

import org.jspecify.annotations.Nullable;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 渲染桥接层与上层观测模块之间的无业务依赖关联上下文。
 * 上层通过绑定当前逻辑帧 ID、等待汇总汇入回调与驱动信息回调衔接事件关系，避免反向依赖。
 */
public final class FlareTelemetryContext {

    public static final long MISSING_ID = -1L;

    @FunctionalInterface
    public interface WaitTotalSink { void recordWait(String ownerKind, long ownerId, long threadKey, String reason, long exclusiveNs); }

    @FunctionalInterface
    public interface DriverInfoSink {

        void onDriverProbed(String glVendor,
                            String glRenderer,
                            String glVersion,
                            String flareTier,
                            String driverProfile,
                            boolean sharedContextLockActive,
                            String renderThreadPriority);

    }

    private static final AtomicInteger     QUEUE_ID_SEQ      = new AtomicInteger(1);
    private static final AtomicLong        SUBMISSION_ID_SEQ = new AtomicLong(1L);
    private static final ThreadLocal<Long> CURRENT_FRAME_ID  = ThreadLocal.withInitial(() -> MISSING_ID);

    private static volatile @Nullable WaitTotalSink  waitTotalSink;
    private static volatile @Nullable DriverInfoSink driverInfoSink;

    /**
     * 仅在平台渲染线程读写，标记当前正在回放的提交 ID，供 Display.presentOnRenderThread 关联。
     */
    private static long activeReplaySubmissionId = MISSING_ID;

    private FlareTelemetryContext() {
    }

    public static int nextQueueId() {
        return QUEUE_ID_SEQ.getAndIncrement();
    }

    public static long nextSubmissionId() {
        return SUBMISSION_ID_SEQ.getAndIncrement();
    }

    public static void setCurrentFrameId(final long frameId) {
        if (frameId == MISSING_ID) {
            CURRENT_FRAME_ID.remove();
        } else {
            CURRENT_FRAME_ID.set(frameId);
        }
    }

    public static long currentFrameId() {
        final Long id = CURRENT_FRAME_ID.get();
        return id != null ? id : MISSING_ID;
    }

    public static void setActiveReplaySubmissionId(final long submissionId) {
        activeReplaySubmissionId = submissionId;
    }

    public static long activeReplaySubmissionId() {
        return activeReplaySubmissionId;
    }

    public static void setWaitTotalSink(final @Nullable WaitTotalSink sink) {
        waitTotalSink = sink;
    }

    public static void setDriverInfoSink(final @Nullable DriverInfoSink sink) {
        driverInfoSink = sink;
    }

    public static void notifyDriverProbed(final @Nullable String glVendor,
                                          final @Nullable String glRenderer,
                                          final @Nullable String glVersion,
                                          final @Nullable String flareTier,
                                          final @Nullable String driverProfile,
                                          final boolean sharedContextLockActive,
                                          final @Nullable String renderThreadPriority) {
        final DriverInfoSink sink = driverInfoSink;
        if (sink != null) {
            sink.onDriverProbed(
                    glVendor != null ? glVendor : "",
                    glRenderer != null ? glRenderer : "",
                    glVersion != null ? glVersion : "",
                    flareTier != null ? flareTier : "UNKNOWN",
                    driverProfile != null ? driverProfile : "UNKNOWN",
                    sharedContextLockActive,
                    renderThreadPriority != null ? renderThreadPriority : ""
            );
        }
    }

    public static void recordWaitTotal(final String ownerKind,
                                       final long ownerId,
                                       final String reason,
                                       final long exclusiveNs) {
        if (exclusiveNs <= 0L) {
            return;
        }
        final WaitTotalSink sink = waitTotalSink;
        if (sink != null) {
            sink.recordWait(ownerKind, ownerId, Thread.currentThread().threadId(), reason, exclusiveNs);
        }
    }

}
