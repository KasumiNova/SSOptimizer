package github.kasuminova.flare2d.memory;

import github.kasuminova.flare2d.ExperimentalFlareApi;

/**
 * 一次流式上传在 GPU 环形缓冲中的切片定位结果。
 *
 * @param bufferId    目标 VBO 对象 ID
 * @param byteOffset  切片在 VBO 中的起始字节偏移
 * @param byteLength  切片字节长度
 * @param baseElement 按调用方传入的 {@code elementStride} 换算出的起始元素下标
 * @param persistent  本次上传是否位于持久一致映射缓冲中
 */
@ExperimentalFlareApi
public record RingSlice(
        int bufferId,
        int byteOffset,
        int byteLength,
        int baseElement,
        boolean persistent
) implements RingSliceView {
}
