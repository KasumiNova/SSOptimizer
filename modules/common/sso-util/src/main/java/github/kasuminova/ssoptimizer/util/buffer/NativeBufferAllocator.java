package github.kasuminova.ssoptimizer.util.buffer;

import java.nio.ByteBuffer;

/**
 * {@link DirectBufferPool} 的底层原生堆外内存分配策略。
 *
 * <p>在纯 JDK 环境默认使用 {@code Arena.ofShared()}；在游戏运行期可注册基于 LWJGL
 * {@code MemoryUtil.memAlignedAlloc / memAlignedFree} 的实现，返回不附带 {@code MemorySession}
 * 的标准直接缓冲区，避免跨线程会话多态检查开销并保持确定性 C {@code free()} 释放。
 */
public interface NativeBufferAllocator {

    /**
     * 分配一块本机字节序、按 {@code alignment} 对齐的直接缓冲区。
     */
    ByteBuffer allocate(int bytes, long alignment);

    /**
     * 确定性释放由 {@link #allocate(int, long)} 分配的直接缓冲区。
     */
    void free(ByteBuffer buffer);

}
