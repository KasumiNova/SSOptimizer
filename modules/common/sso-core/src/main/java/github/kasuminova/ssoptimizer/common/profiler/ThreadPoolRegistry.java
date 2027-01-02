package github.kasuminova.ssoptimizer.common.profiler;

import org.jspecify.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

public final class ThreadPoolRegistry {

    public static final String ROLE_WORKER        = "worker";
    public static final String ROLE_SHARED_WORKER = "shared_worker";

    private static final ConcurrentHashMap<Long, Entry> REGISTERED = new ConcurrentHashMap<>();

    private record Entry(
            WeakReference<Thread> threadRef,
            long javaThreadId,
            String threadName,
            String poolName,
            String role
    ) {
    }

    private ThreadPoolRegistry() {
    }

    public static void register(final Thread thread, final @Nullable String poolName, final @Nullable String role) {
        Objects.requireNonNull(thread, "thread");
        if (poolName == null || poolName.isBlank()) {
            return;
        }
        final String normalizedRole = role == null || role.isBlank() ? ROLE_WORKER : role;
        final long tid = thread.threadId();
        final String threadName = thread.getName();
        final Entry entry = new Entry(new WeakReference<>(thread), tid, threadName, poolName, normalizedRole);
        REGISTERED.put(tid, entry);
        emitSingle(GameFrameTelemetry.activeSessionId(), entry);
    }

    static void emitPeriodicEvents(final long sessionId) {
        final Iterator<Map.Entry<Long, Entry>> iterator = REGISTERED.entrySet().iterator();
        while (iterator.hasNext()) {
            final Entry entry = iterator.next().getValue();
            final Thread thread = entry.threadRef().get();
            if (thread == null || thread.getState() == Thread.State.TERMINATED) {
                iterator.remove();
                continue;
            }
            emitSingle(sessionId, entry);
        }
    }

    private static void emitSingle(final long sessionId, final Entry entry) {
        final SsoJfrEvents.SsoThreadPoolEvent event = new SsoJfrEvents.SsoThreadPoolEvent();
        if (!event.isEnabled()) {
            return;
        }
        event.sessionId = sessionId;
        event.javaThreadId = entry.javaThreadId();
        event.threadName = entry.threadName();
        event.poolName = entry.poolName();
        event.role = entry.role();
        event.commit();
    }

}
