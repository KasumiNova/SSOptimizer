package github.kasuminova.flare2d.memory;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 统一的 GPU 流式环形上传缓冲接口。
 *
 * <p>在支持不可变持久映射缓冲的上下文中自动使用 {@code GL_MAP_WRITE_BIT | GL_MAP_PERSISTENT_BIT | GL_MAP_COHERENT_BIT}
 * 配合分段 Fence 同步；不支持时在 OpenGL 3.1+ 上采用固定容量动态 VBO 线性追加（{@code GL_MAP_WRITE_BIT | GL_MAP_UNSYNCHRONIZED_BIT}
 * 配合回绕 orphan），在更低版本或映射失败时采用固定容量 orphan 加 {@code glBufferSubData}。
 * 线程模型约束：仅限渲染线程调用。
 */
@ExperimentalFlareApi
public interface StreamingRingBuffer extends AutoCloseable {

    /**
     * 直接向持久映射缓冲或内部暂存直缓写入字节数据的回调。
     */
    @ExperimentalFlareApi
    @FunctionalInterface
    interface BufferWriter { void write(ByteBuffer dst, int dstOffset); }

    /**
     * 按 1 字节对齐上传指定字节区间并返回切片位置。
     */
    RingSlice upload(byte[] data, int offset, int length);

    /**
     * 按 {@code elementStride} 字节对齐上传指定字节区间，并计算 {@link RingSlice#baseElement()}。
     */
    RingSlice upload(byte[] data, int offset, int length, int elementStride);

    /**
     * 按 {@code elementStride} 字节对齐直接上传 {@link ByteBuffer} 中的 {@code [srcOffset, srcOffset + length)} 字节，
     * 不修改调用方缓冲的 {@code position} 与 {@code limit}。
     */
    RingSlice upload(ByteBuffer data, int srcOffset, int length, int elementStride);

    /**
     * 按 {@code elementStride} 字节对齐预留 {@code length} 字节空间并回调 {@code writer} 零拷贝写入。
     * 持久模式与 OpenGL 3.1+ 非持久模式下直接写入原生字节序映射缓冲；不支持范围映射时写入内部复用直缓后再提交至 GPU。
     */
    RingSlice write(int length, int elementStride, BufferWriter writer);

    /**
     * 与 {@link #write(int, int, BufferWriter)} 语义一致，但把定位结果写入调用方提供的可复用 {@code out} 游标，
     * 避免每次上传分配不可变的 {@link RingSlice}；仅限渲染线程即时消费 {@code out}，不得长期持有。
     */
    default void write(int length, int elementStride, BufferWriter writer, RingSliceCursor out) {
        Objects.requireNonNull(out, "out");
        final RingSlice slice = write(length, elementStride, writer);
        out.set(slice.bufferId(), slice.byteOffset(), slice.byteLength(), slice.baseElement(), slice.persistent());
    }

    /**
     * 若当前 OpenGL 上下文尚未创建底层 VBO 则立即初始化，并返回其对象 ID。
     * 若本次调用触发了初始化，{@link #lastUploadBoundArrayBuffer()} 会返回 {@code true}。
     */
    int ensureInitialized();

    /**
     * 返回当前底层 VBO ID；尚未初始化或已释放时返回 0。
     */
    int bufferId();

    /**
     * 返回当前缓冲是否运行在持久映射模式。
     */
    boolean isPersistent();

    /**
     * 返回单段容量（字节）。
     */
    int segmentSizeBytes();

    /**
     * 返回总段数。
     */
    int segmentCount();

    /**
     * 返回总容量（字节）。
     */
    int capacityBytes();

    /**
     * 返回最近一次 {@link #upload}、{@link #write} 或 {@link #ensureInitialized} 是否向后端发出了 {@code glBindBuffer(GL_ARRAY_BUFFER, ...)} 调用。
     */
    boolean lastUploadBoundArrayBuffer();

    /**
     * 返回当前底层缓冲总容量峰值（字节），用于低频内存观测。
     */
    default long peakAllocatedBytes() {
        return capacityBytes();
    }

    /**
     * 消费并归零自上次调用以来累计的上传字节、回绕/orphan 次数、Fence 创建次数与 Fence 等待纳秒。
     */
    default void drainUploadStats(final long @Nullable [] outFourLongs) {
        if (outFourLongs != null && outFourLongs.length >= 4) {
            outFourLongs[0] = 0L;
            outFourLongs[1] = 0L;
            outFourLongs[2] = 0L;
            outFourLongs[3] = 0L;
        }
    }

    /**
     * 上下文重建后丢弃旧缓冲与 Fence 引用，待下次上传时懒重建。
     */
    void onContextRecreated();

    /**
     * 在有效上下文中解除映射并删除 VBO 及未消费 Fence。
     * 注意：该方法会绑定并删除底层 VBO，退出后上下文中的 {@code GL_ARRAY_BUFFER} 绑定可能被重置为 0，
     * 调用方需配合状态跟踪器恢复兼容域绑定。
     */
    @Override
    void close();

    static StreamingRingBuffer create(final GlBackend backend,
                                      final GlCapabilitiesProfile capabilities,
                                      final int totalCapacityBytes,
                                      final int segmentCount) {
        return new StreamingRingBufferImpl(backend, () -> capabilities, totalCapacityBytes, segmentCount);
    }

    static StreamingRingBuffer create(final GlBackend backend,
                                      final Supplier<GlCapabilitiesProfile> capabilitiesSupplier,
                                      final int totalCapacityBytes,
                                      final int segmentCount) {
        return new StreamingRingBufferImpl(backend, capabilitiesSupplier, totalCapacityBytes, segmentCount);
    }

}
