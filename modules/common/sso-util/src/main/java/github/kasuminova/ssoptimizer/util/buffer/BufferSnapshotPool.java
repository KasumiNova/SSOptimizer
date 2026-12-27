package github.kasuminova.ssoptimizer.util.buffer;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.ShortBuffer;
import java.util.IdentityHashMap;
import java.util.Objects;

/**
 * 线程安全的直接缓冲区快照池，底层基于 {@link DirectBufferPool} 复用 256 B 到 16 MiB 之间的直接缓冲区。
 * 归还时若超出桶上限、全局缓存上限或可池化容量，底层原生内存由 {@link DirectBufferLease#close()} 同步释放回操作系统；
 * 重复归还或归还非本池借出的缓冲区会被安全忽略。
 */
public final class BufferSnapshotPool {
    public static final int MIN_CAPACITY = DirectBufferPool.MIN_CAPACITY;
    public static final int MAX_CAPACITY = DirectBufferPool.MAX_POOLED_CAPACITY;
    public static final long MAX_POOLED_BYTES = DirectBufferPool.DEFAULT_MAX_POOLED_BYTES;
    static final int[] BUCKET_LIMITS = DirectBufferPool.BUCKET_LIMITS;

    private final DirectBufferPool backingPool;
    private final Object activeLock = new Object();
    private final IdentityHashMap<ByteBuffer, DirectBufferLease> activeLeases = new IdentityHashMap<>(256);

    public BufferSnapshotPool() {
        this.backingPool = new DirectBufferPool(MAX_POOLED_BYTES);
    }

    /** 借出一个容量不小于 {@code bytes} 的直接缓冲区，返回前已执行 {@code clear()}。 */
    public ByteBuffer borrow(final int bytes) {
        final DirectBufferLease lease = backingPool.borrow(bytes);
        final ByteBuffer buffer = lease.buffer();
        synchronized (activeLock) {
            activeLeases.put(buffer, lease);
        }
        return buffer;
    }

    /** 归还直接缓冲区到对应容量桶；超上限或超大块立即释放底层原生内存，非本池缓冲或重复归还安全忽略。 */
    public void release(final ByteBuffer buffer) {
        if (buffer == null || !buffer.isDirect()) {
            return;
        }
        final DirectBufferLease lease;
        synchronized (activeLock) {
            lease = activeLeases.remove(buffer);
        }
        if (lease != null) {
            lease.close();
        }
    }

    /** 释放所有空闲缓存块，归还原生内存给操作系统。 */
    public void drainIdle() {
        backingPool.drainIdle();
    }

    /** 复制剩余字节且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。 */
    public ByteBuffer snapshot(final ByteBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = src.remaining();
        final ByteBuffer dst = borrow(bytes);
        try {
            dst.order(src.order());
            dst.put(src.duplicate());
            dst.flip();
            return dst;
        } catch (RuntimeException | Error failure) {
            release(dst);
            throw failure;
        }
    }

    /** 复制剩余 {@code double} 数据且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。 */
    public ByteBuffer snapshot(final DoubleBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = Math.multiplyExact(src.remaining(), Double.BYTES);
        final ByteBuffer dst = borrow(bytes);
        try {
            dst.order(src.order());
            dst.asDoubleBuffer().put(src.duplicate());
            dst.limit(bytes);
            return dst;
        } catch (RuntimeException | Error failure) {
            release(dst);
            throw failure;
        }
    }

    /** 复制剩余 {@code float} 数据且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。 */
    public ByteBuffer snapshot(final FloatBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = Math.multiplyExact(src.remaining(), Float.BYTES);
        final ByteBuffer dst = borrow(bytes);
        try {
            dst.order(src.order());
            dst.asFloatBuffer().put(src.duplicate());
            dst.limit(bytes);
            return dst;
        } catch (RuntimeException | Error failure) {
            release(dst);
            throw failure;
        }
    }

    /** 复制剩余 {@code int} 数据且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。 */
    public ByteBuffer snapshot(final IntBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = Math.multiplyExact(src.remaining(), Integer.BYTES);
        final ByteBuffer dst = borrow(bytes);
        try {
            dst.order(src.order());
            dst.asIntBuffer().put(src.duplicate());
            dst.limit(bytes);
            return dst;
        } catch (RuntimeException | Error failure) {
            release(dst);
            throw failure;
        }
    }

    /** 复制剩余 {@code long} 数据且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。 */
    public ByteBuffer snapshot(final LongBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = Math.multiplyExact(src.remaining(), Long.BYTES);
        final ByteBuffer dst = borrow(bytes);
        try {
            dst.order(src.order());
            dst.asLongBuffer().put(src.duplicate());
            dst.limit(bytes);
            return dst;
        } catch (RuntimeException | Error failure) {
            release(dst);
            throw failure;
        }
    }

    /** 复制剩余 {@code short} 数据且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。 */
    public ByteBuffer snapshot(final ShortBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = Math.multiplyExact(src.remaining(), Short.BYTES);
        final ByteBuffer dst = borrow(bytes);
        try {
            dst.order(src.order());
            dst.asShortBuffer().put(src.duplicate());
            dst.limit(bytes);
            return dst;
        } catch (RuntimeException | Error failure) {
            release(dst);
            throw failure;
        }
    }

    public int pooledBufferCount() {
        return backingPool.pooledBlockCount();
    }

    public long pooledBytes() {
        return backingPool.pooledBytes();
    }

    public int totalAllocations() {
        return (int) backingPool.totalAllocations();
    }

    public long liveNativeBytes() {
        return backingPool.liveNativeBytes();
    }

    public long overflowFrees() {
        return backingPool.overflowFrees();
    }
}
