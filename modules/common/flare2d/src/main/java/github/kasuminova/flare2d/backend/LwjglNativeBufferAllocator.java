package github.kasuminova.flare2d.backend;

import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import github.kasuminova.ssoptimizer.util.buffer.NativeBufferAllocator;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * 基于 LWJGL 3 {@code MemoryUtil.memAlignedAlloc / memAlignedFree} 的确定性原生分配器。
 *
 * <p>返回的 {@link ByteBuffer} 不附带 JDK FFM {@code MemorySession}，避免在渲染线程高频顶点写入时触发
 * {@code MemorySessionImpl.checkValidStateRaw} 多态检查，同时由 {@link DirectBufferPool} 同步执行
 * C {@code free()} 归还操作系统，无 GC Cleaner 堆积。
 */
public final class LwjglNativeBufferAllocator implements NativeBufferAllocator {

    public static final LwjglNativeBufferAllocator INSTANCE = new LwjglNativeBufferAllocator();

    private LwjglNativeBufferAllocator() {
    }

    /**
     * 将 LWJGL 原生分配器安装到全局 {@link DirectBufferPool}。
     */
    public static void install() {
        DirectBufferPool.installNativeAllocator(INSTANCE);
    }

    @Override
    public ByteBuffer allocate(final int bytes, final long alignment) {
        final int align = Math.toIntExact(Math.max(8L, alignment));
        return MemoryUtil.memAlignedAlloc(align, bytes).order(ByteOrder.nativeOrder());
    }

    @Override
    public void free(final ByteBuffer buffer) {
        MemoryUtil.memAlignedFree(buffer);
    }

}
