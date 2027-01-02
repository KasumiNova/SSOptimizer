package github.kasuminova.stride;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Stride 调度器的轻量观测关联上下文，为跨模块调用方提供当前活动批次 ID。
 * 零外部依赖，仅包含单调原子序列与线程本地批次槽。
 */
public final class StrideTelemetryContext {

    public static final long MISSING_ID = -1L;

    private static final AtomicInteger     SCHEDULER_ID_SEQ = new AtomicInteger(1);
    private static final AtomicLong        BATCH_ID_SEQ     = new AtomicLong(1L);
    private static final ThreadLocal<Long> CURRENT_BATCH_ID = ThreadLocal.withInitial(() -> MISSING_ID);

    private StrideTelemetryContext() {
    }

    static int nextSchedulerId() {
        return SCHEDULER_ID_SEQ.getAndIncrement();
    }

    static long nextBatchId() {
        return BATCH_ID_SEQ.getAndIncrement();
    }

    /**
     * 返回当前线程正在参与或分发的 Stride 批次 ID；无活动批次时返回 {@link #MISSING_ID}。
     */
    public static long currentBatchId() {
        final Long id = CURRENT_BATCH_ID.get();
        return id != null ? id : MISSING_ID;
    }

    static long pushBatchId(final long batchId) {
        final long previous = currentBatchId();
        CURRENT_BATCH_ID.set(batchId);
        return previous;
    }

    static void popBatchId(final long previous) {
        if (previous == MISSING_ID) {
            CURRENT_BATCH_ID.remove();
        } else {
            CURRENT_BATCH_ID.set(previous);
        }
    }

}
