package github.kasuminova.flare2d.memory;

import github.kasuminova.flare2d.ExperimentalFlareApi;

/**
 * 可复用的可变 {@link RingSliceView} 游标，供渲染线程在环形缓冲写入后即时读取切片定位字段。
 *
 * <p>写入方通过 {@link StreamingRingBuffer#write(int, int, StreamingRingBuffer.BufferWriter, RingSliceCursor)}
 * 填充本游标，每次调用都会覆盖前一次的值；未经写入时全部字段为 0 / {@code false}。
 *
 * <p>线程模型约束：游标不含任何同步，仅限单一线程（通常是渲染线程）持有并消费；
 * 严禁将游标实例存入跨帧、跨段或跨方法长期字段（例如延迟上传队列），此类场景必须使用独立的
 * 不可变 {@link RingSlice}。
 */
@ExperimentalFlareApi
public final class RingSliceCursor implements RingSliceView {

    private int     bufferId;
    private int     byteOffset;
    private int     byteLength;
    private int     baseElement;
    private boolean persistent;

    /**
     * 使用 {@link #set} 或 {@link StreamingRingBuffer#write(int, int, StreamingRingBuffer.BufferWriter, RingSliceCursor)} 填充字段。
     */
    public RingSliceCursor() {
    }

    /**
     * 覆盖本游标全部字段。
     *
     * @return 本游标自身，便于调用方链式读取
     */
    public RingSliceCursor set(final int bufferId,
                               final int byteOffset,
                               final int byteLength,
                               final int baseElement,
                               final boolean persistent) {
        this.bufferId = bufferId;
        this.byteOffset = byteOffset;
        this.byteLength = byteLength;
        this.baseElement = baseElement;
        this.persistent = persistent;
        return this;
    }

    /**
     * 将全部字段恢复为未写入状态。
     */
    public void reset() {
        bufferId = 0;
        byteOffset = 0;
        byteLength = 0;
        baseElement = 0;
        persistent = false;
    }

    @Override
    public int bufferId() {
        return bufferId;
    }

    @Override
    public int byteOffset() {
        return byteOffset;
    }

    @Override
    public int byteLength() {
        return byteLength;
    }

    @Override
    public int baseElement() {
        return baseElement;
    }

    @Override
    public boolean persistent() {
        return persistent;
    }

}
