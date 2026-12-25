package github.kasuminova.flare2d.memory;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;

import java.util.function.Supplier;

/**
 * 统一的 GPU 流式环形上传缓冲接口。
 *
 * <p>在支持不可变持久映射缓冲的上下文中自动使用 {@code GL_MAP_WRITE_BIT | GL_MAP_PERSISTENT_BIT | GL_MAP_COHERENT_BIT}
 * 配合分段 Fence 同步；不支持时采用缓冲 orphan（{@code glBufferData(STREAM_DRAW)}）加 {@code glBufferSubData} 路径。
 * 线程模型约束：仅限渲染线程调用。
 */
@ExperimentalFlareApi
public interface StreamingRingBuffer extends AutoCloseable {

    /**
     * 按 1 字节对齐上传指定字节区间并返回切片位置。
     */
    RingSlice upload(byte[] data, int offset, int length);

    /**
     * 按 {@code elementStride} 字节对齐上传指定字节区间，并计算 {@link RingSlice#baseElement()}。
     */
    RingSlice upload(byte[] data, int offset, int length, int elementStride);

    /** 返回当前底层 VBO ID；尚未初始化或已释放时返回 0。 */
    int bufferId();

    /** 返回当前缓冲是否运行在持久映射模式。 */
    boolean isPersistent();

    /** 返回单段容量（字节）。 */
    int segmentSizeBytes();

    /** 返回总段数。 */
    int segmentCount();

    /** 返回总容量（字节）。 */
    int capacityBytes();

    /** 返回最近一次 {@link #upload} 是否向后端发出了 {@code glBindBuffer(GL_ARRAY_BUFFER, ...)} 调用。 */
    boolean lastUploadBoundArrayBuffer();

    /** 上下文重建后丢弃旧缓冲与 Fence 引用，待下次上传时懒重建。 */
    void onContextRecreated();

    /** 在有效上下文中解除映射并删除 VBO 及未消费 Fence。 */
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
