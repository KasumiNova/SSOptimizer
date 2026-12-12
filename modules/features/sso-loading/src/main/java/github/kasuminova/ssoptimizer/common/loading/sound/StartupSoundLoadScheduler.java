package github.kasuminova.ssoptimizer.common.loading.sound;

import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.util.ResourceLoader;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import org.apache.log4j.Logger;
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

/**
 * 启动期音频异步加载状态机。
 * 在 {@code ResourceLoaderState.init} 入口进入 {@link State#ACTIVE} 后，
 * {@code queueResource(SOUND)} 提交的音频立即由固定平台线程池并发读取与解码，
 * 不阻塞 {@code ModPlugin.onApplicationLoad()}，并在收尾阶段 {@link #awaitAll()} 统一同步并重抛首个异常。
 */
public final class StartupSoundLoadScheduler {
    private static final Logger LOGGER = Logger.getLogger(StartupSoundLoadScheduler.class);

    private static final StartupSoundLoadScheduler STARTUP_INSTANCE = new StartupSoundLoadScheduler();
    private static final AtomicInteger WORKER_ID = new AtomicInteger(1);

    private final Object stateLock = new Object();

    private State state = State.IDLE;
    private Session currentSession;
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
    public interface SoundLoader {
        void load(String resourcePath) throws Exception;
    }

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

    public static boolean trySubmitStartup(final String resourcePath) {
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
                return thread;
            });
            currentSession = new Session(pool, loader, System.nanoTime());
            lastSubmittedCount = 0;
            lastCompletedCount = 0;
            state = State.ACTIVE;
            LOGGER.debug("[SSOptimizer] Startup async sound loader started with " + workerCount + " workers");
        }
    }

    public boolean trySubmit(final String resourcePath) {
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
            session.executor.shutdown();
        }

        try {
            while (!session.executor.awaitTermination(60L, TimeUnit.SECONDS)) {
                // 等待全部已提交音频解码任务自然完成，避免半途放弃已提交任务。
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

        final Throwable failure;
        final int submitted;
        final int completed;
        final long totalElapsedMs;
        final long waitElapsedMs = (System.nanoTime() - waitStartNanos) / 1_000_000L;
        synchronized (stateLock) {
            failure = session.firstFailure.get();
            submitted = session.submittedCount.get();
            completed = session.completedCount.get();
            totalElapsedMs = (System.nanoTime() - session.startedAtNanos) / 1_000_000L;
            if (currentSession == session) {
                finalizeSessionLocked(session, State.COMPLETED);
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
            return currentSession != null ? currentSession.submittedCount.get() : lastSubmittedCount;
        }
    }

    public int completedCount() {
        synchronized (stateLock) {
            return currentSession != null ? currentSession.completedCount.get() : lastCompletedCount;
        }
    }

    private static void runTask(final Session session, final String resourcePath) {
        if (session.aborted) {
            return;
        }
        try {
            session.loader.load(resourcePath);
        } catch (final Throwable t) {
            if (!session.aborted) {
                LOGGER.error("[SSOptimizer] Async startup sound load failed for [" + resourcePath + "]", t);
                session.firstFailure.compareAndSet(null, t);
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
        private final SoundLoader loader;
        private final long startedAtNanos;
        private final Set<String> seenPaths = new HashSet<>();
        private final AtomicInteger submittedCount = new AtomicInteger();
        private final AtomicInteger completedCount = new AtomicInteger();
        private final AtomicReference<Throwable> firstFailure = new AtomicReference<>();
        private volatile boolean aborted;

        private Session(final ExecutorService executor,
                        final SoundLoader loader,
                        final long startedAtNanos) {
            this.executor = executor;
            this.loader = loader;
            this.startedAtNanos = startedAtNanos;
        }
    }
}
