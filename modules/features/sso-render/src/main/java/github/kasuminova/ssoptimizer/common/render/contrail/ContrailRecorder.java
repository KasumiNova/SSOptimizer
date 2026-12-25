package github.kasuminova.ssoptimizer.common.render.contrail;

import github.kasuminova.ssoptimizer.bridge.draw.ContrailDraw;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailGroupAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailSegmentAccessor;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.Iterator;
import java.util.List;
import java.util.RandomAccess;
import java.util.function.Consumer;

final class ContrailRecorder implements AutoCloseable {
    private final float alphaScale;
    private final Consumer<ContrailBatch> submit;
    private final ContrailDraw.CurrentColor currentColor;
    private ContrailBatch pending;
    private boolean submitted;

    ContrailRecorder(float alphaScale, Consumer<ContrailBatch> submit) {
        this(alphaScale, new ContrailDraw.CurrentColor(), submit);
    }

    ContrailRecorder(float alphaScale, ContrailDraw.CurrentColor currentColor, Consumer<ContrailBatch> submit) {
        this.alphaScale = alphaScale;
        this.currentColor = currentColor;
        this.submit = submit;
    }

    void capture(ContrailGroupAccessor group, List<Object> segments) {
        Color color = group.ssoptimizer$getColor();
        if (color == null) {
            return;
        }
        int size = segments.size();
        if (size == 0) {
            return;
        }
        int argb = packColorArgb(group, color);
        float duration = group.ssoptimizer$getSegmentDuration();
        Vector2f tail = group.ssoptimizer$getTail();
        if (segments instanceof ContrailSegmentStore store) {
            captureArray(argb, duration, tail, store.rawElements(), size);
        } else if (segments instanceof RandomAccess) {
            captureRandomAccess(argb, duration, tail, segments, size);
        } else {
            captureIterable(argb, duration, tail, segments, size);
        }
    }

    private void captureArray(int argb, float duration, Vector2f tail, Object[] elements, int size) {
        boolean hasTail = tail != null;
        ContrailSegmentAccessor last = null;
        int index = 0;

        while (index < size) {
            ContrailBatch batch = prepareBatchForGroup();
            int slotLimit = batch.remainingSegmentSlotsForNewGroup();
            int maxSegs = Math.min(size - index, slotLimit);
            float[] data = batch.prepareGroupFloats(maxSegs, hasTail);
            int fp = batch.floatUsed();
            int segCount = 0;

            while (index < size && segCount < maxSegs) {
                ContrailSegmentAccessor segment = (ContrailSegmentAccessor) elements[index++];
                Vector2f pos = segment.ssoptimizer$getPosition();
                Vector2f normal = segment.ssoptimizer$getNormal();
                if (pos != null && normal != null) {
                    data[fp] = pos.x;
                    data[fp + 1] = pos.y;
                    data[fp + 2] = normal.x;
                    data[fp + 3] = normal.y;
                    data[fp + 4] = segment.ssoptimizer$getWidth();
                    data[fp + 5] = segment.ssoptimizer$getU();
                    data[fp + 6] = segment.ssoptimizer$getProgress();
                    data[fp + 7] = segment.ssoptimizer$getAlphaMult();
                    fp += ContrailBatch.SEGMENT_FLOATS;
                    segCount++;
                    last = segment;
                }
            }

            boolean wroteTail = false;
            if (index == size && hasTail && last != null && segCount < slotLimit) {
                fp = writeTail(data, fp, tail, last);
                wroteTail = true;
            }

            batch.commitGroup(fp, segCount, wroteTail, argb, duration);
            if (index == size && hasTail && last != null && !wroteTail) {
                emitStandaloneTail(argb, duration, tail, last);
            }
        }
    }

    private void captureRandomAccess(int argb, float duration, Vector2f tail, List<Object> segments, int size) {
        boolean hasTail = tail != null;
        ContrailSegmentAccessor last = null;
        int index = 0;

        while (index < size) {
            ContrailBatch batch = prepareBatchForGroup();
            int slotLimit = batch.remainingSegmentSlotsForNewGroup();
            int maxSegs = Math.min(size - index, slotLimit);
            float[] data = batch.prepareGroupFloats(maxSegs, hasTail);
            int fp = batch.floatUsed();
            int segCount = 0;

            while (index < size && segCount < maxSegs) {
                ContrailSegmentAccessor segment = (ContrailSegmentAccessor) segments.get(index++);
                Vector2f pos = segment.ssoptimizer$getPosition();
                Vector2f normal = segment.ssoptimizer$getNormal();
                if (pos != null && normal != null) {
                    data[fp] = pos.x;
                    data[fp + 1] = pos.y;
                    data[fp + 2] = normal.x;
                    data[fp + 3] = normal.y;
                    data[fp + 4] = segment.ssoptimizer$getWidth();
                    data[fp + 5] = segment.ssoptimizer$getU();
                    data[fp + 6] = segment.ssoptimizer$getProgress();
                    data[fp + 7] = segment.ssoptimizer$getAlphaMult();
                    fp += ContrailBatch.SEGMENT_FLOATS;
                    segCount++;
                    last = segment;
                }
            }

            boolean wroteTail = false;
            if (index == size && hasTail && last != null && segCount < slotLimit) {
                fp = writeTail(data, fp, tail, last);
                wroteTail = true;
            }

            batch.commitGroup(fp, segCount, wroteTail, argb, duration);
            if (index == size && hasTail && last != null && !wroteTail) {
                emitStandaloneTail(argb, duration, tail, last);
            }
        }
    }

    private void captureIterable(int argb, float duration, Vector2f tail, List<Object> segments, int size) {
        boolean hasTail = tail != null;
        ContrailSegmentAccessor last = null;
        Iterator<Object> iterator = segments.iterator();
        int remaining = size;

        while (iterator.hasNext()) {
            ContrailBatch batch = prepareBatchForGroup();
            int slotLimit = batch.remainingSegmentSlotsForNewGroup();
            int maxSegs = Math.min(Math.max(1, remaining), slotLimit);
            float[] data = batch.prepareGroupFloats(maxSegs, hasTail);
            int fp = batch.floatUsed();
            int segCount = 0;

            while (iterator.hasNext() && segCount < maxSegs) {
                ContrailSegmentAccessor segment = (ContrailSegmentAccessor) iterator.next();
                if (remaining > 0) {
                    remaining--;
                }
                Vector2f pos = segment.ssoptimizer$getPosition();
                Vector2f normal = segment.ssoptimizer$getNormal();
                if (pos != null && normal != null) {
                    data[fp] = pos.x;
                    data[fp + 1] = pos.y;
                    data[fp + 2] = normal.x;
                    data[fp + 3] = normal.y;
                    data[fp + 4] = segment.ssoptimizer$getWidth();
                    data[fp + 5] = segment.ssoptimizer$getU();
                    data[fp + 6] = segment.ssoptimizer$getProgress();
                    data[fp + 7] = segment.ssoptimizer$getAlphaMult();
                    fp += ContrailBatch.SEGMENT_FLOATS;
                    segCount++;
                    last = segment;
                }
            }

            boolean finished = !iterator.hasNext();
            boolean wroteTail = false;
            if (finished && hasTail && last != null && segCount < slotLimit) {
                fp = writeTail(data, fp, tail, last);
                wroteTail = true;
            }

            batch.commitGroup(fp, segCount, wroteTail, argb, duration);
            if (finished && hasTail && last != null && !wroteTail) {
                emitStandaloneTail(argb, duration, tail, last);
            }
        }
    }

    private void emitStandaloneTail(int argb, float duration, Vector2f tail, ContrailSegmentAccessor last) {
        ContrailBatch batch = prepareBatchForGroup();
        float[] data = batch.prepareGroupFloats(0, true);
        int fp = writeTail(data, batch.floatUsed(), tail, last);
        batch.commitGroup(fp, 0, true, argb, duration);
    }

    private static int writeTail(float[] data, int fp, Vector2f tail, ContrailSegmentAccessor last) {
        Vector2f normal = last.ssoptimizer$getNormal();
        data[fp] = tail.x;
        data[fp + 1] = tail.y;
        data[fp + 2] = normal.x;
        data[fp + 3] = normal.y;
        data[fp + 4] = last.ssoptimizer$getWidth();
        data[fp + 5] = last.ssoptimizer$getU();
        return fp + ContrailBatch.TAIL_FLOATS;
    }

    static int packColorArgb(ContrailGroupAccessor group, Color color) {
        if (group instanceof ContrailGroupBoundsBridge bridge) {
            return bridge.ssoptimizer$packColorArgb(color);
        }
        return (color.getAlpha() << 24) | (color.getRed() << 16) | (color.getGreen() << 8) | color.getBlue();
    }

    private ContrailBatch prepareBatchForGroup() {
        // 刚好写满的条带等下一组开始或显式 flush 时再提交，确保期间的状态绑定保持原语义。
        if (pending != null && !pending.canFitNewGroup()) {
            flush();
        }
        if (pending == null) {
            pending = ContrailBatch.acquire(alphaScale, currentColor);
        }
        return pending;
    }

    void flush() {
        if (pending != null) {
            ContrailBatch ready = pending;
            pending = null;
            if (ready.empty()) {
                ready.discard();
            } else {
                submit.accept(ready);
                submitted = true;
            }
        }
    }

    void finish(boolean queued) {
        flush();
        if (submitted) {
            currentColor.restore(queued);
        }
    }

    @Override
    public void close() {
        if (pending != null) {
            pending.discard();
            pending = null;
        }
    }
}
