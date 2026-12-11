package github.kasuminova.ssoptimizer.bridge.memory;

import java.util.Arrays;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 多分段持久化环形缓冲偏移分配器与 GPU fence 生命周期状态机。 */
public final class RingBufferAllocator<F> {
    public static final int OVERFLOW = -1;

    private final int segmentSize;
    private final int segmentCount;
    private final int alignment;
    private final Object[] segmentFences;

    private int currentSegment;
    private int writeOffset;

    public RingBufferAllocator(final int segmentSize, final int segmentCount, final int alignment) {
        if (segmentSize <= 0 || segmentCount <= 0 || alignment <= 0) {
            throw new IllegalArgumentException("环形缓冲参数必须为正数");
        }
        if (segmentSize % alignment != 0) {
            throw new IllegalArgumentException("段大小必须能被对齐字节整除");
        }
        this.segmentSize = segmentSize;
        this.segmentCount = segmentCount;
        this.alignment = alignment;
        this.segmentFences = new Object[segmentCount];
    }

    public int totalBytes() {
        return segmentSize * segmentCount;
    }

    public int segmentSize() {
        return segmentSize;
    }

    public int currentSegment() {
        return currentSegment;
    }

    public int writeOffset() {
        return writeOffset;
    }

    @SuppressWarnings("unchecked")
    public F segmentFence(final int segment) {
        return (F) segmentFences[segment];
    }

    /**
     * 分配对齐后的环形缓冲字节偏移。
     * 段内写入严格单调递增，仅在写满切出当前段时插入实时 fence，回绕进入带 fence 的旧段时等待并消费。
     */
    @SuppressWarnings("unchecked")
    public int allocate(final int byteLength, final Supplier<F> createFence, final Consumer<F> waitAndDelete) {
        if (byteLength <= 0) {
            throw new IllegalArgumentException("分配字节数必须为正数");
        }
        final int aligned = alignUp(byteLength, alignment);
        if (aligned > segmentSize) {
            return OVERFLOW;
        }
        if (writeOffset + aligned > segmentSize) {
            segmentFences[currentSegment] = createFence.get();
            currentSegment = (currentSegment + 1) % segmentCount;
            writeOffset = 0;
            final F pendingFence = (F) segmentFences[currentSegment];
            if (pendingFence != null) {
                waitAndDelete.accept(pendingFence);
                segmentFences[currentSegment] = null;
            }
        }
        final int offset = currentSegment * segmentSize + writeOffset;
        writeOffset += aligned;
        return offset;
    }

    public void reset() {
        currentSegment = 0;
        writeOffset = 0;
        Arrays.fill(segmentFences, null);
    }

    private static int alignUp(final int value, final int alignment) {
        final int rem = value % alignment;
        return rem == 0 ? value : value + (alignment - rem);
    }
}
