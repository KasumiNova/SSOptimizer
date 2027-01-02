package github.kasuminova.ssoptimizer.util.buffer;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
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

final class DirectBufferPoolTest {

    @Test
    void reusesInLifoOrderAndRejectsAccessAfterClose() {
        final DirectBufferPool pool = new DirectBufferPool(1024 * 1024);
        final DirectBufferLease l1 = pool.borrow(256);
        final DirectBufferLease l2 = pool.borrow(256);
        final ByteBuffer b1 = l1.buffer();
        final ByteBuffer b2 = l2.buffer();
        assertTrue(b1.isDirect());
        assertEquals(ByteOrder.nativeOrder(), b1.order());
        assertEquals(2L, pool.borrowedBlockCount());
        assertEquals(512L, pool.liveNativeBytes());

        l1.close();
        l2.close();
        // 幂等关闭不重复计入
        l2.close();
        assertThrows(IllegalStateException.class, l2::buffer);

        assertEquals(0L, pool.borrowedBlockCount());
        assertEquals(2, pool.pooledBlockCount());
        try (DirectBufferLease reused = pool.borrow(200)) {
            assertSame(b2, reused.buffer());
        }
        pool.drainIdle();
        assertEquals(0L, pool.liveNativeBytes());
        assertEquals(0L, pool.liveBlockCount());
        assertEquals(2L, pool.totalFrees());
    }

    @Test
    void freesOverflowAndOversizedBlocksImmediatelyWithoutRetainingNativeMemory() {
        final DirectBufferPool pool = new DirectBufferPool(1024);
        final DirectBufferLease oversize = pool.borrow(DirectBufferPool.MAX_POOLED_CAPACITY + 1024);
        assertEquals(1L, pool.liveBlockCount());
        oversize.close();
        assertEquals(0L, pool.liveBlockCount());
        assertEquals(0L, pool.liveNativeBytes());
        assertEquals(1L, pool.overflowFrees());

        // 全局上限 1024 字节，同时借出 4 个 512 字节块，归还时仅 2 个回池，另 2 个立刻释放
        final List<DirectBufferLease> leases = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            leases.add(pool.borrow(512));
        }
        for (final DirectBufferLease lease : leases) {
            lease.close();
        }
        assertEquals(2, pool.pooledBlockCount());
        assertEquals(1024L, pool.pooledBytes());
        assertEquals(1024L, pool.liveNativeBytes());
        assertEquals(3L, pool.overflowFrees());
        pool.drainIdle();
        assertEquals(0L, pool.liveNativeBytes());
    }

    @Test
    void resizableDirectBufferPreservesContentAndFreesPreviousBlockOnGrowth() {
        final DirectBufferPool pool = new DirectBufferPool(0L);
        try (ResizableDirectBuffer resizable = new ResizableDirectBuffer(pool)) {
            final ByteBuffer initial = resizable.ensureCapacity(256);
            initial.putInt(0, 0xCAFEBABE);
            initial.putInt(4, 0x12345678);
            assertEquals(1L, pool.liveBlockCount());

            final ByteBuffer grown = resizable.ensureCapacity(1024, 8);
            assertEquals(8, grown.position());
            assertEquals(0xCAFEBABE, grown.getInt(0));
            assertEquals(0x12345678, grown.getInt(4));
            // 池上限为 0，旧块在扩容时已同步释放
            assertEquals(1L, pool.liveBlockCount());
            assertEquals(1L, pool.totalFrees());
        }
        assertEquals(0L, pool.liveBlockCount());
        assertEquals(0L, pool.liveNativeBytes());
    }

    @Test
    void concurrentBorrowAndReleaseMaintainsExactAccounting() throws Exception {
        final DirectBufferPool pool = new DirectBufferPool(1024 * 1024);
        final int threads = 8;
        final int iterations = 1000;
        final ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            final List<Callable<Void>> tasks = new ArrayList<>(threads);
            for (int t = 0; t < threads; t++) {
                final int size = 256 << (t % 4);
                tasks.add(() -> {
                    for (int i = 0; i < iterations; i++) {
                        try (DirectBufferLease lease = pool.borrow(size)) {
                            lease.buffer().putInt(0, i);
                        }
                    }
                    return null;
                });
            }
            for (final Future<Void> f : executor.invokeAll(tasks)) {
                f.get();
            }
        } finally {
            executor.shutdownNow();
        }
        assertEquals(0L, pool.borrowedBlockCount());
        assertEquals(0L, pool.borrowedBytes());
        assertEquals(pool.pooledBytes(), pool.liveNativeBytes());
        pool.drainIdle();
        assertEquals(0L, pool.liveBlockCount());
        assertEquals(0L, pool.liveNativeBytes());
        assertEquals(pool.totalAllocations(), pool.totalFrees());
    }

    @Test
    void routesAllocationAndReleaseThroughInstalledNativeAllocator() {
        final java.util.concurrent.atomic.AtomicInteger allocs = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicInteger frees = new java.util.concurrent.atomic.AtomicInteger();
        final NativeBufferAllocator stub = new NativeBufferAllocator() {

            @Override
            public ByteBuffer allocate(final int bytes, final long alignment) {
                allocs.incrementAndGet();
                return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
            }

            @Override
            public void free(final ByteBuffer buffer) {
                frees.incrementAndGet();
            }

        };
        DirectBufferPool.resetNativeAllocatorForTest(stub);
        try {
            final DirectBufferPool pool = new DirectBufferPool(0L);
            assertThrows(IllegalArgumentException.class, () -> pool.borrow(-1));
            try (DirectBufferLease lease = pool.borrow(512)) {
                assertTrue(lease.buffer().isDirect());
                assertEquals(1, allocs.get());
                assertEquals(0, frees.get());
            }
            assertEquals(1, frees.get());
            assertEquals(0L, pool.liveBlockCount());
        } finally {
            DirectBufferPool.resetNativeAllocatorForTest(null);
        }
    }

}
