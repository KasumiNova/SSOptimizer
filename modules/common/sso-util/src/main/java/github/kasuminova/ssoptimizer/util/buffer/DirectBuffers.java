package github.kasuminova.ssoptimizer.util.buffer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.ShortBuffer;

/**
 * 本机字节序直接缓冲区分配工具，无状态且线程安全。
 */
public final class DirectBuffers {
    private DirectBuffers() {
    }

    /** 分配指定字节数且使用本机字节序的直接 {@link ByteBuffer}。 */
    public static ByteBuffer allocateNative(final int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }

    /** 分配指定元素个数且使用本机字节序的直接 {@link FloatBuffer}。 */
    public static FloatBuffer allocateNativeFloats(final int count) {
        return allocateNative(Math.multiplyExact(count, Float.BYTES)).asFloatBuffer();
    }

    /** 分配指定元素个数且使用本机字节序的直接 {@link IntBuffer}。 */
    public static IntBuffer allocateNativeInts(final int count) {
        return allocateNative(Math.multiplyExact(count, Integer.BYTES)).asIntBuffer();
    }

    /** 分配指定元素个数且使用本机字节序的直接 {@link ShortBuffer}。 */
    public static ShortBuffer allocateNativeShorts(final int count) {
        return allocateNative(Math.multiplyExact(count, Short.BYTES)).asShortBuffer();
    }

    /** 分配指定元素个数且使用本机字节序的直接 {@link DoubleBuffer}。 */
    public static DoubleBuffer allocateNativeDoubles(final int count) {
        return allocateNative(Math.multiplyExact(count, Double.BYTES)).asDoubleBuffer();
    }

    /** 分配指定元素个数且使用本机字节序的直接 {@link LongBuffer}。 */
    public static LongBuffer allocateNativeLongs(final int count) {
        return allocateNative(Math.multiplyExact(count, Long.BYTES)).asLongBuffer();
    }
}
