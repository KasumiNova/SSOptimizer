package github.kasuminova.ssoptimizer.util.concurrent;

import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 命名虚拟线程任务入口，适用于少量轻量阻塞或协调型任务。
 * 批处理叶子任务应提交到共享启动工作池，避免为每个文件单独创建虚拟线程。
 */
public final class VtWorkers {

    private static final ExecutorService EXECUTOR = newNamedExecutor("SSOptimizer-VT-");

    private VtWorkers() {
    }

    public static ExecutorService newNamedExecutor(final String namePrefix) {
        if (namePrefix == null || namePrefix.isBlank()) {
            throw new IllegalArgumentException("namePrefix must not be blank");
        }
        return Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name(namePrefix, 1).factory());
    }

    public static Future<?> submit(final Runnable task) {
        Objects.requireNonNull(task, "task");
        return EXECUTOR.submit(task);
    }

    public static <T> Future<T> submit(final Callable<T> task) {
        Objects.requireNonNull(task, "task");
        return EXECUTOR.submit(task);
    }

    /**
     * 等待全部任务结束后返回；失败时以 {@link RuntimeException} 重抛首个异常，其余异常挂为 suppressed。
     */
    public static void awaitAll(final Future<?>... futures) {
        awaitAll("VtWorkers", futures);
    }

    public static void awaitAll(final @Nullable String poolName, final Future<?>... futures) {
        Objects.requireNonNull(futures, "futures");
        final String label = (poolName == null || poolName.isBlank()) ? "VtWorkers" : poolName;
        RuntimeException propagated = null;
        for (final Future<?> future : futures) {
            try {
                future.get();
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("[SSOptimizer] " + label + " awaitAll interrupted", e);
            } catch (final ExecutionException e) {
                final Throwable cause = e.getCause() != null ? e.getCause() : e;
                if (propagated == null) {
                    propagated = new RuntimeException("[SSOptimizer] " + label + " task failed", cause);
                } else {
                    propagated.addSuppressed(cause);
                }
            }
        }
        if (propagated != null) {
            throw propagated;
        }
    }

}
