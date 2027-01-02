package github.kasuminova.ssoptimizer.util.buffer;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;

/**
 * 基于 {@link VarHandle} 的小端序 {@code byte[]} 顶点与标量快速写入工具。
 *
 * <p>在写入堆内 {@link ByteBuffer}（如 {@code CommandEncoder} 数据页）时，直接操作底层 {@code byte[]}
 * 可避免逐字段 {@code HeapByteBuffer.putFloat} 带来的重复 {@code Buffer.checkIndex} 与字节序分支。
 */
public final class LittleEndianBytes {

    private static final VarHandle FLOAT_LE = MethodHandles.byteArrayViewVarHandle(float[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle INT_LE   = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);

    private LittleEndianBytes() {
    }

    public static boolean isLittleEndianHeap(final ByteBuffer buffer) {
        return buffer.hasArray() && buffer.order() == ByteOrder.LITTLE_ENDIAN;
    }

    /**
     * 校验切片 {@link ByteBuffer} 的逻辑 {@code limit} 范围，并返回底层 {@code byte[]} 中的起始下标。
     */
    public static int checkHeapSliceBounds(final ByteBuffer buffer, final int offset, final int byteLength) {
        Objects.checkFromIndexSize(offset, byteLength, buffer.limit());
        return buffer.arrayOffset() + offset;
    }

    public static void putFloat(final byte[] arr, final int offset, final float value) {
        FLOAT_LE.set(arr, offset, value);
    }

    public static void putInt(final byte[] arr, final int offset, final int value) {
        INT_LE.set(arr, offset, value);
    }

    public static int getInt(final byte[] arr, final int offset) {
        return (int) INT_LE.get(arr, offset);
    }

    /**
     * 按 20 字节布局（x, y, u, v, abgr）写入单个纹理顶点。
     */
    public static void putPosUvColorVertex(final byte[] arr,
                                           final int offset,
                                           final float x,
                                           final float y,
                                           final float u,
                                           final float v,
                                           final int abgr) {
        FLOAT_LE.set(arr, offset, x);
        FLOAT_LE.set(arr, offset + 4, y);
        FLOAT_LE.set(arr, offset + 8, u);
        FLOAT_LE.set(arr, offset + 12, v);
        INT_LE.set(arr, offset + 16, abgr);
    }

    /**
     * 按 12 字节布局（x, y, abgr）写入单个纯色顶点。
     */
    public static void putPosColorVertex(final byte[] arr,
                                         final int offset,
                                         final float x,
                                         final float y,
                                         final int abgr) {
        FLOAT_LE.set(arr, offset, x);
        FLOAT_LE.set(arr, offset + 4, y);
        INT_LE.set(arr, offset + 8, abgr);
    }

}
