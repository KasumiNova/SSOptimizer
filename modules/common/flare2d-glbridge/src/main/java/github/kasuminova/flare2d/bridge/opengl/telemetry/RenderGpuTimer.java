package github.kasuminova.flare2d.bridge.opengl.telemetry;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.host.FlareGlHost;
import org.jspecify.annotations.Nullable;

import java.util.Locale;

/**
 * 渲染线程专用的非阻塞异步 GPU 硬件计时环。
 *
 * <p>基于 {@code GL_TIMESTAMP} 异步时间戳查询实现：
 * <ul>
 * <li>每 {@value #GPU_SAMPLE_STRIDE} 次提交通过一对首尾时间戳异步测量整次提交的硬件 GPU 执行耗时，不触发任何流水线同步停顿；</li>
 * <li>每 {@value #STAGE_SAMPLE_STRIDE} 次提交抽样 1 次记录按类别（Modern / Batch / OtherGl）切分的分段 GPU 时间戳；</li>
 * <li>仅在观测开启时懒分配查询对象，关闭观测时保持零 GL 调用与零分配。</li>
 * </ul>
 */
public final class RenderGpuTimer {

    public static final int STAGE_NONE     = -1;
    public static final int STAGE_MODERN   = 0;
    public static final int STAGE_BATCH    = 1;
    public static final int STAGE_OTHER_GL = 2;

    private static final int RING_CAPACITY        = 8;
    private static final int GPU_SAMPLE_STRIDE    = 8;
    private static final int STAGE_SAMPLE_STRIDE  = 32;
    private static final int MAX_SAMPLED_SEGMENTS = 128;

    @FunctionalInterface
    public interface SampleConsumer {

        void onSample(
                      long submissionId,
                      long frameId,
                      long cpuTotalNs,
                      long cpuModernNs,
                      long cpuBatchNs,
                      long cpuOtherGlNs,
                      long gpuTotalNs,
                      boolean stageSampled,
                      long gpuModernNs,
                      long gpuBatchNs,
                      long gpuOtherGlNs
        );

    }

    private static final class Slot {

        boolean     inFlight;
        long        submissionId;
        long        frameId;
        long        cpuTotalNs;
        long        cpuModernNs;
        long        cpuBatchNs;
        long        cpuOtherGlNs;
        int         startQuery;
        int         endQuery;
        boolean     stageSampled;
        int         segmentCount;
        final int[] segmentStages       = new int[MAX_SAMPLED_SEGMENTS];
        final int[] segmentStartQueries = new int[MAX_SAMPLED_SEGMENTS];
        final int[] segmentEndQueries   = new int[MAX_SAMPLED_SEGMENTS];

    }

    private final Slot[] slots = new Slot[RING_CAPACITY];
    private int          ringHead;
    private int          ringTail;
    private int          inFlightCount;
    private boolean      initialized;
    private boolean      supported;
    private int          contextEpoch;
    private int          submitCounter;

    // 当前活跃提交的录制状态
    private @Nullable Slot activeSlot;

    private boolean activeHasGpuQueries;
    private long    activeCpuStartNs;
    private int     activeStage           = STAGE_NONE;
    private long    activeStageCpuStartNs;
    private int     activeStageQueryIndex = -1;
    private long    activeCpuModernNs;
    private long    activeCpuBatchNs;
    private long    activeCpuOtherGlNs;

    // 供周期汇总日志使用的滚动累加器
    private int  windowFrames;
    private long windowCpuTotalNs;
    private long windowCpuModernNs;
    private long windowCpuBatchNs;
    private long windowCpuOtherNs;
    private int  windowGpuFrames;
    private long windowGpuTotalNs;
    private int  windowStageSampleFrames;
    private long windowGpuModernNs;
    private long windowGpuBatchNs;
    private long windowGpuOtherNs;

    public RenderGpuTimer() {
        for (int i = 0; i < RING_CAPACITY; i++) {
            slots[i] = new Slot();
        }
    }

    /**
     * 按 FIFO 提交顺序回收已就绪的异步 GPU 计时槽，遇到首个未完成队头立即停止以减少驱动查询开销。
     */
    public void pollCompleted(final @Nullable FlareGlHost host, final @Nullable SampleConsumer consumer) {
        if (!initialized || !supported || host == null || inFlightCount == 0) {
            return;
        }
        if (host.contextEpoch() != contextEpoch) {
            resetOnContextRecreated();
            return;
        }
        final GlBackend backend = host.backend();
        while (inFlightCount > 0) {
            final Slot slot = slots[ringHead];
            if (!slot.inFlight) {
                ringHead = (ringHead + 1) & (RING_CAPACITY - 1);
                inFlightCount--;
                continue;
            }
            if (!backend.isQueryResultAvailable(slot.endQuery)) {
                break;
            }
            final long startTs = backend.getQueryResultUi64(slot.startQuery);
            final long endTs = backend.getQueryResultUi64(slot.endQuery);
            final long gpuTotalNs = Math.max(0L, endTs - startTs);
            long gpuModernNs = -1L;
            long gpuBatchNs = -1L;
            long gpuOtherNs = -1L;
            if (slot.stageSampled) {
                gpuModernNs = 0L;
                gpuBatchNs = 0L;
                gpuOtherNs = 0L;
                for (int i = 0; i < slot.segmentCount; i++) {
                    final long s0 = backend.getQueryResultUi64(slot.segmentStartQueries[i]);
                    final long s1 = backend.getQueryResultUi64(slot.segmentEndQueries[i]);
                    final long dur = Math.max(0L, s1 - s0);
                    switch (slot.segmentStages[i]) {
                        case STAGE_MODERN -> gpuModernNs += dur;
                        case STAGE_BATCH -> gpuBatchNs += dur;
                        case STAGE_OTHER_GL -> gpuOtherNs += dur;
                        default -> {
                        }
                    }
                }
            }
            slot.inFlight = false;
            slot.segmentCount = 0;
            ringHead = (ringHead + 1) & (RING_CAPACITY - 1);
            inFlightCount--;
            recordWindowSample(slot.cpuTotalNs, slot.cpuModernNs, slot.cpuBatchNs, slot.cpuOtherGlNs,
                    gpuTotalNs, slot.stageSampled, gpuModernNs, gpuBatchNs, gpuOtherNs);
            if (consumer != null) {
                consumer.onSample(
                        slot.submissionId,
                        slot.frameId,
                        slot.cpuTotalNs,
                        slot.cpuModernNs,
                        slot.cpuBatchNs,
                        slot.cpuOtherGlNs,
                        gpuTotalNs,
                        slot.stageSampled,
                        gpuModernNs,
                        gpuBatchNs,
                        gpuOtherNs
                );
            }
        }
    }

    /**
     * 开启一次提交的 CPU 分桶与按步长抽样的异步 GPU 时间戳记录。
     */
    public void beginSubmission(final @Nullable FlareGlHost host,
                                final long submissionId,
                                final long frameId,
                                final @Nullable SampleConsumer consumer) {
        if (host == null) {
            return;
        }
        ensureInitialized(host);

        activeCpuStartNs = System.nanoTime();
        activeStage = STAGE_NONE;
        activeStageCpuStartNs = activeCpuStartNs;
        activeStageQueryIndex = -1;
        activeCpuModernNs = 0L;
        activeCpuBatchNs = 0L;
        activeCpuOtherGlNs = 0L;
        activeSlot = null;
        activeHasGpuQueries = false;

        final int seq = submitCounter++;
        // 每 GPU_SAMPLE_STRIDE 次提交才发 1 对 GPU 时间戳并顺带回收队头，避免 Intel ICD 每帧调用 glGetQueryObjectiv 拖慢渲染线程。
        if (!supported || (seq & (GPU_SAMPLE_STRIDE - 1)) != 0) {
            return;
        }
        if (inFlightCount > 0) {
            pollCompleted(host, consumer);
        }
        if (inFlightCount >= RING_CAPACITY) {
            return;
        }
        final Slot free = slots[ringTail];
        if (free.inFlight) {
            return;
        }
        free.submissionId = submissionId;
        free.frameId = frameId;
        free.segmentCount = 0;
        free.stageSampled = (seq & (STAGE_SAMPLE_STRIDE - 1)) == 0;
        if (free.stageSampled) {
            ensureStageQueriesAllocated(host.backend(), free);
        }
        activeSlot = free;
        activeHasGpuQueries = true;
        host.backend().recordTimestampQuery(free.startQuery);
    }

    /**
     * 切换当前执行的渲染大类（仅在类别发生变化时读一次时钟，抽样帧同步打 GPU 时间戳）。
     */
    public void switchStage(final @Nullable FlareGlHost host, final int nextStage) {
        if (activeStage == nextStage) {
            return;
        }
        final long now = System.nanoTime();
        closeActiveStage(host, now);
        activeStage = nextStage;
        activeStageCpuStartNs = now;
        if (nextStage != STAGE_NONE && activeHasGpuQueries && activeSlot != null && activeSlot.stageSampled) {
            if (host == null) {
                return;
            }
            if (host.contextEpoch() != contextEpoch) {
                resetOnContextRecreated();
                return;
            }
            final int idx = activeSlot.segmentCount;
            if (idx < MAX_SAMPLED_SEGMENTS) {
                activeSlot.segmentStages[idx] = nextStage;
                host.backend().recordTimestampQuery(activeSlot.segmentStartQueries[idx]);
                activeStageQueryIndex = idx;
            }
        }
    }

    /**
     * 正常结束本次提交，写入尾部时间戳并将槽位投入异步回收环。
     */
    public void endSubmission(final @Nullable FlareGlHost host,
                              final long submissionId,
                              final long frameId,
                              final @Nullable SampleConsumer consumer) {
        final long now = System.nanoTime();
        closeActiveStage(host, now);
        final long cpuTotalNs = Math.max(0L, now - activeCpuStartNs);

        if (activeHasGpuQueries && activeSlot != null && host != null && host.contextEpoch() == contextEpoch) {
            final Slot slot = activeSlot;
            slot.cpuTotalNs = cpuTotalNs;
            slot.cpuModernNs = activeCpuModernNs;
            slot.cpuBatchNs = activeCpuBatchNs;
            slot.cpuOtherGlNs = activeCpuOtherGlNs;
            host.backend().recordTimestampQuery(slot.endQuery);
            slot.inFlight = true;
            ringTail = (ringTail + 1) & (RING_CAPACITY - 1);
            inFlightCount++;
        } else {
            recordWindowSample(cpuTotalNs, activeCpuModernNs, activeCpuBatchNs, activeCpuOtherGlNs,
                    -1L, false, -1L, -1L, -1L);
            if (consumer != null) {
                consumer.onSample(submissionId, frameId, cpuTotalNs,
                        activeCpuModernNs, activeCpuBatchNs, activeCpuOtherGlNs,
                        -1L, false, -1L, -1L, -1L);
            }
        }
        activeSlot = null;
        activeHasGpuQueries = false;
        activeStage = STAGE_NONE;
        activeStageQueryIndex = -1;
    }

    /**
     * 本次提交中途挂起或失败时丢弃当前半完成槽位。
     */
    public void abortSubmission() {
        activeSlot = null;
        activeHasGpuQueries = false;
        activeStage = STAGE_NONE;
        activeStageQueryIndex = -1;
    }

    /**
     * 格式化并清空周期汇总统计；无样本时返回空串。
     */
    public String drainWindowSummary() {
        if (windowFrames <= 0) {
            return "";
        }
        final double inv = 1.0 / (windowFrames * 1_000_000.0);
        final StringBuilder sb = new StringBuilder(160);
        sb.append(String.format(Locale.ROOT,
                "frames=%d cpu=%.2fms(modern=%.2f,batch=%.2f,other=%.2f)",
                windowFrames,
                windowCpuTotalNs * inv,
                windowCpuModernNs * inv,
                windowCpuBatchNs * inv,
                windowCpuOtherNs * inv));
        if (windowGpuFrames > 0) {
            final double gpuAvgMs = windowGpuTotalNs / (windowGpuFrames * 1_000_000.0);
            sb.append(String.format(Locale.ROOT, " gpu=%.2fms(n=%d)", gpuAvgMs, windowGpuFrames));
        }
        if (windowStageSampleFrames > 0) {
            final double sInv = 1.0 / (windowStageSampleFrames * 1_000_000.0);
            sb.append(String.format(Locale.ROOT,
                    " gpuSplit(n=%d:modern=%.2f,batch=%.2f,other=%.2f)",
                    windowStageSampleFrames,
                    windowGpuModernNs * sInv,
                    windowGpuBatchNs * sInv,
                    windowGpuOtherNs * sInv));
        }
        resetWindowCounters();
        return sb.toString();
    }

    /**
     * 关闭观测或切换会话时丢弃未回收槽位并清空周期计数，保留已分配的查询句柄。
     */
    public void discardInFlightAndResetCounters() {
        abortSubmission();
        for (final Slot slot : slots) {
            slot.inFlight = false;
            slot.segmentCount = 0;
        }
        ringHead = 0;
        ringTail = 0;
        inFlightCount = 0;
        resetWindowCounters();
    }

    public void resetWindowCounters() {
        windowFrames = 0;
        windowCpuTotalNs = 0L;
        windowCpuModernNs = 0L;
        windowCpuBatchNs = 0L;
        windowCpuOtherNs = 0L;
        windowGpuFrames = 0;
        windowGpuTotalNs = 0L;
        windowStageSampleFrames = 0;
        windowGpuModernNs = 0L;
        windowGpuBatchNs = 0L;
        windowGpuOtherNs = 0L;
    }

    public void close(final @Nullable FlareGlHost host) {
        abortSubmission();
        resetWindowCounters();
        if (!initialized) {
            return;
        }
        if (supported && host != null && host.contextEpoch() == contextEpoch) {
            final GlBackend backend = host.backend();
            for (final Slot slot : slots) {
                deleteIfNonZero(backend, slot.startQuery);
                deleteIfNonZero(backend, slot.endQuery);
                slot.startQuery = 0;
                slot.endQuery = 0;
                for (int i = 0; i < MAX_SAMPLED_SEGMENTS; i++) {
                    deleteIfNonZero(backend, slot.segmentStartQueries[i]);
                    deleteIfNonZero(backend, slot.segmentEndQueries[i]);
                    slot.segmentStartQueries[i] = 0;
                    slot.segmentEndQueries[i] = 0;
                }
                slot.inFlight = false;
                slot.segmentCount = 0;
            }
            ringHead = 0;
            ringTail = 0;
            inFlightCount = 0;
        } else {
            resetOnContextRecreated();
        }
        initialized = false;
        supported = false;
        contextEpoch = 0;
    }

    private void closeActiveStage(final @Nullable FlareGlHost host, final long nowNs) {
        if (activeStage == STAGE_NONE) {
            return;
        }
        final long dur = Math.max(0L, nowNs - activeStageCpuStartNs);
        switch (activeStage) {
            case STAGE_MODERN -> activeCpuModernNs += dur;
            case STAGE_BATCH -> activeCpuBatchNs += dur;
            case STAGE_OTHER_GL -> activeCpuOtherGlNs += dur;
            default -> {
            }
        }
        if (activeStageQueryIndex >= 0 && activeHasGpuQueries && activeSlot != null && host != null) {
            if (host.contextEpoch() != contextEpoch) {
                resetOnContextRecreated();
                return;
            }
            host.backend().recordTimestampQuery(activeSlot.segmentEndQueries[activeStageQueryIndex]);
            activeSlot.segmentCount = activeStageQueryIndex + 1;
            activeStageQueryIndex = -1;
        }
    }

    private void ensureInitialized(final FlareGlHost host) {
        final int epoch = host.contextEpoch();
        if (initialized && contextEpoch == epoch) {
            return;
        }
        if (initialized) {
            resetOnContextRecreated();
        }
        final GlBackend backend = host.backend();
        contextEpoch = epoch;
        supported = backend.supportsTimerQuery();
        if (supported) {
            for (final Slot slot : slots) {
                slot.startQuery = backend.createQuery();
                slot.endQuery = backend.createQuery();
                slot.inFlight = false;
            }
        }
        initialized = true;
    }

    private static void ensureStageQueriesAllocated(final GlBackend backend, final Slot slot) {
        if (slot.segmentStartQueries[0] != 0) {
            return;
        }
        for (int i = 0; i < MAX_SAMPLED_SEGMENTS; i++) {
            slot.segmentStartQueries[i] = backend.createQuery();
            slot.segmentEndQueries[i] = backend.createQuery();
        }
    }

    private void recordWindowSample(final long cpuTotalNs,
                                    final long cpuModernNs,
                                    final long cpuBatchNs,
                                    final long cpuOtherNs,
                                    final long gpuTotalNs,
                                    final boolean stageSampled,
                                    final long gpuModernNs,
                                    final long gpuBatchNs,
                                    final long gpuOtherNs) {
        windowFrames++;
        windowCpuTotalNs += cpuTotalNs;
        windowCpuModernNs += cpuModernNs;
        windowCpuBatchNs += cpuBatchNs;
        windowCpuOtherNs += cpuOtherNs;
        if (gpuTotalNs >= 0L) {
            windowGpuFrames++;
            windowGpuTotalNs += gpuTotalNs;
        }
        if (stageSampled && gpuModernNs >= 0L) {
            windowStageSampleFrames++;
            windowGpuModernNs += gpuModernNs;
            windowGpuBatchNs += gpuBatchNs;
            windowGpuOtherNs += gpuOtherNs;
        }
    }

    private void resetOnContextRecreated() {
        abortSubmission();
        for (final Slot slot : slots) {
            slot.inFlight = false;
            slot.startQuery = 0;
            slot.endQuery = 0;
            slot.segmentCount = 0;
            for (int i = 0; i < MAX_SAMPLED_SEGMENTS; i++) {
                slot.segmentStartQueries[i] = 0;
                slot.segmentEndQueries[i] = 0;
            }
        }
        ringHead = 0;
        ringTail = 0;
        inFlightCount = 0;
        initialized = false;
        supported = false;
        contextEpoch = 0;
    }

    private static void deleteIfNonZero(final GlBackend backend, final int queryId) {
        if (queryId != 0) {
            backend.deleteQuery(queryId);
        }
    }

}
