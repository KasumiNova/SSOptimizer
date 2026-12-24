package github.kasuminova.ssoptimizer.util.buffer;

import github.kasuminova.ssoptimizer.util.math.MathBits;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.ShortBuffer;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 线程安全的直接缓冲区快照池，按 2 的幂分桶复用 256 B 到 16 MiB 之间的直接缓冲区，
 * 并受各桶数量上限与 64 MiB 全局缓存上限约束。
 * 同一缓冲区归还前不得重复调用 {@link #release(ByteBuffer)}；超出容量范围或非直接缓冲区由 {@code release} 直接丢弃。
 */
public final class BufferSnapshotPool {
    public static final int MIN_CAPACITY = 256;
    public static final int MAX_CAPACITY = 16 * 1024 * 1024;
    public static final long MAX_POOLED_BYTES = 64L * 1024L * 1024L;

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

    private final ConcurrentLinkedQueue<ByteBuffer>[] buckets;
    private final AtomicInteger[] bucketCounts;
    private final AtomicLong pooledBytes = new AtomicLong();
    private final AtomicInteger allocations = new AtomicInteger();

    @SuppressWarnings("unchecked")
    public BufferSnapshotPool() {
        this.buckets = new ConcurrentLinkedQueue[BUCKET_COUNT];
        this.bucketCounts = new AtomicInteger[BUCKET_COUNT];
        for (int i = 0; i < BUCKET_COUNT; i++) {
            buckets[i] = new ConcurrentLinkedQueue<>();
            bucketCounts[i] = new AtomicInteger();
        }
    }

    /** 借出一个容量不小于 {@code bytes} 的直接缓冲区，返回前已执行 {@code clear()}。 */
    public ByteBuffer borrow(final int bytes) {
        final int requested = Math.max(bytes, 1);
        if (requested > MAX_CAPACITY) {
            allocations.incrementAndGet();
            return ByteBuffer.allocateDirect(requested);
        }
        final int bucketIndex = bucketIndexFor(requested);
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

    /** 归还直接缓冲区到对应容量桶；空引用、非直接缓冲区、非法容量或超上限时直接丢弃。 */
    public void release(final ByteBuffer buffer) {
        if (buffer == null || !buffer.isDirect()) {
            return;
        }
        final int capacity = buffer.capacity();
        if (capacity < MIN_CAPACITY || capacity > MAX_CAPACITY || (capacity & (capacity - 1)) != 0) {
            return;
        }
        final int index = bucketIndexFor(capacity);
        if (!tryReserveBucketSlot(index)) {
            return;
        }
        if (!tryReserveBytes(capacity)) {
            bucketCounts[index].decrementAndGet();
            return;
        }
        buckets[index].offer(buffer);
    }

    /** 复制剩余字节且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。 */
    public ByteBuffer snapshot(final ByteBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = src.remaining();
        final ByteBuffer dst = borrow(bytes);
        dst.order(src.order());
        dst.put(src.duplicate());
        dst.flip();
        return dst;
    }

    /** 复制剩余 {@code double} 数据且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。 */
    public ByteBuffer snapshot(final DoubleBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = Math.multiplyExact(src.remaining(), Double.BYTES);
        final ByteBuffer dst = borrow(bytes);
        dst.order(src.order());
        dst.asDoubleBuffer().put(src.duplicate());
        dst.limit(bytes);
        return dst;
    }

    /** 复制剩余 {@code float} 数据且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。 */
    public ByteBuffer snapshot(final FloatBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = Math.multiplyExact(src.remaining(), Float.BYTES);
        final ByteBuffer dst = borrow(bytes);
        dst.order(src.order());
        dst.asFloatBuffer().put(src.duplicate());
        dst.limit(bytes);
        return dst;
    }

    /** 复制剩余 {@code int} 数据且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。 */
    public ByteBuffer snapshot(final IntBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = Math.multiplyExact(src.remaining(), Integer.BYTES);
        final ByteBuffer dst = borrow(bytes);
        dst.order(src.order());
        dst.asIntBuffer().put(src.duplicate());
        dst.limit(bytes);
        return dst;
    }

    /** 复制剩余 {@code long} 数据且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。 */
    public ByteBuffer snapshot(final LongBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = Math.multiplyExact(src.remaining(), Long.BYTES);
        final ByteBuffer dst = borrow(bytes);
        dst.order(src.order());
        dst.asLongBuffer().put(src.duplicate());
        dst.limit(bytes);
        return dst;
    }

    /** 复制剩余 {@code short} 数据且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。 */
    public ByteBuffer snapshot(final ShortBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = Math.multiplyExact(src.remaining(), Short.BYTES);
        final ByteBuffer dst = borrow(bytes);
        dst.order(src.order());
        dst.asShortBuffer().put(src.duplicate());
        dst.limit(bytes);
        return dst;
    }

    public int pooledBufferCount() {
        int total = 0;
        for (final AtomicInteger count : bucketCounts) {
            total += count.get();
        }
        return total;
    }

    public long pooledBytes() {
        return pooledBytes.get();
    }

    public int totalAllocations() {
        return allocations.get();
    }

    private boolean tryReserveBucketSlot(final int index) {
        final AtomicInteger counter = bucketCounts[index];
        final int limit = BUCKET_LIMITS[index];
        while (true) {
            final int current = counter.get();
            if (current >= limit) {
                return false;
            }
            if (counter.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    private boolean tryReserveBytes(final int capacity) {
        while (true) {
            final long current = pooledBytes.get();
            final long next = current + capacity;
            if (next > MAX_POOLED_BYTES) {
                return false;
            }
            if (pooledBytes.compareAndSet(current, next)) {
                return true;
            }
        }
    }

    private static int bucketIndexFor(final int bytes) {
        return Math.max(MathBits.ceilLog2(bytes) - MIN_SHIFT, 0);
    }
}
