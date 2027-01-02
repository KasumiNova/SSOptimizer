package github.kasuminova.ssoptimizer.common.loading.spec;

import github.kasuminova.ssoptimizer.common.logging.LoadingTraceContext;
import github.kasuminova.ssoptimizer.common.logging.VanillaLogNoiseConfigurator;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import github.kasuminova.ssoptimizer.common.profiler.SsoJfrEvents;
import github.kasuminova.ssoptimizer.util.concurrent.VtWorkers;
import org.apache.log4j.Logger;
import org.json.JSONException;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

public final class SpecLoadScheduler {

    private static final Logger          LOGGER       = Logger.getLogger(SpecLoadScheduler.class);
    private static final ExecutorService DAG_EXECUTOR = VtWorkers.newNamedExecutor("SSOptimizer-SpecDag-");

    private static final ThreadLocal<@Nullable AtomicBoolean> CURRENT_ABORTED = new ThreadLocal<>();

    private SpecLoadScheduler() {
    }

    public static boolean isEnabled() {
        return true;
    }

    public static int parallelism() {
        return Math.max(2, Runtime.getRuntime().availableProcessors() / 2);
    }

    public static boolean isCurrentTaskAborted() {
        final AtomicBoolean flag = CURRENT_ABORTED.get();
        return flag != null && flag.get();
    }

    static BooleanSupplier currentAbortSignal() {
        final AtomicBoolean flag = CURRENT_ABORTED.get();
        return flag != null ? flag::get : () -> false;
    }

    static final class TaskAbortedException extends RuntimeException {

        TaskAbortedException(final String message) {
            super(message, null, false, false);
        }

    }

    @FunctionalInterface
    public interface SpecTask { void run() throws Exception; }

    public static Dag newDag() {
        return new Dag();
    }

    public static final class Dag {

        private final Map<String, CompletableFuture<Void>> tasks = new LinkedHashMap<>();

        private final Map<String, SpecTask> bodies   = new LinkedHashMap<>();
        private final Map<String, String[]> depNames = new LinkedHashMap<>();

        private Dag() {
        }

        public Dag task(final String name, final SpecTask body, final String... deps) {
            if (bodies.putIfAbsent(name, body) != null) {
                throw new IllegalArgumentException("重复注册 Spec 加载任务: " + name);
            }
            depNames.put(name, deps);
            return this;
        }

        public void join() throws IOException, JSONException {
            join(parallelism());
        }

        void join(final int parallelism) throws IOException, JSONException {
            if (bodies.isEmpty()) {
                return;
            }
            final Semaphore gate = new Semaphore(Math.max(1, parallelism));
            final long startedAt = System.nanoTime();
            final AtomicReference<@Nullable Throwable> firstFailure = new AtomicReference<>();
            final AtomicBoolean aborted = new AtomicBoolean(false);
            final CompletableFuture<Void> outcome = new CompletableFuture<>();
            final AtomicInteger remaining = new AtomicInteger(bodies.size());
            final Set<Thread> runningThreads = ConcurrentHashMap.newKeySet();
            final SsoJfrEvents.SsoLoadStageEvent dagStage = GameFrameTelemetry.beginLoadStage("SPEC_DAG", "all");

            try {
                for (final Map.Entry<String, SpecTask> entry : bodies.entrySet()) {
                    final String[] deps = depNames.get(entry.getKey());
                    tasks.put(
                            entry.getKey(),
                            schedule(
                                    gate,
                                    entry.getKey(),
                                    entry.getValue(),
                                    deps != null ? deps : new String[0],
                                    firstFailure,
                                    aborted,
                                    outcome,
                                    remaining,
                                    runningThreads
                            )
                    );
                }
                outcome.get();
                LOGGER.debug("[SSOptimizer] Parallel spec loading finished in "
                        + ((System.nanoTime() - startedAt) / 1_000_000L) + "ms with " + tasks.size() + " tasks");
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                failFast(firstFailure, aborted, outcome, runningThreads, e);
                throw new RuntimeException("Interrupted while awaiting parallel spec loading", e);
            } catch (final ExecutionException | CompletionException e) {
                final Throwable recorded = firstFailure.get();
                rethrowSpecFailure(recorded != null ? recorded : unwrap(e));
            } catch (final RuntimeException | Error e) {
                failFast(firstFailure, aborted, outcome, runningThreads, e);
                throw e;
            } finally {
                GameFrameTelemetry.endLoadStage(dagStage, tasks.size());
            }
        }

        private CompletableFuture<Void> schedule(final Semaphore gate,
                                                 final String name,
                                                 final SpecTask body,
                                                 final String[] deps,
                                                 final AtomicReference<@Nullable Throwable> firstFailure,
                                                 final AtomicBoolean aborted,
                                                 final CompletableFuture<Void> outcome,
                                                 final AtomicInteger remaining,
                                                 final Set<Thread> runningThreads) {
            final CompletableFuture<?>[] depFutures = new CompletableFuture[deps.length];
            for (int i = 0; i < deps.length; i++) {
                final CompletableFuture<Void> dep = tasks.get(deps[i]);
                if (dep == null) {
                    throw new IllegalArgumentException("任务 [" + name + "] 依赖了尚未注册的任务 [" + deps[i] + "]（注意注册顺序需先于依赖方）");
                }
                depFutures[i] = dep;
            }

            final Runnable taskRunner = () -> {
                if (aborted.get()) {
                    return;
                }
                final Thread current = Thread.currentThread();
                runningThreads.add(current);
                boolean acquired = false;
                try {
                    if (aborted.get()) {
                        return;
                    }
                    gate.acquire();
                    acquired = true;
                    if (aborted.get()) {
                        return;
                    }
                    final AtomicBoolean previousAbortFlag = CURRENT_ABORTED.get();
                    CURRENT_ABORTED.set(aborted);
                    final long taskStartedAt = System.nanoTime();
                    final SsoJfrEvents.SsoLoadStageEvent taskStage = GameFrameTelemetry.beginLoadStage("SPEC_TASK", name);
                    try (LoadingTraceContext.TaskScope ignoredTask = LoadingTraceContext.enterTask(name)) {
                        try {
                            body.run();
                        } catch (final TaskAbortedException e) {
                            if (!aborted.get()) {
                                logTaskFailure("Spec 加载任务 [" + name + "] 意外中止", e);
                                failFast(firstFailure, aborted, outcome, runningThreads, e);
                                throw new CompletionException(e);
                            }
                            return;
                        } catch (final InterruptedException e) {
                            Thread.currentThread().interrupt();
                            if (!aborted.get()) {
                                logTaskFailure("Spec 加载任务 [" + name + "] 被中断", e);
                                failFast(firstFailure, aborted, outcome, runningThreads, e);
                                throw new CompletionException(e);
                            }
                            return;
                        } catch (final Throwable t) {
                            if (!aborted.get()) {
                                logTaskFailure("Spec 加载任务 [" + name + "] 失败", t);
                                failFast(firstFailure, aborted, outcome, runningThreads, t);
                                throw new CompletionException(t);
                            }
                            if (t instanceof Error error) {
                                throw error;
                            }
                            return;
                        }
                    } finally {
                        GameFrameTelemetry.endLoadStage(taskStage, 1);
                        if (previousAbortFlag == null) {
                            CURRENT_ABORTED.remove();
                        } else {
                            CURRENT_ABORTED.set(previousAbortFlag);
                        }
                    }
                    LOGGER.debug("[SSOptimizer] Spec task [" + name + "] finished in "
                            + ((System.nanoTime() - taskStartedAt) / 1_000_000L) + "ms");
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                    if (!aborted.get()) {
                        logTaskFailure("Spec 加载任务 [" + name + "] 被中断", e);
                        failFast(firstFailure, aborted, outcome, runningThreads, e);
                        throw new CompletionException(e);
                    }
                } finally {
                    LoadingTraceContext.clearCurrentThreadState();
                    VanillaLogNoiseConfigurator.clearCurrentThreadSuppressedLogs();
                    runningThreads.remove(current);
                    if (acquired) {
                        gate.release();
                    }
                }
            };

            final CompletableFuture<Void> taskFuture = depFutures.length == 0
                    ? CompletableFuture.runAsync(taskRunner, DAG_EXECUTOR)
                    : CompletableFuture.allOf(depFutures).thenRunAsync(taskRunner, DAG_EXECUTOR);

            taskFuture.whenComplete((ignored, error) -> {
                if (error != null) {
                    failFast(firstFailure, aborted, outcome, runningThreads, unwrap(error));
                } else if (!aborted.get() && remaining.decrementAndGet() == 0) {
                    outcome.complete(null);
                }
            });
            return taskFuture;
        }

        private static void logTaskFailure(final String heading, final Throwable failure) {
            if (LoadingTraceContext.isCurrentThreadReported()) {
                LOGGER.error("[SSOptimizer] " + heading, failure);
                return;
            }
            final LoadingTraceContext.ThreadSnapshot snapshot = LoadingTraceContext.snapshotCurrentThread();
            final List<String> suppressed = VanillaLogNoiseConfigurator.drainCurrentThreadSuppressedLogs();
            LoadingTraceContext.markCurrentThreadReported();
            if (snapshot.hasData() || !suppressed.isEmpty()) {
                LOGGER.error(LoadingTraceContext.formatDiagnosticReport(heading, failure, snapshot, suppressed), failure);
            } else {
                LOGGER.error("[SSOptimizer] " + heading, failure);
            }
        }

        private static void failFast(final AtomicReference<@Nullable Throwable> firstFailure,
                                     final AtomicBoolean aborted,
                                     final CompletableFuture<Void> outcome,
                                     final Set<Thread> runningThreads,
                                     final Throwable failure) {
            firstFailure.compareAndSet(null, failure);
            if (aborted.compareAndSet(false, true)) {
                final Throwable recorded = firstFailure.get();
                outcome.completeExceptionally(recorded != null ? recorded : failure);
                final Thread current = Thread.currentThread();
                for (final Thread thread : runningThreads) {
                    if (thread != current) {
                        thread.interrupt();
                    }
                }
            }
        }

        private static Throwable unwrap(final Throwable throwable) {
            Throwable cause = throwable;
            while (cause instanceof CompletionException || cause instanceof ExecutionException) {
                final Throwable next = cause.getCause();
                if (next == null) {
                    break;
                }
                cause = next;
            }
            return cause;
        }

    }

    public static void rethrowSpecFailure(final @Nullable Throwable cause) throws IOException, JSONException {
        if (cause instanceof IOException ioException) {
            throw ioException;
        }
        if (cause instanceof JSONException jsonException) {
            throw jsonException;
        }
        if (cause instanceof RuntimeException runtimeException) {
            throw runtimeException;
        }
        if (cause instanceof Error error) {
            throw error;
        }
        throw new RuntimeException(cause);
    }

}
