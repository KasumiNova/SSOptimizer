package github.kasuminova.ssoglib.pipeline;

import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReferenceArray;

public final class MrtFrameBatch {

    private static final int INITIAL_PART_CAPACITY = 16;

    public static final class Pool {

        private static final int CAPACITY = 16;

        private final AtomicReferenceArray<@Nullable MrtFrameBatch> slots = new AtomicReferenceArray<>(CAPACITY);

        public MrtFrameBatch acquire() {
            for (int i = 0; i < CAPACITY; i++) {
                if (slots.get(i) != null) {
                    MrtFrameBatch item = slots.getAndSet(i, null);
                    if (item != null) {
                        item.resetHeader();
                        return item;
                    }
                }
            }
            return new MrtFrameBatch();
        }

        public void recycle(@Nullable MrtFrameBatch batch) {
            if (batch == null) {
                return;
            }
            batch.clearPartRefsAndHeader();
            for (int i = 0; i < CAPACITY; i++) {
                if (slots.get(i) == null && slots.compareAndSet(i, null, batch)) {
                    return;
                }
            }
        }

    }

    private float   llx;
    private float   lly;
    private float   visibleWidth;
    private float   visibleHeight;
    private int     viewportWidth;
    private int     viewportHeight;
    private boolean clearBeforeRender;

    private @Nullable MrtFrameData[] parts = new MrtFrameData[INITIAL_PART_CAPACITY];

    private int partCount;
    private int totalInstanceCount;

    public void configureFrame(float llx, float lly, float visibleWidth, float visibleHeight,
                               int viewportWidth, int viewportHeight, boolean clearBeforeRender) {
        this.llx = llx;
        this.lly = lly;
        this.visibleWidth = visibleWidth;
        this.visibleHeight = visibleHeight;
        this.viewportWidth = viewportWidth;
        this.viewportHeight = viewportHeight;
        this.clearBeforeRender = clearBeforeRender;
    }

    public void addPart(@Nullable MrtFrameData part) {
        if (part == null || part.isEmpty()) {
            return;
        }
        int idx = partCount;
        if (idx == parts.length) {
            parts = Arrays.copyOf(parts, parts.length << 1);
        }
        parts[idx] = part;
        partCount = idx + 1;
        totalInstanceCount += part.instanceCount();
    }

    public void recyclePartsAndReset(MrtFrameData.@Nullable Pool framePool) {
        for (int i = 0; i < partCount; i++) {
            MrtFrameData part = parts[i];
            parts[i] = null;
            if (framePool != null && part != null) {
                framePool.recycle(part);
            }
        }
        partCount = 0;
        totalInstanceCount = 0;
        clearBeforeRender = false;
    }

    private void clearPartRefsAndHeader() {
        if (partCount > 0) {
            Arrays.fill(parts, 0, partCount, null);
            partCount = 0;
        }
        totalInstanceCount = 0;
        clearBeforeRender = false;
    }

    private void resetHeader() {
        clearBeforeRender = false;
    }

    public int partCount() {
        return partCount;
    }

    public @Nullable MrtFrameData part(int index) {
        return parts[index];
    }

    public int totalInstanceCount() {
        return totalInstanceCount;
    }

    public boolean isEmpty() {
        return totalInstanceCount == 0;
    }

    public float llx() {
        return llx;
    }

    public float lly() {
        return lly;
    }

    public float visibleWidth() {
        return visibleWidth;
    }

    public float visibleHeight() {
        return visibleHeight;
    }

    public int viewportWidth() {
        return viewportWidth;
    }

    public int viewportHeight() {
        return viewportHeight;
    }

    public boolean clearBeforeRender() {
        return clearBeforeRender;
    }

}
