package github.kasuminova.ssoptimizer.common.save;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class MemoryRefResolveGuardPendingQueueTest {

    private static MemoryRefResolveGuard.PendingResolution resolution() {
        return new MemoryRefResolveGuard.PendingResolution() {
            @Override
            public void ssoptimizer$rerunResolution() {
            }

            @Override
            public boolean equals(final Object obj) {
                return obj instanceof MemoryRefResolveGuard.PendingResolution;
            }

            @Override
            public int hashCode() {
                return 0;
            }
        };
    }

    @Test
    void deduplicatesByIdentityAndPreservesInsertionOrder() {
        final MemoryRefResolveGuard.PendingQueue queue = new MemoryRefResolveGuard.PendingQueue();
        final MemoryRefResolveGuard.PendingResolution first = resolution();
        final MemoryRefResolveGuard.PendingResolution second = resolution();
        final MemoryRefResolveGuard.PendingResolution third = resolution();

        assertTrue(queue.add(first));
        assertTrue(queue.add(second));
        assertTrue(queue.add(third));
        assertFalse(queue.add(first));
        assertFalse(queue.add(second));

        assertEquals(List.of(first, second, third), queue.drain());
    }

    @Test
    void drainClearsQueueAndSeenSet() {
        final MemoryRefResolveGuard.PendingQueue queue = new MemoryRefResolveGuard.PendingQueue();
        final MemoryRefResolveGuard.PendingResolution memory = resolution();
        assertTrue(queue.add(memory));
        assertEquals(List.of(memory), queue.drain());
        assertEquals(List.of(), queue.drain());
        assertTrue(queue.add(memory));
        assertEquals(List.of(memory), queue.drain());
    }

    @Test
    void clearResetsSeenSet() {
        final MemoryRefResolveGuard.PendingQueue queue = new MemoryRefResolveGuard.PendingQueue();
        final MemoryRefResolveGuard.PendingResolution memory = resolution();
        assertTrue(queue.add(memory));
        queue.clear();
        assertEquals(List.of(), queue.drain());
        assertTrue(queue.add(memory));
        assertEquals(List.of(memory), queue.drain());
    }

    @Test
    void ignoresNull() {
        final MemoryRefResolveGuard.PendingQueue queue = new MemoryRefResolveGuard.PendingQueue();
        assertFalse(queue.add(null));
        assertEquals(List.of(), queue.drain());
    }
}
