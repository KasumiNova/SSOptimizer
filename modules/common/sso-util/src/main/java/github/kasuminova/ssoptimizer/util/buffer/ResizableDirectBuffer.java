package github.kasuminova.ssoptimizer.util.buffer;

import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * 支持按需扩容且确定性释放旧原生块的可增长直接缓冲区封装。
 *
 * <p>适用于渲染线程暂存区、顶点批处理缓冲等长生命周期对象：扩容时立即关闭旧 {@link DirectBufferLease}
 * 归还给 {@link DirectBufferPool} 或释放原生内存，避免扩容过程中产生悬空直接缓冲区。
 * 本类非线程安全，应由单一拥有线程访问。
 */
public final class ResizableDirectBuffer implements AutoCloseable {

    private final DirectBufferPool      pool;
    private @Nullable DirectBufferLease lease;

    public ResizableDirectBuffer() {
        this(DirectBufferPool.global());
    }

    public ResizableDirectBuffer(final DirectBufferPool pool) {
        this.pool = Objects.requireNonNull(pool, "pool");
    }

    /**
     * 确保容量不小于 {@code requiredBytes}，不保留旧内容并清空为 {@code position=0, limit=capacity}。
     */
    public ByteBuffer ensureCapacity(final int requiredBytes) {
        return ensureCapacity(requiredBytes, 0);
    }

    /**
     * 确保容量不小于 {@code requiredBytes}。
     * 若 {@code preserveBytes > 0}，扩容时会复制旧缓冲区间 {@code [0, preserveBytes)} 到新缓冲并保留对应 {@code position}；
     * 若无需扩容且 {@code preserveBytes == 0}，会将缓冲区重置为 {@code clear()} 状态。
     */
    public ByteBuffer ensureCapacity(final int requiredBytes, final int preserveBytes) {
        if (requiredBytes <= 0) {
            throw new IllegalArgumentException("requiredBytes 必须为正整数: " + requiredBytes);
        }
        if (preserveBytes < 0) {
            throw new IllegalArgumentException("preserveBytes 不能为负数: " + preserveBytes);
        }
        if (lease != null && !lease.isClosed() && lease.capacity() >= requiredBytes) {
            final ByteBuffer current = lease.buffer();
            if (preserveBytes == 0) {
                current.clear();
            }
            return current;
        }
        final int currentCap = lease != null && !lease.isClosed() ? lease.capacity() : 0;
        final int targetCap = growCapacity(currentCap, requiredBytes);
        final DirectBufferLease nextLease = pool.borrow(targetCap);
        final ByteBuffer nextBuf = nextLease.buffer();
        final DirectBufferLease oldLease = this.lease;
        try {
            if (oldLease != null && !oldLease.isClosed() && preserveBytes > 0) {
                final ByteBuffer oldBuf = oldLease.buffer();
                final int copyLen = Math.min(preserveBytes, oldBuf.capacity());
                if (copyLen > 0) {
                    nextBuf.put(0, oldBuf, 0, copyLen);
                    nextBuf.position(copyLen);
                }
            }
        } catch (RuntimeException | Error e) {
            nextLease.close();
            throw e;
        }
        this.lease = nextLease;
        if (oldLease != null) {
            oldLease.close();
        }
        return nextBuf;
    }

    /**
     * 返回当前持有的缓冲区，未分配或已关闭时返回 {@code null}。
     */
    public @Nullable ByteBuffer bufferOrNull() {
        return lease != null && !lease.isClosed() ? lease.buffer() : null;
    }

    public int capacity() {
        return lease != null && !lease.isClosed() ? lease.capacity() : 0;
    }

    @Override
    public void close() {
        final DirectBufferLease current = this.lease;
        this.lease = null;
        if (current != null) {
            current.close();
        }
    }

    private static int growCapacity(final int currentCap, final int required) {
        if (currentCap <= 0) {
            return required;
        }
        int next = currentCap;
        while (next < required) {
            final int doubled = next << 1;
            next = doubled > next ? doubled : required;
        }
        return next;
    }

}
