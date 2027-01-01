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

        // 总预算 2048B 已满：e3 裁掉数据页后以空壳形式留在池中继续复用条目数组，总保留页仍严格守住 2048B。
        assertEquals(3, pool.idleCount());
        assertEquals(2048L, pool.pooledDataBytes());
        assertEquals(1, pool.trimmedOnReturnCount());
        assertEquals(0, e3.dataPageCapacity());

        // acquire 优先返回热栈顶（e2），避免被空壳压顶引发反复重建数据页。
        final CommandEncoder reused = pool.acquire();
        assertSame(e2, reused);
        assertEquals(1024L, pool.pooledDataBytes());
        pool.releaseUnused(reused);
        assertEquals(2048L, pool.pooledDataBytes());

        // 并发借出全部 3 个时，依次复用两个热编码器与被裁页的 e3 空壳，不新建第 4 个实例。
        final CommandEncoder a1 = pool.acquire();
        final CommandEncoder a2 = pool.acquire();
        final CommandEncoder a3 = pool.acquire();
        assertSame(e2, a1);
        assertSame(e1, a2);
        assertSame(e3, a3);
        assertEquals(0L, pool.pooledDataBytes());
        pool.releaseUnused(a1);
        pool.releaseUnused(a2);
        pool.releaseUnused(a3);
    }

    @Test
    void trimsOversizedSingleDataPageAndRetainsEncoderShell() {
        final CommandEncoderPool pool = new CommandEncoderPool(4, 16, 1024, 2048, 8192);
        final CommandEncoder enc = pool.acquire();
        enc.uploadBuffer(1, 1, 0L, 4096, (dst, off) -> dst.putInt(off, 42));
        assertTrue(enc.dataPageCapacity() >= 4096);

        pool.releaseUnused(enc);
        assertEquals(1, pool.idleCount());
        assertEquals(0L, pool.pooledDataBytes());
        assertEquals(1, pool.trimmedOnReturnCount());
        assertEquals(0, enc.dataPageCapacity());
        assertSame(enc, pool.acquire());
    }

    @Test
    void fullPoolEvictsShellWhenWarmEncoderReturns() {
        final CommandEncoderPool pool = new CommandEncoderPool(2, 16, 1024, 4096, 8192);
        final CommandEncoder shell = pool.acquire();
        final CommandEncoder warm1 = pool.acquire();
        final CommandEncoder warm2 = pool.acquire();

        // shell 保持无数据页；warm1 与 warm2 均写入 1024B 内数据页。
        warm1.uploadBuffer(1, 1, 0L, 64, (dst, off) -> dst.putInt(off, 1));
        warm2.uploadBuffer(1, 1, 0L, 64, (dst, off) -> dst.putInt(off, 2));

        pool.releaseUnused(shell);
        pool.releaseUnused(warm1);
        assertEquals(2, pool.idleCount());

        // 满池时归还 warm2，应驱逐 shell 槽并保留两个热页。
        pool.releaseUnused(warm2);
        assertEquals(2, pool.idleCount());
        final CommandEncoder first = pool.acquire();
        final CommandEncoder second = pool.acquire();
        assertTrue(first == warm2 || first == warm1);
        assertTrue(second == warm2 || second == warm1);
        assertTrue(first.dataPageCapacity() > 0 && second.dataPageCapacity() > 0);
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
