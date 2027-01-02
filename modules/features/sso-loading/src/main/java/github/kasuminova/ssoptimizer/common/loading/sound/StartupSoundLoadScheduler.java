package github.kasuminova.ssoptimizer.common.loading.sound;

import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.util.ResourceLoader;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.profiler.ThreadPoolRegistry;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import sound.Sound;
import sound.SoundManager;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class StartupSoundLoadScheduler {

    private static final Logger LOGGER = Logger.getLogger(StartupSoundLoadScheduler.class);

    private static final long AWAIT_POLL_MILLIS = 100L;

    private static final long FAILED_DRAIN_TIMEOUT_SECONDS = 5L;

    private static final StartupSoundLoadScheduler STARTUP_INSTANCE = new StartupSoundLoadScheduler();

    private static final AtomicInteger WORKER_ID = new AtomicInteger(1);

    private final Object stateLock = new Object();

    private State state = State.IDLE;

    private @Nullable Session currentSession;

    private int lastSubmittedCount;
    private int lastCompletedCount;

    public enum State {
        IDLE,
        ACTIVE,
        AWAITING,
        COMPLETED,
        ABORTED
    }

    @FunctionalInterface
    public interface SoundLoader { void load(String resourcePath) throws Exception; }

    public StartupSoundLoadScheduler() {
    }

    public static void beginStartupSession() {
        if (!SsoConfig.getBoolean(SsoConfigSchema.LOADING_PARALLEL_SOUND)
                || !StarfarerSettings.isSoundEnabled()
                || !SoundManager.getInstance().isInitialized()) {
            STARTUP_INSTANCE.abort();
            return;
        }
        STARTUP_INSTANCE.beginSession(defaultParallelism(), StartupSoundLoadScheduler::loadStartupSound);
    }

    public static boolean trySubmitStartup(final @Nullable String resourcePath) {
        return STARTUP_INSTANCE.trySubmit(resourcePath);
    }

    public static void awaitStartupSession() {
        STARTUP_INSTANCE.awaitAll();
    }

    public static void abortStartupSession() {
        STARTUP_INSTANCE.abort();
    }

    public static int defaultParallelism() {
        return Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors() / 2));
    }

    public void beginSession(final int parallelism, final SoundLoader loader) {
        if (loader == null) {
            throw new IllegalArgumentException("loader must not be null");
        }
        final int workerCount = Math.max(1, parallelism);
        synchronized (stateLock) {
            if (state == State.ACTIVE || state == State.AWAITING) {
                abortLocked();
            }
            final ExecutorService pool = Executors.newFixedThreadPool(workerCount, runnable -> {
                final Thread thread = new Thread(
                        runnable, "SSOptimizer-SoundLoad-" + WORKER_ID.getAndIncrement());
                thread.setDaemon(true);
                ThreadPoolRegistry.register(thread, "SSOptimizer-SoundLoad", ThreadPoolRegistry.ROLE_WORKER);
                return thread;
            });
            currentSession = new Session(pool, loader, System.nanoTime());
            lastSubmittedCount = 0;
            lastCompletedCount = 0;
            state = State.ACTIVE;
            LOGGER.debug("[SSOptimizer] Startup async sound loader started with " + workerCount + " workers");
        }
    }

    public boolean trySubmit(final @Nullable String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) {
            return false;
        }
        synchronized (stateLock) {
            final Session session = currentSession;
            if (state != State.ACTIVE || session == null) {
                return false;
            }
            if (!session.seenPaths.add(resourcePath)) {
                return true;
            }
            if (session.failedFast) {
                return true;
            }
            session.submittedCount.incrementAndGet();
            session.executor.execute(() -> runTask(session, resourcePath));
            return true;
        }
    }

    public void awaitAll() {
        final Session session;
        final long waitStartNanos = System.nanoTime();
        synchronized (stateLock) {
            if (state != State.ACTIVE || currentSession == null) {
                return;
            }
            state = State.AWAITING;
            session = currentSession;
            if (session.failedFast) {
                session.executor.shutdownNow();
            } else {
                session.executor.shutdown();
            }
        }

        boolean drained = true;
        try {
            if (session.failedFast) {
                drained = session.executor.awaitTermination(FAILED_DRAIN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } else {
                while (!session.executor.awaitTermination(AWAIT_POLL_MILLIS, TimeUnit.MILLISECONDS)) {
                    if (session.failedFast) {
                        session.executor.shutdownNow();
                        drained = session.executor.awaitTermination(FAILED_DRAIN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                        break;
                    }
                }
            }
        } catch (final InterruptedException e) {
            session.aborted = true;
            session.executor.shutdownNow();
            Thread.currentThread().interrupt();
            synchronized (stateLock) {
                if (currentSession == session) {
                    finalizeSessionLocked(session, State.ABORTED);
                }
            }
            throw new RuntimeException("Interrupted while awaiting startup sound loading", e);
        }

        if (!drained) {
            LOGGER.warn("[SSOptimizer] Startup async sound workers did not finish draining within "
                    + FAILED_DRAIN_TIMEOUT_SECONDS + "s after first failure; propagating failure immediately");
        }

        final Throwable failure;
        final int submitted;
        final int completed;
        final long totalElapsedMs;
        final long waitElapsedMs = (System.nanoTime() - waitStartNanos) / 1_000_000L;
        final State nextState = session.failedFast && !drained ? State.ABORTED : State.COMPLETED;
        synchronized (stateLock) {
            failure = session.firstFailure.get();
            submitted = session.submittedCount.get();
            completed = session.completedCount.get();
            totalElapsedMs = (System.nanoTime() - session.startedAtNanos) / 1_000_000L;
            if (currentSession == session) {
                finalizeSessionLocked(session, nextState);
            }
        }

        LOGGER.info("[SSOptimizer] Startup async sound loading finished: sounds=" + completed + "/" + submitted
                + ", awaitMs=" + waitElapsedMs + ", totalWindowMs=" + totalElapsedMs);

        if (failure != null) {
            rethrow(failure);
        }
    }

    public void abort() {
        synchronized (stateLock) {
            if (state == State.ACTIVE || state == State.AWAITING) {
                abortLocked();
            }
        }
    }

    public State state() {
        synchronized (stateLock) {
            return state;
        }
    }

    public int submittedCount() {
        synchronized (stateLock) {
            final Session session = currentSession;
            return session != null ? session.submittedCount.get() : lastSubmittedCount;
        }
    }

    public int completedCount() {
        synchronized (stateLock) {
            final Session session = currentSession;
            return session != null ? session.completedCount.get() : lastCompletedCount;
        }
    }

    private static void runTask(final Session session, final String resourcePath) {
        if (session.aborted || session.failedFast) {
            return;
        }
        try {
            session.loader.load(resourcePath);
        } catch (final Throwable t) {
            if (!session.aborted) {
                if (session.firstFailure.compareAndSet(null, t)) {
                    session.failedFast = true;
                    LOGGER.error("[SSOptimizer] Async startup sound load failed for [" + resourcePath + "]", t);
                } else if (LOGGER.isDebugEnabled()) {
                    LOGGER.debug("[SSOptimizer] Additional startup sound load failure suppressed for [" + resourcePath + "]: " + t);
                }
            }
        } finally {
            session.completedCount.incrementAndGet();
        }
    }

    private void abortLocked() {
        final Session session = currentSession;
        if (session != null) {
            session.aborted = true;
            session.executor.shutdownNow();
            finalizeSessionLocked(session, State.ABORTED);
        } else {
            state = State.ABORTED;
        }
    }

    private void finalizeSessionLocked(final Session session, final State nextState) {
        lastSubmittedCount = session.submittedCount.get();
        lastCompletedCount = session.completedCount.get();
        session.seenPaths.clear();
        currentSession = null;
        state = nextState;
    }

    private static void rethrow(final Throwable failure) {
        if (failure instanceof Error error) {
            throw error;
        }
        if (failure instanceof RuntimeException runtimeException) {
            throw runtimeException;
        }
        throw new RuntimeException("Async startup sound loading failed", failure);
    }

    private static void loadStartupSound(final String soundPath) {
        final byte[] bytes;
        try (InputStream stream = ResourceLoader.getInstance().openStream(soundPath)) {
            if (stream == null) {
                throw new RuntimeException("Sound with filename [" + soundPath + "] not found or failed to load");
            }
            bytes = stream.readAllBytes();
        } catch (final RuntimeException e) {
            throw e;
        } catch (final IOException e) {
            throw new RuntimeException("Sound with filename [" + soundPath + "] not found or failed to load", e);
        }

        final int dotIndex = soundPath.lastIndexOf('.');
        final String extension = dotIndex >= 0 ? soundPath.substring(dotIndex + 1) : "";
        new Sound(soundPath, extension, new ByteArrayInputStream(bytes));
    }

    private static final class Session {

        private final ExecutorService executor;
        private final SoundLoader     loader;

        private final long       startedAtNanos;
        private volatile boolean failedFast;
        private volatile boolean aborted;

        private final Set<String>   seenPaths      = new HashSet<>();
        private final AtomicInteger submittedCount = new AtomicInteger();
        private final AtomicInteger completedCount = new AtomicInteger();

        private final AtomicReference<@Nullable Throwable> firstFailure = new AtomicReference<>();

        private Session(final ExecutorService executor,
                        final SoundLoader loader,
                        final long startedAtNanos) {
            this.executor = executor;
            this.loader = loader;
            this.startedAtNanos = startedAtNanos;
        }

    }

}
