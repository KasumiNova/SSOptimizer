package github.kasuminova.ssoptimizer.common.render.queue;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;

import static org.junit.jupiter.api.Assertions.*;

class BufferSnapshotPoolTest {

    @Test
    void releasedBufferIsReusedOnNextBorrowOfSameSize() {
        BufferSnapshotPoolImpl pool = new BufferSnapshotPoolImpl();
        ByteBuffer first = pool.borrow(100);
        assertEquals(BufferSnapshotPoolImpl.MIN_CAPACITY, first.capacity());
        assertEquals(0, first.position());
        assertEquals(first.capacity(), first.limit());
        pool.release(first);
        assertEquals(1, pool.pooledBufferCount());

        ByteBuffer second = pool.borrow(200);
        assertSame(first, second, "同容量级的借出应复用归还的池内缓冲");
        assertEquals(1, pool.totalAllocations(), "复用不应产生新分配");
    }

    @Test
    void largerRequestRoundsUpToNextPowerOfTwoBucket() {
        BufferSnapshotPoolImpl pool = new BufferSnapshotPoolImpl();
        ByteBuffer small = pool.borrow(BufferSnapshotPoolImpl.MIN_CAPACITY);
        ByteBuffer large = pool.borrow(BufferSnapshotPoolImpl.MIN_CAPACITY + 1);
        assertEquals(BufferSnapshotPoolImpl.MIN_CAPACITY * 2, large.capacity(), "超出当前桶容量应向上取整扩容");
        assertEquals(2, pool.totalAllocations());

        pool.release(small);
        pool.release(large);
        assertEquals(2, pool.pooledBufferCount());
        assertSame(small, pool.borrow(1));
        assertSame(large, pool.borrow(BufferSnapshotPoolImpl.MIN_CAPACITY + 1));
    }

    @Test
    void oversizedBufferIsNotPooledButReleasesSafely() {
        BufferSnapshotPoolImpl pool = new BufferSnapshotPoolImpl();
        ByteBuffer huge = pool.borrow(BufferSnapshotPoolImpl.MAX_CAPACITY + 1);
        assertTrue(huge.capacity() >= BufferSnapshotPoolImpl.MAX_CAPACITY + 1);
        pool.release(huge);
        assertEquals(0, pool.pooledBufferCount(), "超过池化上限的缓冲不应入池");
    }

    @Test
    void snapshotIsIsolatedFromSourceMutation() {
        BufferSnapshotPoolImpl pool = new BufferSnapshotPoolImpl();
        ByteBuffer src = ByteBuffer.allocateDirect(16);
        for (int i = 0; i < 16; i++) {
            src.put((byte) (i + 1));
        }
        src.flip();

        ByteBuffer snapshot = pool.snapshot(src);
        assertEquals(0, snapshot.position());
        assertEquals(16, snapshot.limit());
        src.clear();
        for (int i = 0; i < 16; i++) {
            src.put((byte) 0x7F);
        }

        for (int i = 0; i < 16; i++) {
            assertEquals((byte) (i + 1), snapshot.get(i), "快照必须保持录制时刻的内容");
        }
        pool.release(snapshot);
    }

    @Test
    void typedSnapshotPreservesElementOrderAndByteOrder() {
        BufferSnapshotPoolImpl pool = new BufferSnapshotPoolImpl();
        FloatBuffer src = ByteBuffer.allocateDirect(4 * Float.BYTES)
                .order(ByteOrder.LITTLE_ENDIAN)
                .asFloatBuffer();
        src.put(new float[]{1.5f, -2.25f, 3.75f, 4f});
        src.flip();

        ByteBuffer snapshot = pool.snapshot(src);
        assertEquals(ByteOrder.LITTLE_ENDIAN, snapshot.order(), "快照必须保留源字节序");
        assertEquals(4 * Float.BYTES, snapshot.remaining());
        FloatBuffer view = snapshot.asFloatBuffer();
        assertEquals(4, view.remaining());
        assertEquals(1.5f, view.get(0));
        assertEquals(-2.25f, view.get(1));
        assertEquals(3.75f, view.get(2));
        assertEquals(4f, view.get(3));

        IntBuffer intSrc = ByteBuffer.allocateDirect(2 * Integer.BYTES).asIntBuffer();
        intSrc.put(new int[]{42, -7});
        intSrc.flip();
        ByteBuffer intSnapshot = pool.snapshot(intSrc);
        assertEquals(2, intSnapshot.asIntBuffer().remaining());
        assertEquals(-7, intSnapshot.asIntBuffer().get(1));
    }

    @Test
    void emptySourceSnapshotsToZeroLengthBuffer() {
        BufferSnapshotPoolImpl pool = new BufferSnapshotPoolImpl();
        ByteBuffer snapshot = pool.snapshot(ByteBuffer.allocateDirect(0));
        assertEquals(0, snapshot.remaining());
        pool.release(snapshot);
    }

    @Test
    void perBucketCapDropsExcessBuffers() {
        BufferSnapshotPoolImpl pool = new BufferSnapshotPoolImpl();
        int bucket0Limit = BufferSnapshotPoolImpl.BUCKET_LIMITS[0];
        List<ByteBuffer> borrowed = new ArrayList<>(bucket0Limit + 10);
        for (int i = 0; i < bucket0Limit + 10; i++) {
            borrowed.add(pool.borrow(BufferSnapshotPoolImpl.MIN_CAPACITY));
        }
        for (ByteBuffer buf : borrowed) {
            pool.release(buf);
        }
        assertEquals(bucket0Limit, pool.pooledBufferCount(), "单桶超过上限的缓冲不得入池");
        assertEquals((long) bucket0Limit * BufferSnapshotPoolImpl.MIN_CAPACITY, pool.pooledBytes(),
                "池内总字节数必须与单桶保留数一致");
        pool.release(null);
        assertEquals(bucket0Limit, pool.pooledBufferCount());
    }

    @Test
    void globalPooledBytesCapEnforcedAndDrainsBackToZero() {
        BufferSnapshotPoolImpl pool = new BufferSnapshotPoolImpl();
        int[] capacities = {
                16 * 1024 * 1024,
                8 * 1024 * 1024,
                4 * 1024 * 1024,
                2 * 1024 * 1024,
                1 * 1024 * 1024
        };
        int[] counts = {1, 2, 4, 8, 16}; // 合计 80 MiB，高于 64 MiB 总上限

        List<ByteBuffer> borrowed = new ArrayList<>();
        for (int i = 0; i < capacities.length; i++) {
            for (int c = 0; c < counts[i]; c++) {
                borrowed.add(pool.borrow(capacities[i]));
            }
        }
        for (ByteBuffer buf : borrowed) {
            pool.release(buf);
        }

        assertEquals(BufferSnapshotPoolImpl.MAX_POOLED_BYTES, pool.pooledBytes(),
                "跨桶归还超过总字节上限时必须截断在 MAX_POOLED_BYTES");
        assertEquals(1 + 2 + 4 + 8, pool.pooledBufferCount(),
                "前 4 档恰占满 64 MiB，后续 1 MiB 缓冲必须全部拒绝入池");

        // 全部借回后计数与字节数必须精确归零
        for (int i = 0; i < 4; i++) {
            for (int c = 0; c < counts[i]; c++) {
                ByteBuffer reused = pool.borrow(capacities[i]);
                assertEquals(capacities[i], reused.capacity());
            }
        }
        assertEquals(0, pool.pooledBufferCount(), "全部借回后缓冲数必须归零");
        assertEquals(0L, pool.pooledBytes(), "全部借回后字节数必须归零");
    }

    @Test
    void concurrentBorrowReleaseKeepsCountsAndBytesConsistent() throws Exception {
        BufferSnapshotPoolImpl pool = new BufferSnapshotPoolImpl();
        int[] sizes = {256, 1024, 4096, 16384, 65536, 262144, 1024 * 1024};
        int threads = 4;
        int rounds = 500;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>(threads);
            for (int t = 0; t < threads; t++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    ThreadLocalRandom rng = ThreadLocalRandom.current();
                    List<ByteBuffer> held = new ArrayList<>(8);
                    for (int r = 0; r < rounds; r++) {
                        int sz = sizes[rng.nextInt(sizes.length)];
                        held.add(pool.borrow(sz));
                        if (held.size() >= 4) {
                            pool.release(held.remove(rng.nextInt(held.size())));
                        }
                        long bytes = pool.pooledBytes();
                        assertTrue(bytes >= 0L && bytes <= BufferSnapshotPoolImpl.MAX_POOLED_BYTES,
                                "并发期间池内字节数越界: " + bytes);
                    }
                    for (ByteBuffer buf : held) {
                        pool.release(buf);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            executor.shutdownNow();
        }

        // 排干每个测试过的桶，验证计数与字节数同步归零
        int remaining = pool.pooledBufferCount();
        long remainingBytes = pool.pooledBytes();
        assertTrue(remaining >= 0);
        assertTrue(remainingBytes >= 0L && remainingBytes <= BufferSnapshotPoolImpl.MAX_POOLED_BYTES);
        long drainedBytes = 0L;
        int drainedCount = 0;
        for (int sz : sizes) {
            int allocBefore = pool.totalAllocations();
            while (true) {
                ByteBuffer buf = pool.borrow(sz);
                if (pool.totalAllocations() > allocBefore) {
                    break;
                }
                drainedCount++;
                drainedBytes += buf.capacity();
            }
        }
        assertEquals(remaining, drainedCount, "实际排干缓冲数必须与 pooledBufferCount() 严格一致");
        assertEquals(remainingBytes, drainedBytes, "实际排干总字节数必须与 pooledBytes() 严格一致");
        assertEquals(0, pool.pooledBufferCount());
        assertEquals(0L, pool.pooledBytes());
    }
}
