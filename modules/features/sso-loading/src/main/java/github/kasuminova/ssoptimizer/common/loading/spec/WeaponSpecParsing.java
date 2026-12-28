package github.kasuminova.ssoptimizer.common.loading.spec;

import com.fs.starfarer.loading.LoadingUtils;
import github.kasuminova.ssoptimizer.common.concurrent.StartupWorkers;
import org.apache.log4j.Logger;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

public final class WeaponSpecParsing {
    private static final Logger LOGGER = Logger.getLogger(WeaponSpecParsing.class);
    private static final int DEFAULT_PARALLELISM = 4;
    private static final ThreadLocal<Pending> CURRENT = new ThreadLocal<>();
    private static final AtomicBoolean REPORTED = new AtomicBoolean();

    private WeaponSpecParsing() {
    }

    public static int parallelism() {
        final int processors = Runtime.getRuntime().availableProcessors();
        return Math.clamp(DEFAULT_PARALLELISM, 1, processors);
    }

    public static void load(final List<String> paths, final int parallelism, final SpecLoader loader)
            throws IOException, JSONException {
        final Iterator<String> files = paths.iterator();
        final ArrayDeque<Pending> pending = new ArrayDeque<>();
        try {
            while (files.hasNext() || !pending.isEmpty()) {
                if (SpecLoadScheduler.isCurrentTaskAborted() || Thread.currentThread().isInterrupted()) {
                    throw new SpecLoadScheduler.TaskAbortedException("Spec loading aborted during weapon spec parsing");
                }
                while (pending.size() < parallelism && files.hasNext()) {
                    final String path = files.next();
                    pending.addLast(new Pending(path, StartupWorkers.submit(() -> LoadingUtils.readJSON(path))));
                }

                final Pending request = pending.getFirst();
                final Pending previous = CURRENT.get();
                CURRENT.set(request);
                try {
                    loader.load(request.path());
                } finally {
                    if (previous == null) {
                        CURRENT.remove();
                    } else {
                        CURRENT.set(previous);
                    }
                }
                pending.removeFirst();
            }
        } finally {
            for (final Pending request : pending) {
                request.json().cancel(true);
            }
        }
    }

    public static JSONObject readJson(final String path) throws IOException, JSONException {
        final Pending request = CURRENT.get();
        if (request == null || !request.path().equals(path)) {
            return LoadingUtils.readJSON(path);
        }

        CURRENT.remove();
        try {
            final JSONObject json = request.json().get();
            if (REPORTED.compareAndSet(false, true)) {
                LOGGER.debug("[SSOptimizer] Parallel weapon spec parsing active");
            }
            return json;
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while reading weapon spec " + path, e);
        } catch (final ExecutionException e) {
            final Throwable failure = e.getCause();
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
            throw new IOException("Unexpected weapon spec read failure", failure);
        }
    }

    @FunctionalInterface
    public interface SpecLoader {
        void load(String path) throws IOException, JSONException;
    }

    private record Pending(String path, Future<JSONObject> json) {
    }
}
