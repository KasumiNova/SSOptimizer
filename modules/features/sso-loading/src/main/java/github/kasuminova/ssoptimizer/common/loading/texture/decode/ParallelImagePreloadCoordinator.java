package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import github.kasuminova.ssoptimizer.common.concurrent.StartupWorkers;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TexturePreparationRegistry;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

public final class ParallelImagePreloadCoordinator {

    private static final Logger LOGGER = Logger.getLogger(ParallelImagePreloadCoordinator.class);

    private static final long STOP_DRAIN_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(5L);

    private static final List<WorkerSlot> ACTIVE_TASKS = new ArrayList<>();

    private static @Nullable AtomicBoolean activeSessionCancelled;

    private static final class WorkerSlot {

        final AtomicBoolean          started = new AtomicBoolean(false);
        final CountDownLatch         exited  = new CountDownLatch(1);
        volatile @Nullable Future<?> future;

        boolean isDone() {
            final Future<?> f = future;
            return exited.getCount() == 0L || (f != null && f.isDone());
        }

    }

    private ParallelImagePreloadCoordinator() {
    }

    public static synchronized void startWorkers() {
        final long generation = TexturePreparationRegistry.currentGeneration();
        startWorkers(defaultParallelism(), cancelled -> new ParallelImagePreloadWorker(cancelled, generation));
    }

    static synchronized void startWorkers(final int parallelism,
                                          final Function<BooleanSupplier, Runnable> workerFactory) {
        reapFinishedTasks();
        final int targetCount = Math.max(1, Math.min(parallelism, StartupWorkers.defaultParallelism()));
        final int missing = targetCount - ACTIVE_TASKS.size();
        if (missing <= 0) {
            return;
        }

        AtomicBoolean cancelled = activeSessionCancelled;
        if (cancelled == null || cancelled.get()) {
            cancelled = new AtomicBoolean(false);
            activeSessionCancelled = cancelled;
        }
        final BooleanSupplier cancelCheck = cancelled::get;
        for (int i = 0; i < missing; i++) {
            final Runnable task = workerFactory.apply(cancelCheck);
            final WorkerSlot slot = new WorkerSlot();
            slot.future = StartupWorkers.submit(() -> {
                if (!slot.started.compareAndSet(false, true)) {
                    return;
                }
                try {
                    task.run();
                } finally {
                    slot.exited.countDown();
                }
            });
            ACTIVE_TASKS.add(slot);
        }

        LOGGER.debug("[SSOptimizer] 已向共享启动工作池提交 " + missing
                + " 个延迟图片预加载任务（活跃槽位=" + ACTIVE_TASKS.size() + "）");
    }

    public static synchronized void stopWorkers() {
        if (activeSessionCancelled != null) {
            activeSessionCancelled.set(true);
            activeSessionCancelled = null;
        }
        if (ACTIVE_TASKS.isEmpty()) {
            return;
        }
        final List<WorkerSlot> toDrain = new ArrayList<>(ACTIVE_TASKS);
        ACTIVE_TASKS.clear();
        for (final WorkerSlot slot : toDrain) {
            final Future<?> f = slot.future;
            if (f != null) {
                f.cancel(true);
            }
        }
        awaitDrain(toDrain);
    }

    static synchronized int activeWorkerCount() {
        reapFinishedTasks();
        return ACTIVE_TASKS.size();
    }

    private static int defaultParallelism() {
        return StartupWorkers.defaultParallelism();
    }

    private static void reapFinishedTasks() {
        ACTIVE_TASKS.removeIf(WorkerSlot::isDone);
    }

    private static void awaitDrain(final List<WorkerSlot> slots) {
        final long deadline = System.nanoTime() + STOP_DRAIN_TIMEOUT_NANOS;
        boolean interrupted = false;
        int remainingUnfinished = 0;
        for (final WorkerSlot slot : slots) {
            // 未开始执行的槽位通过 CAS 抢占，后续即便被调度也会直接退出，无需等待。
            if (slot.started.compareAndSet(false, true)) {
                continue;
            }
            if (slot.exited.getCount() == 0L) {
                continue;
            }
            if (interrupted) {
                remainingUnfinished++;
                continue;
            }
            final long remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0L) {
                remainingUnfinished++;
                continue;
            }
            try {
                if (!slot.exited.await(remainingNanos, TimeUnit.NANOSECONDS)) {
                    remainingUnfinished++;
                }
            } catch (final InterruptedException e) {
                interrupted = true;
                remainingUnfinished++;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        if (remainingUnfinished > 0) {
            LOGGER.warn("[SSOptimizer] 停止图片预加载时仍有 " + remainingUnfinished
                    + " 个旧任务未在 " + TimeUnit.NANOSECONDS.toSeconds(STOP_DRAIN_TIMEOUT_NANOS) + " 秒内退出");
        }
    }

}
