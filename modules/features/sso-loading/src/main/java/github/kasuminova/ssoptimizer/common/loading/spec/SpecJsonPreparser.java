package github.kasuminova.ssoptimizer.common.loading.spec;

import com.fs.starfarer.loading.LoadingUtils;
import github.kasuminova.ssoptimizer.common.concurrent.StartupWorkers;
import github.kasuminova.ssoptimizer.common.logging.LoadingTraceContext;
import org.apache.log4j.Logger;
import org.json.JSONException;
import org.json.JSONObject;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

public final class SpecJsonPreparser {

    private static final Logger        LOGGER   = Logger.getLogger(SpecJsonPreparser.class);
    private static final AtomicBoolean REPORTED = new AtomicBoolean();

    private static final int MIN_WINDOW_SIZE = 4;
    private static final int MAX_WINDOW_SIZE = 16;

    private static final ThreadLocal<@Nullable Session> CURRENT_SESSION = new ThreadLocal<>();

    private SpecJsonPreparser() {
    }

    public static int defaultWindowSize() {
        return resolveWindowSize(StartupWorkers.defaultParallelism());
    }

    static int resolveWindowSize(final int startupParallelism) {
        return Math.min(MAX_WINDOW_SIZE, Math.max(MIN_WINDOW_SIZE, startupParallelism * 2));
    }

    public static Session openSession() {
        return openSession(defaultWindowSize());
    }

    public static Session openSession(final int windowSize) {
        int effectiveWindow = windowSize;
        if (effectiveWindow > 1 && StartupWorkers.isStartupWorkerThread()) {
            LOGGER.warn("[SSOptimizer] SpecJsonPreparser 在 StartupWorkers 线程中被嵌套调用，已改为当前线程串行读取以避免死锁");
            effectiveWindow = 1;
        }
        return openSession(
                effectiveWindow,
                StartupWorkers::submit,
                LoadingUtils::readJSON,
                SpecJsonPreparser::isCurrentTaskAborted
        );
    }

    static Session openSession(final int windowSize,
                               final Function<Callable<JSONObject>, Future<JSONObject>> submitter,
                               final JsonReader reader,
                               final BooleanSupplier aborted) {
        final Session previous = CURRENT_SESSION.get();
        final Session session = new Session(windowSize, submitter, reader, aborted, previous);
        CURRENT_SESSION.set(session);
        return session;
    }

    public static void enqueueCurrentSession(final @Nullable List<String> paths) {
        final Session session = CURRENT_SESSION.get();
        if (session != null) {
            session.enqueue(paths);
        }
    }

    public static void load(final @Nullable List<String> paths, final SpecLoader loader)
            throws IOException, JSONException {
        load(paths, defaultWindowSize(), loader);
    }

    public static void load(final @Nullable List<String> paths, final int windowSize, final SpecLoader loader)
            throws IOException, JSONException {
        Objects.requireNonNull(loader, "loader");
        if (paths == null || paths.isEmpty()) {
            return;
        }
        try (Session session = openSession(windowSize)) {
            session.enqueue(paths);
            for (final String path : paths) {
                session.checkNotAborted();
                final Pending headBefore = session.peekHeadIfMatches(path);
                loader.load(path);
                // 防止单条 Spec 因提前跳过而未调用 readJSON，导致后续滑动窗口一直错位。
                session.discardIfSameHead(headBefore);
            }
        }
    }

    public static JSONObject readJson(final @Nullable String path) throws IOException, JSONException {
        final Session session = CURRENT_SESSION.get();
        if (session == null) {
            return LoadingUtils.readJSON(path);
        }
        return session.read(path);
    }

    private static boolean isCurrentTaskAborted() {
        return SpecLoadScheduler.isCurrentTaskAborted() || Thread.currentThread().isInterrupted();
    }

    public static final class Session implements AutoCloseable {

        private final Function<Callable<JSONObject>, Future<JSONObject>> submitter;

        private final JsonReader      reader;
        private final BooleanSupplier aborted;

        private final int windowSize;
        private boolean   closed;

        private final @Nullable Session previous;

        private final ArrayDeque<String>  remainingPaths;
        private final ArrayDeque<Pending> pending;

        private Session(final int windowSize,
                        final Function<Callable<JSONObject>, Future<JSONObject>> submitter,
                        final JsonReader reader,
                        final BooleanSupplier aborted,
                        final @Nullable Session previous) {
            this.windowSize = Math.max(1, windowSize);
            this.submitter = Objects.requireNonNull(submitter, "submitter");
            this.reader = Objects.requireNonNull(reader, "reader");
            this.aborted = Objects.requireNonNull(aborted, "aborted");
            this.previous = previous;
            this.remainingPaths = new ArrayDeque<>();
            this.pending = new ArrayDeque<>(this.windowSize);
        }

        public void enqueue(final @Nullable List<String> paths) {
            if (closed || windowSize <= 1 || paths == null || paths.isEmpty()) {
                return;
            }
            checkNotAborted();
            for (final String path : paths) {
                if (path != null && !path.isEmpty()) {
                    remainingPaths.addLast(path);
                }
            }
            refillWindow();
        }

        JSONObject read(final @Nullable String path) throws IOException, JSONException {
            checkNotAborted();
            if (windowSize <= 1 || path == null || pending.isEmpty()) {
                return reader.read(path);
            }

            final Pending matched = takeMatchingPending(path);
            if (matched == null) {
                return reader.read(path);
            }

            final JSONObject result;
            try {
                result = awaitPending(matched);
            } catch (final Throwable t) {
                matched.future().cancel(true);
                throw t;
            }
            if (!aborted.getAsBoolean()) {
                refillWindow();
            }
            return result;
        }

        void checkNotAborted() {
            if (aborted.getAsBoolean()) {
                throw new SpecLoadScheduler.TaskAbortedException("Spec loading aborted during JSON pre-parsing");
            }
        }

        @Nullable
        Pending peekHeadIfMatches(final String path) {
            final Pending head = pending.peekFirst();
            return head != null && head.path().equals(path) ? head : null;
        }

        void discardIfSameHead(final @Nullable Pending expectedHead) {
            if (expectedHead != null && pending.peekFirst() == expectedHead) {
                pending.removeFirst();
                expectedHead.future().cancel(true);
                if (!aborted.getAsBoolean()) {
                    refillWindow();
                }
            }
        }

        private @Nullable Pending takeMatchingPending(final String path) {
            final Pending head = pending.peekFirst();
            if (head != null && head.path().equals(path)) {
                return pending.removeFirst();
            }

            int matchIndex = -1;
            int index = 0;
            for (final Pending entry : pending) {
                if (entry.path().equals(path)) {
                    matchIndex = index;
                    break;
                }
                index++;
            }
            if (matchIndex < 0) {
                return null;
            }

            // 目标位于窗口靠后位置时，先取消并丢弃已跳过的前缀条目以保持队列同步。
            for (int i = 0; i < matchIndex; i++) {
                final Pending skipped = pending.removeFirst();
                skipped.future().cancel(true);
            }
            return pending.removeFirst();
        }

        private void refillWindow() {
            while (!closed && pending.size() < windowSize && !remainingPaths.isEmpty()) {
                checkNotAborted();
                final String nextPath = remainingPaths.removeFirst();
                final AtomicReference<LoadingTraceContext.CapturedTrace> capturedRef = new AtomicReference<>(LoadingTraceContext.CapturedTrace.EMPTY);
                final Future<JSONObject> future = submitter.apply(() -> {
                    final LoadingTraceContext.CaptureSession capture = LoadingTraceContext.beginCapture();
                    try {
                        return reader.read(nextPath);
                    } finally {
                        capturedRef.set(capture.finish());
                    }
                });
                pending.addLast(new Pending(nextPath, future, capturedRef));
            }
        }

        private JSONObject awaitPending(final Pending request) throws IOException, JSONException {
            try {
                final JSONObject json = request.future().get();
                LoadingTraceContext.replayCaptured(request.capturedAccesses().get());
                if (REPORTED.compareAndSet(false, true)) {
                    LOGGER.debug("[SSOptimizer] Parallel spec JSON pre-parsing active with window " + windowSize);
                }
                return json;
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                if (aborted.getAsBoolean()) {
                    throw new SpecLoadScheduler.TaskAbortedException("Spec loading aborted while reading " + request.path());
                }
                throw new IOException("Interrupted while reading spec JSON " + request.path(), e);
            } catch (final CancellationException e) {
                if (aborted.getAsBoolean()) {
                    throw new SpecLoadScheduler.TaskAbortedException("Spec loading aborted while reading " + request.path());
                }
                throw e;
            } catch (final ExecutionException e) {
                LoadingTraceContext.replayCaptured(request.capturedAccesses().get());
                rethrowFailure(request.path(), e.getCause() != null ? e.getCause() : e);
                throw new AssertionError("unreachable");
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            for (final Pending entry : pending) {
                entry.future().cancel(true);
            }
            pending.clear();
            remainingPaths.clear();
            if (previous == null) {
                CURRENT_SESSION.remove();
            } else {
                CURRENT_SESSION.set(previous);
            }
        }

    }

    private static void rethrowFailure(final String path, final Throwable failure) throws IOException, JSONException {
        if (failure instanceof IOException ioException) {
            throw ioException;
        }
        if (failure instanceof JSONException jsonException) {
            throw jsonException;
        }
        if (failure instanceof RuntimeException runtimeException) {
            throw runtimeException;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        throw new IOException("Unexpected spec JSON read failure for " + path, failure);
    }

    @FunctionalInterface
    public interface SpecLoader { void load(String path) throws IOException, JSONException; }

    @FunctionalInterface
    interface JsonReader { JSONObject read(@Nullable String path) throws IOException, JSONException; }

    record Pending(
            String path,
            Future<JSONObject> future,
            AtomicReference<LoadingTraceContext.CapturedTrace> capturedAccesses
    ) {
    }

}
