package github.kasuminova.flare2d.memory;

import github.kasuminova.ssoptimizer.util.buffer.DirectBufferLease;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;

import java.nio.ByteBuffer;

/**
 * 供依赖 {@code flare2d} 但不直接依赖 {@code sso-util} 的独立扩展模组（SSOMod）使用的直接内存门面，
 * 底层全部委托给全局 {@link DirectBufferPool}，确保进程内所有直接缓冲统一走确定性释放与零会话路径。
 */
public final class NativeDirectBuffers {

    private NativeDirectBuffers() {
    }

    public interface Lease extends AutoCloseable {

        ByteBuffer buffer();

        int capacity();

        @Override
        void close();

    }

    public static Lease borrow(final int bytes) {
        final DirectBufferLease delegate = DirectBufferPool.global().borrow(bytes);
        return new Lease() {

            @Override
            public ByteBuffer buffer() {
                return delegate.buffer();
            }

            @Override
            public int capacity() {
                return delegate.capacity();
            }

            @Override
            public void close() {
                delegate.close();
            }

        };
    }

    public static ByteBuffer allocatePermanent(final int bytes) {
        return DirectBufferPool.allocatePermanent(bytes);
    }

    public static ByteBuffer allocateGcManaged(final int bytes) {
        return DirectBufferPool.allocateGcManaged(bytes);
    }

}
