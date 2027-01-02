package github.kasuminova.ssoptimizer.util.buffer;

import org.jspecify.annotations.Nullable;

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

    public static final int  MIN_CAPACITY     = DirectBufferPool.MIN_CAPACITY;
    public static final int  MAX_CAPACITY     = DirectBufferPool.MAX_POOLED_CAPACITY;
    public static final long MAX_POOLED_BYTES = DirectBufferPool.DEFAULT_MAX_POOLED_BYTES;
    static final int[]       BUCKET_LIMITS    = DirectBufferPool.BUCKET_LIMITS;

    private final DirectBufferPool backingPool;
    private final Object           activeLock = new Object();

    private final IdentityHashMap<ByteBuffer, DirectBufferLease> activeLeases = new IdentityHashMap<>(256);

    public BufferSnapshotPool() {
        this.backingPool = new DirectBufferPool(MAX_POOLED_BYTES);
    }

    /**
     * 借出一个容量不小于 {@code bytes} 的直接缓冲区，返回前已执行 {@code clear()}。
     */
    public ByteBuffer borrow(final int bytes) {
        return trackLease(backingPool.borrow(bytes));
    }

    /**
     * 归还直接缓冲区到对应容量桶；超上限或超大块立即释放底层原生内存，非本池缓冲或重复归还安全忽略。
     */
    public void release(final @Nullable ByteBuffer buffer) {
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

    /**
     * 释放所有空闲缓存块，归还原生内存给操作系统。
     */
    public void drainIdle() {
        backingPool.drainIdle();
    }

    /**
     * 复制剩余字节且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。
     */
    public ByteBuffer snapshot(final ByteBuffer src) {
        return trackLease(snapshotLease(src));
    }

    /**
     * 复制剩余 {@code double} 数据且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。
     */
    public ByteBuffer snapshot(final DoubleBuffer src) {
        return trackLease(snapshotLease(src));
    }

    /**
     * 复制剩余 {@code float} 数据且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。
     */
    public ByteBuffer snapshot(final FloatBuffer src) {
        return trackLease(snapshotLease(src));
    }

    /**
     * 复制剩余 {@code int} 数据且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。
     */
    public ByteBuffer snapshot(final IntBuffer src) {
        return trackLease(snapshotLease(src));
    }

    /**
     * 复制剩余 {@code long} 数据且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。
     */
    public ByteBuffer snapshot(final LongBuffer src) {
        return trackLease(snapshotLease(src));
    }

    /**
     * 复制剩余 {@code short} 数据且不修改源 position；快照 position 为 0，limit 为拷贝字节数，字节序与源一致。
     */
    public ByteBuffer snapshot(final ShortBuffer src) {
        return trackLease(snapshotLease(src));
    }

    /**
     * 复制剩余字节并返回可确定性关闭的租约，跳过外部缓冲映射与全局锁争抢。
     */
    public DirectBufferLease snapshotLease(final ByteBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = src.remaining();
        final DirectBufferLease lease = backingPool.borrow(bytes);
        try {
            final ByteBuffer dst = lease.buffer();
            dst.order(src.order());
            dst.put(src.duplicate());
            dst.flip();
            return lease;
        } catch (RuntimeException | Error failure) {
            lease.close();
            throw failure;
        }
    }

    /**
     * 复制剩余 {@code double} 数据并返回租约；关闭租约即归还或释放底层原生内存。
     */
    public DirectBufferLease snapshotLease(final DoubleBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = Math.multiplyExact(src.remaining(), Double.BYTES);
        final DirectBufferLease lease = backingPool.borrow(bytes);
        try {
            final ByteBuffer dst = lease.buffer();
            dst.order(src.order());
            dst.asDoubleBuffer().put(src.duplicate());
            dst.limit(bytes);
            return lease;
        } catch (RuntimeException | Error failure) {
            lease.close();
            throw failure;
        }
    }

    /**
     * 复制剩余 {@code float} 数据并返回租约；关闭租约即归还或释放底层原生内存。
     */
    public DirectBufferLease snapshotLease(final FloatBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = Math.multiplyExact(src.remaining(), Float.BYTES);
        final DirectBufferLease lease = backingPool.borrow(bytes);
        try {
            final ByteBuffer dst = lease.buffer();
            dst.order(src.order());
            dst.asFloatBuffer().put(src.duplicate());
            dst.limit(bytes);
            return lease;
        } catch (RuntimeException | Error failure) {
            lease.close();
            throw failure;
        }
    }

    /**
     * 复制剩余 {@code int} 数据并返回租约；关闭租约即归还或释放底层原生内存。
     */
    public DirectBufferLease snapshotLease(final IntBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = Math.multiplyExact(src.remaining(), Integer.BYTES);
        final DirectBufferLease lease = backingPool.borrow(bytes);
        try {
            final ByteBuffer dst = lease.buffer();
            dst.order(src.order());
            dst.asIntBuffer().put(src.duplicate());
            dst.limit(bytes);
            return lease;
        } catch (RuntimeException | Error failure) {
            lease.close();
            throw failure;
        }
    }

    /**
     * 复制剩余 {@code long} 数据并返回租约；关闭租约即归还或释放底层原生内存。
     */
    public DirectBufferLease snapshotLease(final LongBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = Math.multiplyExact(src.remaining(), Long.BYTES);
        final DirectBufferLease lease = backingPool.borrow(bytes);
        try {
            final ByteBuffer dst = lease.buffer();
            dst.order(src.order());
            dst.asLongBuffer().put(src.duplicate());
            dst.limit(bytes);
            return lease;
        } catch (RuntimeException | Error failure) {
            lease.close();
            throw failure;
        }
    }

    /**
     * 复制剩余 {@code short} 数据并返回租约；关闭租约即归还或释放底层原生内存。
     */
    public DirectBufferLease snapshotLease(final ShortBuffer src) {
        Objects.requireNonNull(src, "src");
        final int bytes = Math.multiplyExact(src.remaining(), Short.BYTES);
        final DirectBufferLease lease = backingPool.borrow(bytes);
        try {
            final ByteBuffer dst = lease.buffer();
            dst.order(src.order());
            dst.asShortBuffer().put(src.duplicate());
            dst.limit(bytes);
            return lease;
        } catch (RuntimeException | Error failure) {
            lease.close();
            throw failure;
        }
    }

    private ByteBuffer trackLease(final DirectBufferLease lease) {
        final ByteBuffer buffer = lease.buffer();
        synchronized (activeLock) {
            activeLeases.put(buffer, lease);
        }
        return buffer;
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
