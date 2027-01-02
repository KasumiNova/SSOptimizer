package github.kasuminova.ssoptimizer.common.concurrent;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.stride.FailureObserver;
import github.kasuminova.stride.FailurePolicy;
import github.kasuminova.stride.IdlePolicy;
import github.kasuminova.stride.JobScheduler;
import github.kasuminova.stride.JobSchedulerBuilder;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 全局共享的帧内 CPU 任务调度池，主线程必须在同帧等待批次完成。
 * 禁止提交阻塞或长耗时任务；启动期叶子工作使用 {@link StartupWorkers}，少量协调或阻塞任务使用 {@link github.kasuminova.ssoptimizer.util.concurrent.VtWorkers}。
 */
public final class SharedFrameWorkers {

    private static final Logger LOGGER = Logger.getLogger(SharedFrameWorkers.class);

    private static final long RERUN_WARN_INTERVAL_MS = 5_000L;
    private static final int  MAX_DEFAULT_THREADS    = 12;

    private static final AtomicLong LAST_RERUN_WARN_MS = new AtomicLong();

    private static final FailureObserver LOGGING_OBSERVER = new FailureObserver() {

        @Override
        public void onTaskFailure(final String schedulerName,
                                  final boolean onWorker,
                                  final int taskIndex,
                                  final Throwable error) {
            LOGGER.error("[SSOptimizer] " + schedulerName
                    + (onWorker ? " worker" : " caller")
                    + " batch task failed at index " + taskIndex, error);
        }

        @Override
        public void onRecycleFailure(final String schedulerName,
                                     final int taskIndex,
                                     final Throwable error) {
            LOGGER.error("[SSOptimizer] " + schedulerName
                    + " recyclable task cleanup failed at index " + taskIndex, error);
        }

        @Override
        public void onRerunRecovered(final String schedulerName,
                                     final int recoveredCount,
                                     final Throwable firstError) {
            final long now = System.currentTimeMillis();
            final long last = LAST_RERUN_WARN_MS.get();
            if (now - last >= RERUN_WARN_INTERVAL_MS && LAST_RERUN_WARN_MS.compareAndSet(last, now)) {
                LOGGER.warn("[SSOptimizer] " + recoveredCount + " 个并行 " + schedulerName
                        + " 任务失败，主线程串行重跑成功（降级；首个异常摘要: " + firstError + "）");
            }
        }

    };

    private static volatile @Nullable JobScheduler instance;

    private SharedFrameWorkers() {
    }

    public static JobScheduler get() {
        JobScheduler local = instance;
        if (local == null) {
            synchronized (SharedFrameWorkers.class) {
                local = instance;
                if (local == null) {
                    final int configured = SsoConfig.getInt(SsoConfigSchema.RUNTIME_WORKER_THREADS);
                    final int threads = resolveThreadCount(configured);
                    LOGGER.debug("[SSOptimizer] Shared frame workers created with " + threads + " thread(s)");
                    local = JobScheduler.builder()
                            .name("SSOptimizer-Shared")
                            .workerCount(threads)
                            .daemon(true)
                            .idlePolicy(IdlePolicy.ADAPTIVE)
                            .failurePolicy(FailurePolicy.RERUN_ON_CALLER_ONCE)
                            .failureObserver(LOGGING_OBSERVER)
                            .callerSpinNanos(0L)
                            .build();
                    instance = local;
                }
            }
        }
        return local;
    }

    public static void quiesce() {
        final JobScheduler local = instance;
        if (local != null) {
            local.quiesce();
        }
    }

    public static void flushTelemetrySummary(final long frameId) {
        final JobScheduler local = instance;
        if (local != null) {
            local.flushTelemetrySummary(frameId);
        }
    }

    public static void clearTelemetrySummary() {
        final JobScheduler local = instance;
        if (local != null) {
            local.clearTelemetrySummary();
        }
    }

    public static boolean isBatchActive() {
        final JobScheduler local = instance;
        return local != null && local.isBatchActive();
    }

    public static boolean isWorkerThread() {
        final JobScheduler local = instance;
        return local != null && local.isWorkerThread();
    }

    static int resolveThreadCount(final int configured) {
        return resolveThreadCount(configured, Runtime.getRuntime().availableProcessors());
    }

    static int resolveThreadCount(final int configured, final int availableProcessors) {
        if (configured > 0) {
            return Math.min(JobSchedulerBuilder.MAX_WORKERS, configured);
        }
        return Math.min(MAX_DEFAULT_THREADS, Math.max(1, availableProcessors - 2));
    }

}
