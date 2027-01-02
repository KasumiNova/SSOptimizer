package github.kasuminova.ssoptimizer.util.buffer;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BufferSnapshotPoolTest {

    @Test
    void borrowRoundsUpAndReusesReleasedBuffers() {
        final BufferSnapshotPool pool = new BufferSnapshotPool();

        final ByteBuffer small = pool.borrow(1);
        assertEquals(BufferSnapshotPool.MIN_CAPACITY, small.capacity());
        assertEquals(0, small.position());
        assertEquals(small.capacity(), small.limit());
        assertEquals(1, pool.totalAllocations());

        pool.release(small);
        assertEquals(1, pool.pooledBufferCount());
        assertEquals(BufferSnapshotPool.MIN_CAPACITY, pool.pooledBytes());

        final ByteBuffer reused = pool.borrow(200);
        assertSame(small, reused);
        assertEquals(0, pool.pooledBufferCount());
        assertEquals(0L, pool.pooledBytes());
        assertEquals(1, pool.totalAllocations());

        final ByteBuffer medium = pool.borrow(BufferSnapshotPool.MIN_CAPACITY + 1);
        assertEquals(BufferSnapshotPool.MIN_CAPACITY * 2, medium.capacity());
        pool.release(medium);
        assertEquals(BufferSnapshotPool.MIN_CAPACITY * 2L, pool.pooledBytes());
    }

    @Test
    void snapshotIsIsolatedFromSourceMutationAndPreservesByteOrder() {
        final BufferSnapshotPool pool = new BufferSnapshotPool();

        final ByteBuffer src = ByteBuffer.allocateDirect(16);
        for (int i = 0; i < 16; i++) {
            src.put((byte) (i + 1));
        }
        src.flip();
        final ByteBuffer rawSnap = pool.snapshot(src);
        assertEquals(0, rawSnap.position());
        assertEquals(16, rawSnap.limit());
        src.clear();
        for (int i = 0; i < 16; i++) {
            src.put((byte) 0x7F);
        }
        for (int i = 0; i < 16; i++) {
            assertEquals((byte) (i + 1), rawSnap.get(i));
        }
        pool.release(rawSnap);

        final ByteBuffer emptySnap = pool.snapshot(ByteBuffer.allocateDirect(0));
        assertEquals(0, emptySnap.remaining());
        pool.release(emptySnap);

        final FloatBuffer floats = ByteBuffer.allocateDirect(4 * Float.BYTES)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        floats.put(1.5f).put(2.5f).put(3.5f).put(4.5f);
        floats.position(1).limit(3);
        final ByteBuffer snap = pool.snapshot(floats);
        assertEquals(1, floats.position());
        assertEquals(3, floats.limit());
        assertEquals(0, snap.position());
        assertEquals(2 * Float.BYTES, snap.limit());
        assertEquals(floats.order(), snap.order());
        assertEquals(2.5f, snap.getFloat(0));
        assertEquals(3.5f, snap.getFloat(Float.BYTES));
        pool.release(snap);

        final IntBuffer bigEndianInts = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN).asIntBuffer();
        bigEndianInts.put(10).put(20).put(30).put(40).flip();
        bigEndianInts.position(2);
        final ByteBuffer intSnap = pool.snapshot(bigEndianInts);
        assertEquals(ByteOrder.BIG_ENDIAN, intSnap.order());
        assertEquals(2, bigEndianInts.position());
        assertEquals(30, intSnap.getInt(0));
        assertEquals(40, intSnap.getInt(Integer.BYTES));
        pool.release(intSnap);

        final LongBuffer littleEndianLongs = ByteBuffer.allocateDirect(5 * Long.BYTES)
                .order(ByteOrder.LITTLE_ENDIAN).asLongBuffer();
        littleEndianLongs.put(0x1122334455667788L)
                .put(0x0102030405060708L)
                .put(0x1112131415161718L)
                .put(0x2122232425262728L)
                .put(0x3132333435363738L);
        littleEndianLongs.position(1).limit(4);
        final ByteBuffer longSnap = pool.snapshot(littleEndianLongs);
        assertEquals(1, littleEndianLongs.position());
        assertEquals(4, littleEndianLongs.limit());
        assertEquals(0, longSnap.position());
        assertEquals(3 * Long.BYTES, longSnap.limit());
        assertEquals(ByteOrder.LITTLE_ENDIAN, longSnap.order());
        littleEndianLongs.put(1, -1L);
        littleEndianLongs.put(2, -2L);
        assertEquals(0x0102030405060708L, longSnap.getLong(0));
        assertEquals(0x1112131415161718L, longSnap.getLong(Long.BYTES));
        assertEquals(0x2122232425262728L, longSnap.getLong(2 * Long.BYTES));
        pool.release(longSnap);

        final LongBuffer bigEndianLongs = ByteBuffer.allocate(3 * Long.BYTES)
                .order(ByteOrder.BIG_ENDIAN).asLongBuffer();
        bigEndianLongs.put(100L).put(200L).put(300L).flip();
        bigEndianLongs.position(1);
        final ByteBuffer beLongSnap = pool.snapshot(bigEndianLongs);
        assertEquals(1, bigEndianLongs.position());
        assertEquals(3, bigEndianLongs.limit());
        assertEquals(ByteOrder.BIG_ENDIAN, beLongSnap.order());
        assertEquals(2 * Long.BYTES, beLongSnap.limit());
        assertEquals(200L, beLongSnap.getLong(0));
        assertEquals(300L, beLongSnap.getLong(Long.BYTES));
        pool.release(beLongSnap);

        bigEndianLongs.position(3).limit(3);
        final ByteBuffer emptyLongSnap = pool.snapshot(bigEndianLongs);
        assertEquals(3, bigEndianLongs.position());
        assertEquals(0, emptyLongSnap.remaining());
        pool.release(emptyLongSnap);
    }

    @Test
    void enforcesPerBucketCapGlobalByteCapAndDrainsBackToZero() {
        final BufferSnapshotPool pool = new BufferSnapshotPool();

        pool.release(null);
        pool.release(ByteBuffer.allocate(512));
        pool.release(ByteBuffer.allocateDirect(300));
        pool.release(pool.borrow(BufferSnapshotPool.MAX_CAPACITY + 1));
        assertEquals(0, pool.pooledBufferCount());
        assertEquals(0L, pool.pooledBytes());

        final int bucket0Limit = BufferSnapshotPool.BUCKET_LIMITS[0];
        final List<ByteBuffer> smallBatch = new ArrayList<>(bucket0Limit + 10);
        for (int i = 0; i < bucket0Limit + 10; i++) {
            smallBatch.add(pool.borrow(BufferSnapshotPool.MIN_CAPACITY));
        }
        for (final ByteBuffer buf : smallBatch) {
            pool.release(buf);
        }
        assertEquals(bucket0Limit, pool.pooledBufferCount());
        assertEquals((long) bucket0Limit * BufferSnapshotPool.MIN_CAPACITY, pool.pooledBytes());
        for (int i = 0; i < bucket0Limit; i++) {
            pool.borrow(BufferSnapshotPool.MIN_CAPACITY);
        }
        assertEquals(0, pool.pooledBufferCount());
        assertEquals(0L, pool.pooledBytes());

        final int[] capacities = {
                16 * 1024 * 1024,
                8 * 1024 * 1024,
                4 * 1024 * 1024,
                2 * 1024 * 1024,
                1 * 1024 * 1024
        };
        final int[] counts = {1, 2, 4, 8, 16};
        final List<ByteBuffer> held = new ArrayList<>();
        for (int i = 0; i < capacities.length; i++) {
            for (int c = 0; c < counts[i]; c++) {
                held.add(pool.borrow(capacities[i]));
            }
        }
        for (final ByteBuffer buf : held) {
            pool.release(buf);
        }
        assertEquals(BufferSnapshotPool.MAX_POOLED_BYTES, pool.pooledBytes());
        assertEquals(1 + 2 + 4 + 8, pool.pooledBufferCount());

        for (int i = 0; i < 4; i++) {
            for (int c = 0; c < counts[i]; c++) {
                assertEquals(capacities[i], pool.borrow(capacities[i]).capacity());
            }
        }
        assertEquals(0, pool.pooledBufferCount());
        assertEquals(0L, pool.pooledBytes());
    }

    @Test
    void concurrentBorrowReleaseKeepsCountsAndBytesConsistent() throws Exception {
        final BufferSnapshotPool pool = new BufferSnapshotPool();
        final int[] sizes = {256, 1024, 4096, 16384, 65536, 262144, 1024 * 1024};
        final int threads = 4;
        final int rounds = 500;
        final CountDownLatch start = new CountDownLatch(1);
        final ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            final List<Future<?>> futures = new ArrayList<>(threads);
            for (int t = 0; t < threads; t++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    final ThreadLocalRandom rng = ThreadLocalRandom.current();
                    final List<ByteBuffer> held = new ArrayList<>(8);
                    for (int r = 0; r < rounds; r++) {
                        final int sz = sizes[rng.nextInt(sizes.length)];
                        held.add(pool.borrow(sz));
                        if (held.size() >= 4) {
                            pool.release(held.remove(rng.nextInt(held.size())));
                        }
                        final long bytes = pool.pooledBytes();
                        assertTrue(bytes >= 0L && bytes <= BufferSnapshotPool.MAX_POOLED_BYTES);
                    }
                    for (final ByteBuffer buf : held) {
                        pool.release(buf);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (final Future<?> future : futures) {
                future.get();
            }
        } finally {
            executor.shutdownNow();
        }

        final int remaining = pool.pooledBufferCount();
        final long remainingBytes = pool.pooledBytes();
        long drainedBytes = 0L;
        int drainedCount = 0;
        for (final int sz : sizes) {
            final int allocBefore = pool.totalAllocations();
            while (true) {
                final ByteBuffer buf = pool.borrow(sz);
                if (pool.totalAllocations() > allocBefore) {
                    break;
                }
                drainedCount++;
                drainedBytes += buf.capacity();
            }
        }
        assertEquals(remaining, drainedCount);
        assertEquals(remainingBytes, drainedBytes);
        assertEquals(0, pool.pooledBufferCount());
        assertEquals(0L, pool.pooledBytes());
    }

    @Test
    void snapshotLeaseCopiesPreservesOrderAndReusesOnClose() {
        final BufferSnapshotPool pool = new BufferSnapshotPool();
        final IntBuffer ints = ByteBuffer.allocateDirect(4 * Integer.BYTES)
                .order(ByteOrder.LITTLE_ENDIAN)
                .asIntBuffer();
        ints.put(11).put(22).put(33).put(44);
        ints.position(1).limit(3);

        final ByteBuffer firstUnderlying;
        try (DirectBufferLease lease = pool.snapshotLease(ints)) {
            firstUnderlying = lease.buffer();
            assertEquals(1, ints.position());
            assertEquals(3, ints.limit());
            assertEquals(0, firstUnderlying.position());
            assertEquals(2 * Integer.BYTES, firstUnderlying.limit());
            assertEquals(ByteOrder.LITTLE_ENDIAN, firstUnderlying.order());
            assertEquals(22, firstUnderlying.getInt(0));
            assertEquals(33, firstUnderlying.getInt(Integer.BYTES));
        }

        assertEquals(1, pool.pooledBufferCount());
        assertEquals(BufferSnapshotPool.MIN_CAPACITY, pool.pooledBytes());
        assertEquals(1, pool.totalAllocations());

        final FloatBuffer floats = ByteBuffer.allocateDirect(2 * Float.BYTES)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        floats.put(3.5f).put(7.25f).flip();
        try (DirectBufferLease reused = pool.snapshotLease(floats)) {
            assertSame(firstUnderlying, reused.buffer());
            assertEquals(2 * Float.BYTES, reused.buffer().limit());
            assertEquals(3.5f, reused.buffer().getFloat(0));
            assertEquals(7.25f, reused.buffer().getFloat(Float.BYTES));
        }
        assertEquals(1, pool.totalAllocations());
        pool.drainIdle();
        assertEquals(0L, pool.liveNativeBytes());
    }

}
