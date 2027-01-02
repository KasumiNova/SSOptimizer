package github.kasuminova.stride;

import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * 按调用点标签累加 Stride 批次指标的固定容量聚合表。
 *
 * <p>热路径通过扁平数组线性查找编译期常量标签（先按引用相等比对，再按值比对），不分配临时对象；
 * 超过容量上限的动态标签统一归入 {@link #OVERFLOW_TAG}，避免标签基数无限增长。
 */
final class StrideTagSummaryTable {

    static final int    MAX_TAGS     = 64;
    static final String OVERFLOW_TAG = "overflow";

    static final int SMALL_BATCH_TASK_THRESHOLD = 4;
    static final int AUTO_FLUSH_BATCH_THRESHOLD = 512;

    @FunctionalInterface
    interface EntryConsumer {

        void accept(String tag, int batchCount, long totalTasks, long totalDurationNs, long maxDurationNs, int smallBatchCount);

    }

    private final Object accLock   = new Object();
    private final Object drainLock = new Object();

    private final @Nullable String[] tags = new @Nullable String[MAX_TAGS];

    private final int[]  batchCounts      = new int[MAX_TAGS];
    private final long[] totalTasks       = new long[MAX_TAGS];
    private final long[] totalDurationNs  = new long[MAX_TAGS];
    private final long[] maxDurationNs    = new long[MAX_TAGS];
    private final int[]  smallBatchCounts = new int[MAX_TAGS];

    private int size;
    private int pendingBatches;

    private volatile boolean nonEmpty;

    private final @Nullable String[] drainTags = new @Nullable String[MAX_TAGS];

    private final int[]  drainBatchCounts      = new int[MAX_TAGS];
    private final long[] drainTotalTasks       = new long[MAX_TAGS];
    private final long[] drainTotalDurationNs  = new long[MAX_TAGS];
    private final long[] drainMaxDurationNs    = new long[MAX_TAGS];
    private final int[]  drainSmallBatchCounts = new int[MAX_TAGS];

    static String normalizeTag(final @Nullable String tag) {
        if (tag == null || tag.isEmpty()) {
            return JobScheduler.UNTAGGED;
        }
        return tag;
    }

    /**
     * 记录一次实际派发的批次，返回是否达到自动刷出阈值。
     */
    boolean record(final @Nullable String tag, final int taskCount, final long durationNs) {
        final String resolved = normalizeTag(tag);
        final long safeDuration = Math.max(0L, durationNs);
        final int safeTasks = Math.max(0, taskCount);
        final int smallInc = safeTasks <= SMALL_BATCH_TASK_THRESHOLD ? 1 : 0;
        synchronized (accLock) {
            final int slot = findOrCreateSlotLocked(resolved);
            batchCounts[slot]++;
            totalTasks[slot] += safeTasks;
            totalDurationNs[slot] += safeDuration;
            if (safeDuration > maxDurationNs[slot]) {
                maxDurationNs[slot] = safeDuration;
            }
            smallBatchCounts[slot] += smallInc;
            pendingBatches++;
            nonEmpty = true;
            return pendingBatches >= AUTO_FLUSH_BATCH_THRESHOLD;
        }
    }

    /**
     * 原子排空全部已累加桶，并在释放累加锁后逐项交给 {@code consumer} 发射事件。
     *
     * @return 本次实际刷出的标签桶数量
     */
    int drain(final EntryConsumer consumer) {
        synchronized (drainLock) {
            final int count;
            synchronized (accLock) {
                if (size == 0) {
                    return 0;
                }
                count = size;
                System.arraycopy(tags, 0, drainTags, 0, count);
                System.arraycopy(batchCounts, 0, drainBatchCounts, 0, count);
                System.arraycopy(totalTasks, 0, drainTotalTasks, 0, count);
                System.arraycopy(totalDurationNs, 0, drainTotalDurationNs, 0, count);
                System.arraycopy(maxDurationNs, 0, drainMaxDurationNs, 0, count);
                System.arraycopy(smallBatchCounts, 0, drainSmallBatchCounts, 0, count);
                for (int i = 0; i < count; i++) {
                    tags[i] = null;
                    batchCounts[i] = 0;
                    totalTasks[i] = 0L;
                    totalDurationNs[i] = 0L;
                    maxDurationNs[i] = 0L;
                    smallBatchCounts[i] = 0;
                }
                size = 0;
                pendingBatches = 0;
                nonEmpty = false;
            }
            try {
                for (int i = 0; i < count; i++) {
                    consumer.accept(
                            Objects.requireNonNull(drainTags[i]),
                            drainBatchCounts[i],
                            drainTotalTasks[i],
                            drainTotalDurationNs[i],
                            drainMaxDurationNs[i],
                            drainSmallBatchCounts[i]
                    );
                }
            } finally {
                for (int i = 0; i < count; i++) {
                    drainTags[i] = null;
                }
            }
            return count;
        }
    }

    void clear() {
        if (!nonEmpty) {
            return;
        }
        synchronized (accLock) {
            for (int i = 0; i < size; i++) {
                tags[i] = null;
                batchCounts[i] = 0;
                totalTasks[i] = 0L;
                totalDurationNs[i] = 0L;
                maxDurationNs[i] = 0L;
                smallBatchCounts[i] = 0;
            }
            size = 0;
            pendingBatches = 0;
            nonEmpty = false;
        }
    }

    void flushToJfr(final int schedulerId, final long frameId) {
        if (!nonEmpty) {
            return;
        }
        drain((tag, batchCount, tasks, durNs, maxNs, smallCount) -> {
            final StrideJfrEvents.StrideBatchSummaryEvent event = new StrideJfrEvents.StrideBatchSummaryEvent();
            if (!event.isEnabled()) {
                return;
            }
            event.schedulerId = schedulerId;
            event.frameId = frameId;
            event.tag = tag;
            event.batchCount = batchCount;
            event.totalTasks = tasks;
            event.totalDurationNs = durNs;
            event.maxDurationNs = maxNs;
            event.smallBatchCount = smallCount;
            event.commit();
        });
    }

    private int findOrCreateSlotLocked(final String tag) {
        for (int i = 0; i < size; i++) {
            if (tags[i] == tag) {
                return i;
            }
        }
        for (int i = 0; i < size; i++) {
            if (tag.equals(tags[i])) {
                return i;
            }
        }
        if (size < MAX_TAGS - 1) {
            final int idx = size++;
            tags[idx] = tag;
            return idx;
        }
        for (int i = 0; i < size; i++) {
            if (OVERFLOW_TAG.equals(tags[i])) {
                return i;
            }
        }
        final int idx = size++;
        tags[idx] = OVERFLOW_TAG;
        return idx;
    }

}
