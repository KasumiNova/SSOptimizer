package github.kasuminova.ssoptimizer.common.concurrent;

import github.kasuminova.ssoptimizer.common.profiler.ThreadPoolRegistry;
import github.kasuminova.ssoptimizer.util.concurrent.VtWorkers;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 供启动和加载阶段共享的平台线程池，采用有界容量和固定命名前缀，空闲超时后自动回收线程。
 * 只承接不会阻塞等待同池子任务的叶子工作（解码、解析、扫描、预热与异步写盘）；
 * 需要等待子任务的协调逻辑必须运行在调用线程或独立命名虚拟线程上。
 */
public final class StartupWorkers {

    private static final Logger LOGGER = Logger.getLogger(StartupWorkers.class);

    private static final int  MIN_THREADS          = 2;
    private static final int  MAX_DEFAULT_THREADS  = 16;
    private static final long IDLE_TIMEOUT_SECONDS = 15L;

    private static volatile @Nullable ThreadPoolExecutor instance;

    private StartupWorkers() {
    }

    private static final class StartupWorkerThread extends Thread {

        StartupWorkerThread(final Runnable target, final String name) {
            super(target, name);
            setDaemon(true);
        }

    }

    private static final class SlotHandle {

        final AtomicBoolean          started = new AtomicBoolean(false);
        final CountDownLatch         exited  = new CountDownLatch(1);
        volatile @Nullable Future<?> future;

    }

    public static boolean isStartupWorkerThread() {
        return Thread.currentThread() instanceof StartupWorkerThread;
    }

    public static int defaultParallelism() {
        return resolveThreadCount(Runtime.getRuntime().availableProcessors());
    }

    static int resolveThreadCount(final int availableProcessors) {
        return Math.clamp(availableProcessors / 2, MIN_THREADS, MAX_DEFAULT_THREADS);
    }

    public static Future<?> submit(final Runnable task) {
        Objects.requireNonNull(task, "task");
        return pool().submit(task);
    }

    public static <T> Future<T> submit(final Callable<T> task) {
        Objects.requireNonNull(task, "task");
        return pool().submit(task);
    }

    public static void awaitAll(final Future<?>... futures) {
        VtWorkers.awaitAll("StartupWorkers", futures);
    }

    /**
     * 以有界工作槽位并发拉取执行列表中的叶子元素，避免为每个元素单独提交任务。
     * 首个任务失败时会立即取消其余任务、等待已启动槽位退出后再向上传播首个异常；
     * 若当前线程已位于本工作池内，直接退回当前线程串行执行以防止嵌套等待死锁。
     */
    public static <T> void forEachBounded(final List<T> items,
                                          final int maxWorkers,
                                          final BooleanSupplier cancelled,
                                          final Consumer<T> action) {
        Objects.requireNonNull(items, "items");
        Objects.requireNonNull(cancelled, "cancelled");
        Objects.requireNonNull(action, "action");
        if (isStartupWorkerThread()) {
            LOGGER.warn("[SSOptimizer] StartupWorkers.forEachBounded 被池内线程嵌套调用，已改为当前线程串行执行以避免死锁");
            runSerially(items, cancelled, action);
            return;
        }
        forEachBounded(pool(), items, Math.min(Math.max(1, maxWorkers), defaultParallelism()), cancelled, action);
    }

    public static <T> void forEachBounded(final ExecutorService executor,
                                          final List<T> items,
                                          final int workerCount,
                                          final BooleanSupplier cancelled,
                                          final Consumer<T> action) {
        Objects.requireNonNull(executor, "executor");
        Objects.requireNonNull(items, "items");
        Objects.requireNonNull(cancelled, "cancelled");
        Objects.requireNonNull(action, "action");
        final int total = items.size();
        if (total == 0 || cancelled.getAsBoolean()) {
            return;
        }
        final int effectiveWorkers = Math.min(Math.max(1, workerCount), total);
        if (effectiveWorkers == 1) {
            runSerially(items, cancelled, action);
            return;
        }

        final AtomicInteger nextIndex = new AtomicInteger(0);
        final AtomicBoolean failed = new AtomicBoolean(false);
        final AtomicReference<@Nullable Throwable> firstFailure = new AtomicReference<>();
        final @Nullable SlotHandle[] slots = new @Nullable SlotHandle[effectiveWorkers];

        for (int w = 0; w < effectiveWorkers; w++) {
            final int workerIndex = w;
            final SlotHandle slot = new SlotHandle();
            slots[w] = slot;
            slot.future = executor.submit(() -> {
                if (!slot.started.compareAndSet(false, true)) {
                    return;
                }
                try {
                    while (!failed.get() && !cancelled.getAsBoolean() && !Thread.currentThread().isInterrupted()) {
                        final int idx = nextIndex.getAndIncrement();
                        if (idx >= total) {
                            return;
                        }
                        action.accept(items.get(idx));
                    }
                } catch (final Throwable t) {
                    if (t instanceof Error error) {
                        LOGGER.error("[SSOptimizer] StartupWorkers 批任务遇到致命错误", error);
                        firstFailure.compareAndSet(null, error);
                        if (failed.compareAndSet(false, true)) {
                            cancelOthers(slots, workerIndex);
                        }
                        throw error;
                    }
                    if (!cancelled.getAsBoolean()) {
                        firstFailure.compareAndSet(null, t);
                        if (failed.compareAndSet(false, true)) {
                            cancelOthers(slots, workerIndex);
                        }
                        throw t;
                    }
                    LOGGER.debug("[SSOptimizer] StartupWorkers 批任务在取消过程中退出: " + t.getMessage(), t);
                } finally {
                    slot.exited.countDown();
                }
            });
        }
        if (failed.get()) {
            cancelAll(slots);
        }

        boolean interrupted = false;
        try {
            for (final SlotHandle slot : slots) {
                if (cancelled.getAsBoolean() || failed.get()) {
                    cancelAll(slots);
                    break;
                }
                if (slot == null) {
                    continue;
                }
                final Future<?> future = slot.future;
                if (future == null) {
                    continue;
                }
                try {
                    future.get();
                } catch (final CancellationException e) {
                    if (cancelled.getAsBoolean() || failed.get()) {
                        cancelAll(slots);
                        break;
                    }
                    LOGGER.warn("[SSOptimizer] StartupWorkers 批任务被意外取消", e);
                    firstFailure.compareAndSet(null, e);
                    failed.set(true);
                    cancelAll(slots);
                    break;
                } catch (final ExecutionException e) {
                    final Throwable cause = e.getCause() != null ? e.getCause() : e;
                    firstFailure.compareAndSet(null, cause);
                    failed.set(true);
                    cancelAll(slots);
                    break;
                } catch (final InterruptedException e) {
                    interrupted = true;
                    cancelAll(slots);
                    break;
                }
            }
        } catch (final RuntimeException | Error e) {
            cancelAll(slots);
            awaitAllSlotsExited(slots);
            throw e;
        }

        if (cancelled.getAsBoolean() || failed.get() || interrupted) {
            cancelAll(slots);
            awaitAllSlotsExited(slots);
        }

        final Throwable failure = firstFailure.get();
        if (failure instanceof Error error) {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
            throw error;
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
            if (cancelled.getAsBoolean()) {
                return;
            }
            throw new IllegalStateException("[SSOptimizer] StartupWorkers batch interrupted");
        }
        if (failure != null && !cancelled.getAsBoolean()) {
            if (failure instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new RuntimeException("[SSOptimizer] StartupWorkers batch failed", failure);
        }
    }

    private static <T> void runSerially(final List<T> items,
                                        final BooleanSupplier cancelled,
                                        final Consumer<T> action) {
        final int total = items.size();
        for (int i = 0; i < total; i++) {
            if (cancelled.getAsBoolean()) {
                return;
            }
            if (Thread.currentThread().isInterrupted()) {
                throw new IllegalStateException("[SSOptimizer] StartupWorkers batch interrupted");
            }
            action.accept(items.get(i));
        }
    }

    private static void awaitAllSlotsExited(final @Nullable SlotHandle[] slots) {
        boolean interrupted = false;
        for (final SlotHandle slot : slots) {
            if (slot == null) {
                continue;
            }
            // 未开始执行的槽位已被 cancel 且通过 CAS 抢占，不会再进入任务体。
            if (slot.started.compareAndSet(false, true)) {
                continue;
            }
            while (true) {
                try {
                    slot.exited.await();
                    break;
                } catch (final InterruptedException e) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void cancelOthers(final @Nullable SlotHandle[] slots, final int selfIndex) {
        for (int i = 0; i < slots.length; i++) {
            if (i == selfIndex) {
                continue;
            }
            final SlotHandle slot = slots[i];
            final Future<?> future = slot != null ? slot.future : null;
            if (future != null) {
                future.cancel(true);
            }
        }
    }

    private static void cancelAll(final @Nullable SlotHandle[] slots) {
        cancelOthers(slots, -1);
    }

    private static ThreadPoolExecutor pool() {
        ThreadPoolExecutor local = instance;
        if (local == null) {
            synchronized (StartupWorkers.class) {
                local = instance;
                if (local == null) {
                    final int threads = defaultParallelism();
                    final AtomicInteger seq = new AtomicInteger(1);
                    final ThreadFactory factory = runnable -> {
                        final Thread thread = new StartupWorkerThread(
                                runnable, "SSOptimizer-Startup-" + seq.getAndIncrement());
                        ThreadPoolRegistry.register(thread, "SSOptimizer-Startup", ThreadPoolRegistry.ROLE_WORKER);
                        return thread;
                    };
                    final ThreadPoolExecutor created = new ThreadPoolExecutor(
                            threads,
                            threads,
                            IDLE_TIMEOUT_SECONDS,
                            TimeUnit.SECONDS,
                            new LinkedBlockingQueue<>(),
                            factory) {

                        @Override
                        protected void afterExecute(final Runnable r, final @Nullable Throwable t) {
                            // FutureTask.run 此时已清除 runner，外部延迟 cancel(true) 不会再触发中断，这里清理中断位最安全。
                            Thread.interrupted();
                        }

                    };
                    created.allowCoreThreadTimeOut(true);
                    LOGGER.debug("[SSOptimizer] Startup workers pool created with max " + threads + " thread(s)");
                    local = created;
                    instance = local;
                }
            }
        }
        return local;
    }

}
