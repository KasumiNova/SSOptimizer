package github.kasuminova.ssoptimizer.util.buffer;

import java.nio.ByteBuffer;

/**
 * 托管堆外直接缓冲区的独占租约。
 *
 * <p>调用方使用完毕后必须调用 {@link #close()}（推荐配合 {@code try-with-resources} 或显式生命周期管理），
 * 将底层原生块归还给 {@link DirectBufferPool} 或立即释放回操作系统。
 */
public interface DirectBufferLease extends AutoCloseable {

    /**
     * 返回本机字节序的直接 {@link ByteBuffer}；租约关闭后调用会抛出 {@link IllegalStateException}。
     */
    ByteBuffer buffer();

    /**
     * 返回底层直接缓冲区的字节容量。
     */
    int capacity();

    /**
     * 返回租约是否已经关闭。
     */
    boolean isClosed();

    /**
     * 幂等归还或释放底层原生内存块。
     */
    @Override
    void close();

}
