package github.kasuminova.ssoptimizer.common.render.queue;

import org.jctools.queues.MpmcUnboundedXaddArrayQueue;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public final class BufferSnapshotPoolImpl implements BufferSnapshotPool {
    public static final int MIN_CAPACITY = 256;
    public static final int MAX_CAPACITY = 16 * 1024 * 1024;
    public static final long MAX_POOLED_BYTES = 64L * 1024L * 1024L;
    private static final int PER_BUCKET_INITIAL_CAPACITY = 128;

    private static final int MIN_SHIFT = Integer.numberOfTrailingZeros(MIN_CAPACITY);
    private static final int BUCKET_COUNT = Integer.numberOfTrailingZeros(MAX_CAPACITY) - MIN_SHIFT + 1;
    static final int[] BUCKET_LIMITS = {
            128, 128, 128, 128, 128,
            64, 64, 64,
            32, 32, 32,
            16, 16,
            8, 4, 2, 1
    };

    static {
        if (BUCKET_LIMITS.length != BUCKET_COUNT) {
            throw new AssertionError("BUCKET_LIMITS 长度必须等于 BUCKET_COUNT: "
                    + BUCKET_LIMITS.length + " != " + BUCKET_COUNT);
        }
    }

    private final MpmcUnboundedXaddArrayQueue<ByteBuffer>[] buckets;
    private final AtomicInteger[] bucketCounts;
    private final AtomicLong pooledBytes = new AtomicLong();
    private final AtomicInteger allocations = new AtomicInteger();

    @SuppressWarnings("unchecked")
    public BufferSnapshotPoolImpl() {
        this.buckets = new MpmcUnboundedXaddArrayQueue[BUCKET_COUNT];
        this.bucketCounts = new AtomicInteger[BUCKET_COUNT];
        for (int i = 0; i < BUCKET_COUNT; i++) {
            buckets[i] = new MpmcUnboundedXaddArrayQueue<>(PER_BUCKET_INITIAL_CAPACITY);
            bucketCounts[i] = new AtomicInteger();
        }
    }

    @Override
    public ByteBuffer borrow(int bytes) {
        if (bytes < 1) {
            bytes = 1;
        }
        if (bytes > MAX_CAPACITY) {
            allocations.incrementAndGet();
            return ByteBuffer.allocateDirect(bytes);
        }
        int bucketIndex = bucketIndexFor(bytes);
        ByteBuffer buffer = buckets[bucketIndex].poll();
        if (buffer != null) {
            bucketCounts[bucketIndex].decrementAndGet();
            pooledBytes.addAndGet(-buffer.capacity());
        } else {
            allocations.incrementAndGet();
            buffer = ByteBuffer.allocateDirect(MIN_CAPACITY << bucketIndex);
        }
        buffer.clear();
        return buffer;
    }

    @Override
    public void release(ByteBuffer buffer) {
        if (buffer == null) {
            return;
        }
        int capacity = buffer.capacity();
        if (capacity < MIN_CAPACITY || capacity > MAX_CAPACITY || (capacity & (capacity - 1)) != 0) {
            return;
        }
        int index = bucketIndexFor(capacity);
        if (!tryReserveBucketSlot(index)) {
            return;
        }
        if (!tryReserveBytes(capacity)) {
            bucketCounts[index].decrementAndGet();
            return;
        }
        buckets[index].offer(buffer);
    }

    private boolean tryReserveBucketSlot(int index) {
        AtomicInteger counter = bucketCounts[index];
        int limit = BUCKET_LIMITS[index];
        while (true) {
            int current = counter.get();
            if (current >= limit) {
                return false;
            }
            if (counter.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    private boolean tryReserveBytes(int capacity) {
        while (true) {
            long current = pooledBytes.get();
            long next = current + capacity;
            if (next > MAX_POOLED_BYTES) {
                return false;
            }
            if (pooledBytes.compareAndSet(current, next)) {
                return true;
            }
        }
    }

    @Override
    public ByteBuffer snapshot(ByteBuffer src) {
        int bytes = src.remaining();
        ByteBuffer dst = borrow(bytes);
        dst.order(src.order());
        dst.put(src.duplicate());
        dst.flip();
        return dst;
    }

    @Override
    public ByteBuffer snapshot(DoubleBuffer src) {
        int bytes = src.remaining() * Double.BYTES;
        ByteBuffer dst = borrow(bytes);
        dst.order(src.order());
        dst.asDoubleBuffer().put(src.duplicate());
        dst.limit(bytes);
        return dst;
    }

    @Override
    public ByteBuffer snapshot(FloatBuffer src) {
        int bytes = src.remaining() * Float.BYTES;
        ByteBuffer dst = borrow(bytes);
        dst.order(src.order());
        dst.asFloatBuffer().put(src.duplicate());
        dst.limit(bytes);
        return dst;
    }

    @Override
    public ByteBuffer snapshot(IntBuffer src) {
        int bytes = src.remaining() * Integer.BYTES;
        ByteBuffer dst = borrow(bytes);
        dst.order(src.order());
        dst.asIntBuffer().put(src.duplicate());
        dst.limit(bytes);
        return dst;
    }

    @Override
    public ByteBuffer snapshot(ShortBuffer src) {
        int bytes = src.remaining() * Short.BYTES;
        ByteBuffer dst = borrow(bytes);
        dst.order(src.order());
        dst.asShortBuffer().put(src.duplicate());
        dst.limit(bytes);
        return dst;
    }

    @Override
    public int pooledBufferCount() {
        int total = 0;
        for (AtomicInteger count : bucketCounts) {
            total += count.get();
        }
        return total;
    }

    public long pooledBytes() {
        return pooledBytes.get();
    }

    @Override
    public int totalAllocations() {
        return allocations.get();
    }

    private static int bucketIndexFor(int bytes) {
        int shift = Integer.SIZE - Integer.numberOfLeadingZeros(bytes - 1);
        return Math.max(shift - MIN_SHIFT, 0);
    }
}
