package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import org.apache.log4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

public final class ParallelImagePreloadCoordinator {
    private static final Logger       LOGGER  = Logger.getLogger(ParallelImagePreloadCoordinator.class);
    private static final List<Thread> WORKERS = new ArrayList<>();

    private ParallelImagePreloadCoordinator() {
    }

    public static synchronized void startWorkers() {
        startWorkers(defaultParallelism(), ParallelImagePreloadWorker::new);
    }

    static synchronized void startWorkers(final int parallelism, final Supplier<Runnable> workerFactory) {
        reapStoppedWorkers();
        if (!WORKERS.isEmpty()) {
            return;
        }

        final int workerCount = Math.max(1, parallelism);
        for (int i = 0; i < workerCount; i++) {
            final Thread worker = new Thread(workerFactory.get(), "SSOptimizer-ImagePreload-" + (i + 1));
            worker.setDaemon(true);
            WORKERS.add(worker);
            worker.start();
        }

        LOGGER.debug("[SSOptimizer] 已启动 " + workerCount + " 个延迟图片预加载工作线程");
    }

    public static synchronized void stopWorkers() {
        for (Thread worker : WORKERS) {
            worker.interrupt();
        }
        WORKERS.clear();
    }

    static synchronized int activeWorkerCount() {
        reapStoppedWorkers();
        return WORKERS.size();
    }

    private static int defaultParallelism() {
        return Math.max(2, Runtime.getRuntime().availableProcessors() / 2);
    }

    private static void reapStoppedWorkers() {
        WORKERS.removeIf(worker -> !worker.isAlive());
    }
}