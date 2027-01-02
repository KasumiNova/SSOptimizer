package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

final class ParallelImagePreloadQueueTrackerTest {

    @AfterEach
    void tearDown() {
        ParallelImagePreloadQueueTracker.clearPending();
    }

    @Test
    void enqueueDeduplicatesNormalizedPathsAndMaintainsFifoOrder() {
        final List<String> queue = new ArrayList<>();
        final Map<String, BufferedImage> results = new HashMap<>();
        final BufferedImage sentinel = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);

        ParallelImagePreloadQueueTracker.enqueueImage(queue, "graphics\\ships\\a.png", 1L);
        ParallelImagePreloadQueueTracker.enqueueImage(queue, "graphics/ships/a.png", 1L);
        ParallelImagePreloadQueueTracker.enqueueImage(queue, "graphics/ships/b.png", 1L);

        final ParallelImagePreloadQueueTracker.QueuedImage first = ParallelImagePreloadQueueTracker.dequeueImage(queue, results, sentinel, 1L);
        assertNotNull(first);
        assertEquals("graphics/ships/a.png", first.normalizedKey());
        assertEquals("graphics\\ships\\a.png", first.rawPath());
        assertSame(sentinel, results.get("graphics/ships/a.png"));

        final ParallelImagePreloadQueueTracker.QueuedImage second = ParallelImagePreloadQueueTracker.dequeueImage(queue, results, sentinel, 1L);
        assertNotNull(second);
        assertEquals("graphics/ships/b.png", second.normalizedKey());
        assertNull(ParallelImagePreloadQueueTracker.dequeueImage(queue, results, sentinel, 1L));
    }

    @Test
    void claimQueuedImageRemovesTargetBeforeBackgroundWorkersAndPreventsDuplicateClaim() {
        final List<String> queue = new ArrayList<>();
        final Map<String, BufferedImage> results = new HashMap<>();
        final BufferedImage sentinel = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);

        ParallelImagePreloadQueueTracker.enqueueImage(queue, "graphics/ships/first.png", 1L);
        ParallelImagePreloadQueueTracker.enqueueImage(queue, "graphics/ships/second.png", 1L);
        ParallelImagePreloadQueueTracker.enqueueImage(queue, "graphics\\ships\\third.png", 1L);

        final ParallelImagePreloadQueueTracker.QueuedImage claimed = ParallelImagePreloadQueueTracker.claimQueuedImage(queue, results, sentinel,
                "graphics/ships/third.png", 1L);
        assertNotNull(claimed);
        assertEquals("graphics\\ships\\third.png", claimed.rawPath());
        assertSame(sentinel, results.get("graphics/ships/third.png"));

        assertNull(ParallelImagePreloadQueueTracker.claimQueuedImage(queue, results, sentinel, "graphics/ships/third.png", 1L));
        final ParallelImagePreloadQueueTracker.QueuedImage first = ParallelImagePreloadQueueTracker.dequeueImage(queue, results, sentinel, 1L);
        assertNotNull(first);
        assertEquals("graphics/ships/first.png", first.normalizedKey());
        final ParallelImagePreloadQueueTracker.QueuedImage second = ParallelImagePreloadQueueTracker.dequeueImage(queue, results, sentinel, 1L);
        assertNotNull(second);
        assertEquals("graphics/ships/second.png", second.normalizedKey());
        assertNull(ParallelImagePreloadQueueTracker.dequeueImage(queue, results, sentinel, 1L));
    }

    @Test
    void generationIsolationPreventsStaleWorkerFromStealingOrCompletingNewSessionItems() {
        final List<String> queue = new ArrayList<>();
        final Map<String, BufferedImage> results = new HashMap<>();
        final BufferedImage sentinel = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        final BufferedImage decoded = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);

        ParallelImagePreloadQueueTracker.enqueueImage(queue, "graphics\\ships\\hero.png", 2L);

        assertNull(ParallelImagePreloadQueueTracker.dequeueImage(queue, results, sentinel, 1L));
        assertNull(ParallelImagePreloadQueueTracker.claimQueuedImage(queue, results, sentinel, "graphics/ships/hero.png", 1L));

        final ParallelImagePreloadQueueTracker.QueuedImage item = ParallelImagePreloadQueueTracker.dequeueImage(queue, results, sentinel, 2L);
        assertNotNull(item);
        results.put(item.normalizedKey(), decoded);
        ParallelImagePreloadQueueTracker.completeImage(item.normalizedKey(), 2L);

        assertSame(decoded, ParallelImagePreloadQueueTracker.awaitImage(results, "graphics/ships/hero.png", sentinel));
    }

}
