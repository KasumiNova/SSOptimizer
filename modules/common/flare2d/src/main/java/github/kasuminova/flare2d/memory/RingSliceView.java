package github.kasuminova.flare2d.memory;

import github.kasuminova.flare2d.ExperimentalFlareApi;

/**
 * 一次流式上传在 GPU 环形缓冲中的切片定位结果的只读视图。
 *
 * <p>供渲染线程在写入后即时消费切片字段的只读路径使用，避免为每次上传分配不可变的 {@link RingSlice} record。
 * 实现方可以是被复用的可变游标（{@link RingSliceCursor}），调用方不得把视图实例跨调用长期持有。
 */
@ExperimentalFlareApi
public interface RingSliceView {

    /**
     * 目标 VBO 对象 ID。
     */
    int bufferId();

    /**
     * 切片在 VBO 中的起始字节偏移。
     */
    int byteOffset();

    /**
     * 切片字节长度。
     */
    int byteLength();

    /**
     * 按调用方传入的 {@code elementStride} 换算出的起始元素下标。
     */
    int baseElement();

    /**
     * 本次上传是否位于持久一致映射缓冲中。
     */
    boolean persistent();

}
