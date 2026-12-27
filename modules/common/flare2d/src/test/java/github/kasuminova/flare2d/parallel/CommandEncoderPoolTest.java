package github.kasuminova.flare2d.parallel;

import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommandEncoderPoolTest {

    @Test
    void acquiresInLifoOrderToKeepHotEncodersInCache() {
        final CommandEncoderPool pool = new CommandEncoderPool(4, 16, 1024, 65536);
        final CommandEncoder e1 = pool.acquire();
        final CommandEncoder e2 = pool.acquire();
        final CommandEncoder e3 = pool.acquire();
        assertEquals(3, pool.borrowedCount());
        assertEquals(0, pool.idleCount());

        pool.releaseUnused(e1);
        pool.releaseUnused(e2);
        pool.releaseUnused(e3);
        assertEquals(0, pool.borrowedCount());
        assertEquals(3, pool.idleCount());

        assertSame(e3, pool.acquire());
        assertSame(e2, pool.acquire());
        assertSame(e1, pool.acquire());
    }

    @Test
    void respectsMaxPooledCapacityAndDiscardsOverflow() {
        final CommandEncoderPool pool = new CommandEncoderPool(2, 16, 1024, 65536);
        final CommandEncoder e1 = pool.acquire();
        final CommandEncoder e2 = pool.acquire();
        final CommandEncoder e3 = pool.acquire();

        pool.releaseUnused(e1);
        pool.releaseUnused(e2);
        pool.releaseUnused(e3);

        assertEquals(0, pool.borrowedCount());
        assertEquals(2, pool.idleCount());
        assertSame(e2, pool.acquire());
        assertSame(e1, pool.acquire());
    }

    @Test
    void enforcesMaxTotalRetainedDataBytesCap() {
        final CommandEncoderPool pool = new CommandEncoderPool(8, 16, 1024, 4096, 2048);
        final CommandEncoder e1 = pool.acquire();
        final CommandEncoder e2 = pool.acquire();
        final CommandEncoder e3 = pool.acquire();
        e1.uploadBuffer(1, 1, 0L, 16, (dst, off) -> dst.putLong(off, 1L));
        e2.uploadBuffer(1, 1, 0L, 16, (dst, off) -> dst.putLong(off, 2L));
        e3.uploadBuffer(1, 1, 0L, 16, (dst, off) -> dst.putLong(off, 3L));

        pool.releaseUnused(e1);
        pool.releaseUnused(e2);
        pool.releaseUnused(e3);

        assertEquals(2, pool.idleCount());
        assertEquals(2048L, pool.pooledDataBytes());

        final CommandEncoder reused = pool.acquire();
        assertSame(e2, reused);
        assertEquals(1024L, pool.pooledDataBytes());
        pool.releaseUnused(reused);
        assertEquals(2048L, pool.pooledDataBytes());
    }

    @Test
    void sealReleaseReturnsEncoderOnceAndRejectsDoubleReleaseUnused() {
        final CommandEncoderPool pool = new CommandEncoderPool(2, 16, 1024, 65536);
        final CommandEncoder encoder = pool.acquire();
        encoder.recordLegacy(() -> { });
        final CommandSegment segment = pool.sealToPool(encoder);

        assertThrows(IllegalStateException.class, () -> pool.releaseUnused(encoder));
        segment.release();
        segment.release();

        assertEquals(0, pool.borrowedCount());
        assertEquals(1, pool.idleCount());
        final CommandEncoder reused = pool.acquire();
        assertSame(encoder, reused);
        assertTrue(reused.isEmpty());
    }

    @Test
    void supportsConcurrentAcquireAndReleaseWithoutCountDrift() throws Exception {
        final CommandEncoderPool pool = new CommandEncoderPool(16, 16, 1024, 65536);
        final int threads = 8;
        final int iterations = 2000;
        final ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            final List<Callable<Void>> tasks = new ArrayList<>(threads);
            for (int t = 0; t < threads; t++) {
                tasks.add(() -> {
                    for (int i = 0; i < iterations; i++) {
                        final CommandEncoder enc = pool.acquire();
                        enc.recordLegacy(() -> { });
                        final CommandSegment seg = pool.sealToPool(enc);
                        seg.release();
                    }
                    return null;
                });
            }
            for (Future<Void> future : executor.invokeAll(tasks)) {
                future.get();
            }
        } finally {
            executor.shutdownNow();
        }
        assertEquals(0, pool.borrowedCount());
        assertTrue(pool.idleCount() > 0 && pool.idleCount() <= 16);
    }
}
