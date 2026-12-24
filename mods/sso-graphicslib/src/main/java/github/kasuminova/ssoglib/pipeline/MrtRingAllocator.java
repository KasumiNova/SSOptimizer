package github.kasuminova.ssoglib.pipeline;

import java.util.Arrays;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class MrtRingAllocator<F> {
    public static final int OVERFLOW = -1;

    private final int segmentSize;
    private final int segmentCount;
    private final int alignment;
    private final Object[] segmentFences;

    private int currentSegment;
    private int writeOffset;

    public MrtRingAllocator(int segmentSize, int segmentCount, int alignment) {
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

    @SuppressWarnings("unchecked")
    public int allocate(int byteLength, Supplier<F> createFence, Consumer<F> waitAndDelete) {
        if (byteLength <= 0) {
            throw new IllegalArgumentException("分配字节数必须为正数");
        }
        int aligned = alignUp(byteLength, alignment);
        if (aligned > segmentSize) {
            return OVERFLOW;
        }
        if (writeOffset + aligned > segmentSize) {
            segmentFences[currentSegment] = createFence.get();
            currentSegment = (currentSegment + 1) % segmentCount;
            writeOffset = 0;
            F pendingFence = (F) segmentFences[currentSegment];
            if (pendingFence != null) {
                waitAndDelete.accept(pendingFence);
                segmentFences[currentSegment] = null;
            }
        }
        int offset = currentSegment * segmentSize + writeOffset;
        writeOffset += aligned;
        return offset;
    }

    @SuppressWarnings("unchecked")
    public void clearFences(Consumer<F> deleteFence) {
        for (int i = 0; i < segmentFences.length; i++) {
            F fence = (F) segmentFences[i];
            if (fence != null) {
                deleteFence.accept(fence);
                segmentFences[i] = null;
            }
        }
        currentSegment = 0;
        writeOffset = 0;
    }

    public void reset() {
        currentSegment = 0;
        writeOffset = 0;
        Arrays.fill(segmentFences, null);
    }

    private static int alignUp(int value, int alignment) {
        int rem = value % alignment;
        return rem == 0 ? value : value + (alignment - rem);
    }
}
