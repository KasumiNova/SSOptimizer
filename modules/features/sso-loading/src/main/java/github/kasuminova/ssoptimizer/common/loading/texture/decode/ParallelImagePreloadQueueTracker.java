package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import github.kasuminova.ssoptimizer.util.io.ResourcePaths;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.awt.image.BufferedImage;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;

public final class ParallelImagePreloadQueueTracker {

    private static final Logger LOGGER           = Logger.getLogger(ParallelImagePreloadQueueTracker.class);
    private static final Object IMAGE_QUEUE_LOCK = new Object();
    private static final Object BYTE_QUEUE_LOCK  = new Object();

    private static final LinkedHashMap<String, QueuedImage> QUEUED_IMAGES         = new LinkedHashMap<>();
    private static final Map<String, TrackedLatch>          PENDING_IMAGE_LATCHES = new ConcurrentHashMap<>();
    private static final Map<String, CountDownLatch>        PENDING_BYTE_LATCHES  = new ConcurrentHashMap<>();

    record QueuedImage(long generation, String normalizedKey, String rawPath) {
    }

    private record TrackedLatch(long generation, CountDownLatch latch) {
    }

    private ParallelImagePreloadQueueTracker() {
    }

    public static void enqueueImage(final @Nullable List<String> queue, final @Nullable String path, final long generation) {
        enqueueImage(queue, path, generation, null);
    }

    public static void enqueueImage(final @Nullable List<String> queue,
                                    final @Nullable String path,
                                    final long generation,
                                    final @Nullable Runnable onTrackLocked) {
        if (queue == null || path == null) {
            return;
        }
        final String key = normalizeKey(path);
        synchronized (IMAGE_QUEUE_LOCK) {
            final TrackedLatch existing = PENDING_IMAGE_LATCHES.get(key);
            if (existing != null && existing.generation() == generation) {
                return;
            }
            if (existing != null) {
                existing.latch().countDown();
            }
            if (onTrackLocked != null) {
                onTrackLocked.run();
            }
            PENDING_IMAGE_LATCHES.put(key, new TrackedLatch(generation, new CountDownLatch(1)));
            QUEUED_IMAGES.put(key, new QueuedImage(generation, key, path));
        }
    }

    public static void enqueueBytes(final @Nullable List<String> queue, final @Nullable String path) {
        if (queue == null || path == null) {
            return;
        }

        synchronized (BYTE_QUEUE_LOCK) {
            PENDING_BYTE_LATCHES.putIfAbsent(path, new CountDownLatch(1));
            queue.add(path);
        }
    }

    public static @Nullable BufferedImage awaitImage(final @Nullable Map<String, BufferedImage> resultMap,
                                                     final @Nullable String path,
                                                     final @Nullable BufferedImage sentinel) {
        if (resultMap == null || path == null) {
            return null;
        }

        final String key = normalizeKey(path);
        final TrackedLatch tracked = PENDING_IMAGE_LATCHES.get(key);
        if (tracked != null) {
            try {
                tracked.latch().await();
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                LOGGER.debug("[SSOptimizer] Interrupted while awaiting preloaded image: " + path, e);
                return null;
            }
        }

        final BufferedImage image = resultMap.get(key);
        if (image != null && image != sentinel) {
            resultMap.remove(key);
            return image;
        }
        return null;
    }

    public static byte @Nullable [] awaitBytes(final @Nullable Map<String, byte[]> resultMap,
                                               final @Nullable String path,
                                               final byte @Nullable [] sentinel) {
        if (resultMap == null || path == null) {
            return null;
        }

        final CountDownLatch latch = PENDING_BYTE_LATCHES.get(path);
        if (latch != null) {
            try {
                latch.await();
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                LOGGER.debug("[SSOptimizer] Interrupted while awaiting preloaded bytes: " + path, e);
                return null;
            }
        }

        final byte[] bytes = resultMap.get(path);
        if (bytes != null && bytes != sentinel) {
            resultMap.remove(path);
            return bytes;
        }
        return null;
    }

    // 无论是否写入结果都必须调用完成方法，否则等待方不会唤醒。
    public static void completeImage(final @Nullable String normalizedKey, final long expectedGeneration) {
        if (normalizedKey == null) {
            return;
        }
        final String key = normalizeKey(normalizedKey);
        synchronized (IMAGE_QUEUE_LOCK) {
            final TrackedLatch tracked = PENDING_IMAGE_LATCHES.get(key);
            if (tracked != null && tracked.generation() == expectedGeneration) {
                PENDING_IMAGE_LATCHES.remove(key, tracked);
                tracked.latch().countDown();
            }
        }
    }

    public static void completeBytes(final @Nullable String path) {
        if (path == null) {
            return;
        }
        final CountDownLatch latch;
        synchronized (BYTE_QUEUE_LOCK) {
            latch = PENDING_BYTE_LATCHES.remove(path);
        }
        if (latch != null) {
            latch.countDown();
        }
    }

    static @Nullable QueuedImage dequeueImage(final @Nullable List<String> queue,
                                              final @Nullable Map<String, BufferedImage> resultMap,
                                              final BufferedImage sentinel,
                                              final long expectedGeneration) {
        if (queue == null || resultMap == null) {
            return null;
        }

        synchronized (IMAGE_QUEUE_LOCK) {
            final Iterator<Map.Entry<String, QueuedImage>> it = QUEUED_IMAGES.entrySet().iterator();
            while (it.hasNext()) {
                final QueuedImage queued = it.next().getValue();
                if (queued.generation() < expectedGeneration) {
                    it.remove();
                    continue;
                }
                if (queued.generation() != expectedGeneration) {
                    // 队列中仅剩更新会话的任务，旧会话工作线程立即退出，禁止跨代窃取。
                    return null;
                }
                it.remove();
                resultMap.put(queued.normalizedKey(), sentinel);
                return queued;
            }
            return null;
        }
    }

    static @Nullable QueuedImage claimQueuedImage(final @Nullable List<String> queue,
                                                  final @Nullable Map<String, BufferedImage> resultMap,
                                                  final BufferedImage sentinel,
                                                  final @Nullable String pathOrNormalizedKey,
                                                  final long expectedGeneration) {
        if (queue == null || resultMap == null || pathOrNormalizedKey == null) {
            return null;
        }
        final String key = normalizeKey(pathOrNormalizedKey);
        synchronized (IMAGE_QUEUE_LOCK) {
            final QueuedImage queued = QUEUED_IMAGES.get(key);
            if (queued == null || queued.generation() != expectedGeneration) {
                return null;
            }
            QUEUED_IMAGES.remove(key);
            resultMap.put(key, sentinel);
            return queued;
        }
    }

    static @Nullable String dequeueBytes(final @Nullable List<String> queue,
                                         final @Nullable Map<String, byte[]> resultMap,
                                         final byte[] sentinel) {
        if (queue == null || resultMap == null) {
            return null;
        }

        synchronized (BYTE_QUEUE_LOCK) {
            if (queue.isEmpty()) {
                return null;
            }

            final String path = queue.remove(0);
            resultMap.put(path, sentinel);
            return path;
        }
    }

    public static void clearPending() {
        clearPendingUpTo(Long.MAX_VALUE);
    }

    public static void clearPendingUpTo(final long maxGenerationInclusive) {
        synchronized (IMAGE_QUEUE_LOCK) {
            QUEUED_IMAGES.values().removeIf(item -> item.generation() <= maxGenerationInclusive);
            final Iterator<Map.Entry<String, TrackedLatch>> it = PENDING_IMAGE_LATCHES.entrySet().iterator();
            while (it.hasNext()) {
                final TrackedLatch tracked = it.next().getValue();
                if (tracked.generation() <= maxGenerationInclusive) {
                    it.remove();
                    tracked.latch().countDown();
                }
            }
        }
        synchronized (BYTE_QUEUE_LOCK) {
            for (final CountDownLatch latch : PENDING_BYTE_LATCHES.values()) {
                latch.countDown();
            }
            PENDING_BYTE_LATCHES.clear();
        }
    }

    static String normalizeKey(final String path) {
        final String normalized = ResourcePaths.normalize(path);
        return normalized.isEmpty() ? path : normalized;
    }

}
