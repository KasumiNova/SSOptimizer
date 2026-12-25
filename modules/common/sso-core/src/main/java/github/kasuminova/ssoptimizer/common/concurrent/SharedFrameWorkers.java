package github.kasuminova.ssoptimizer.common.concurrent;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import org.apache.log4j.Logger;

/**
 * 全局共享的帧内 CPU 任务工作池，主线程必须在同帧调用屏障等待任务完成。
 * 禁止提交阻塞或长耗时任务；IO 与一次性批任务使用 {@link github.kasuminova.ssoptimizer.util.concurrent.VtWorkers}。
 * 相同 stripeKey 的任务按身份哈希分配到同一工作线程串行执行。
 */
public final class SharedFrameWorkers {
    private static final Logger LOGGER = Logger.getLogger(SharedFrameWorkers.class);

    private static volatile FrameParallelExecutor instance;

    private SharedFrameWorkers() {
    }

    public static FrameParallelExecutor get() {
        FrameParallelExecutor local = instance;
        if (local == null) {
            synchronized (SharedFrameWorkers.class) {
                local = instance;
                if (local == null) {
                    final int configured = SsoConfig.getInt(SsoConfigSchema.RUNTIME_WORKER_THREADS);
                    final int threads = resolveThreadCount(configured);
                    LOGGER.debug("[SSOptimizer] Shared frame workers created with " + threads + " thread(s)");
                    local = new FrameParallelExecutor("Shared", threads);
                    instance = local;
                }
            }
        }
        return local;
    }

    public static boolean isBatchActive() {
        final FrameParallelExecutor local = instance;
        return local != null && local.isBatchActive();
    }

    public static boolean isWorkerThread() {
        final FrameParallelExecutor local = instance;
        return local != null && local.isWorkerThread();
    }

    private static final int MAX_DEFAULT_THREADS = 12;

    static int resolveThreadCount(final int configured) {
        return resolveThreadCount(configured, Runtime.getRuntime().availableProcessors());
    }

    static int resolveThreadCount(final int configured, final int availableProcessors) {
        if (configured > 0) {
            return configured;
        }
        return Math.min(MAX_DEFAULT_THREADS, Math.max(1, availableProcessors - 2));
    }
}
