package github.kasuminova.ssoptimizer.common.render.contrail;

import github.kasuminova.ssoptimizer.bridge.draw.ContrailDraw;
import org.jctools.queues.MpmcArrayQueue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

final class ContrailBatch extends ContrailDraw {
    static final int GROUP_HEADER_INTS = 3;
    static final int SEGMENT_FLOATS = 8;
    static final int TAIL_FLOATS = 6;
    static final int INITIAL_GROUPS = 32;
    static final int INITIAL_FLOATS = 4096;
    static final int MAX_POOLED_GROUPS = 2048;
    static final int MAX_POOLED_FLOATS = 65_536;
    static final int POOL_CAPACITY = 64;

    private static final int TAIL_FLAG = Integer.MIN_VALUE;
    private static final boolean LITTLE_ENDIAN = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
    private static final MpmcArrayQueue<ContrailBatch> IDLE = new MpmcArrayQueue<>(POOL_CAPACITY);
    private static final ThreadLocal<ByteBuffer> VERTICES = ThreadLocal.withInitial(() ->
            ByteBuffer.allocateDirect(65_536).order(ByteOrder.nativeOrder()));

    // 每个组头占 3 个 int：[0] 为段数（最高位标记含尾点），[1] 为 ARGB，[2] 为 duration 的原始位模式。
    private int[] headers = new int[INITIAL_GROUPS * GROUP_HEADER_INTS];
    private int headerUsed;
    private float[] floats = new float[INITIAL_FLOATS];
    private int floatUsed;
    private int vertexCount;
    private float alphaScale;

    private ContrailBatch() {
    }

    static ContrailBatch acquire(float alphaScale, CurrentColor currentColor) {
        ContrailBatch batch = IDLE.relaxedPoll();
        if (batch == null) {
            batch = IDLE.poll();
        }
        if (batch == null) {
            batch = new ContrailBatch();
        }
        batch.alphaScale = alphaScale;
        batch.currentColor = currentColor;
        return batch;
    }

    static int pooledCount() {
        return IDLE.size();
    }

    static void drainPoolForTest() {
        while (IDLE.poll() != null) {
            // 清空空闲池以便测试断言容量边界
        }
    }

    boolean full() {
        return vertexCount >= STRIP_LIMIT;
    }

    boolean empty() {
        return vertexCount == 0;
    }

    boolean canFitNewGroup() {
        return vertexCount == 0 || vertexCount <= STRIP_LIMIT - 4;
    }

    int remainingSegmentSlotsForNewGroup() {
        return vertexCount == 0 ? (STRIP_LIMIT >>> 1) : ((STRIP_LIMIT - vertexCount - 2) >>> 1);
    }

    int floatUsed() {
        return floatUsed;
    }

    int vertexCount() {
        return vertexCount;
    }

    int groupCount() {
        return headerUsed / GROUP_HEADER_INTS;
    }

    int headerCapacity() {
        return headers.length;
    }

    int floatCapacity() {
        return floats.length;
    }

    float[] prepareGroupFloats(int maxSegments, boolean reserveTail) {
        int requiredHeaders = headerUsed + GROUP_HEADER_INTS;
        if (requiredHeaders > headers.length) {
            headers = Arrays.copyOf(headers, grownCapacity(headers.length, requiredHeaders));
        }
        int requiredFloats = Math.addExact(
                floatUsed,
                Math.multiplyExact(maxSegments, SEGMENT_FLOATS) + (reserveTail ? TAIL_FLOATS : 0)
        );
        if (requiredFloats > floats.length) {
            floats = Arrays.copyOf(floats, grownCapacity(floats.length, requiredFloats));
        }
        return floats;
    }

    void commitGroup(int newFloatUsed, int segmentCount, boolean hasTail, int argb, float duration) {
        if (segmentCount == 0 && !hasTail) {
            return;
        }
        if (vertexCount != 0) {
            vertexCount += 2;
        }
        int h = headerUsed;
        headers[h] = hasTail ? (segmentCount | TAIL_FLAG) : segmentCount;
        headers[h + 1] = argb;
        headers[h + 2] = Float.floatToRawIntBits(duration);
        headerUsed = h + GROUP_HEADER_INTS;
        floatUsed = newFloatUsed;
        vertexCount += (segmentCount + (hasTail ? 1 : 0)) << 1;
    }

    boolean canAppend(ContrailBatch other) {
        if (other == null || other.vertexCount == 0) {
            return true;
        }
        int combined = vertexCount == 0 ? other.vertexCount : vertexCount + 2 + other.vertexCount;
        return combined <= STRIP_LIMIT;
    }

    void appendFrom(ContrailBatch other) {
        if (other == null || other.vertexCount == 0) {
            return;
        }
        int requiredHeaders = Math.addExact(headerUsed, other.headerUsed);
        if (requiredHeaders > headers.length) {
            headers = Arrays.copyOf(headers, grownCapacity(headers.length, requiredHeaders));
        }
        int requiredFloats = Math.addExact(floatUsed, other.floatUsed);
        if (requiredFloats > floats.length) {
            floats = Arrays.copyOf(floats, grownCapacity(floats.length, requiredFloats));
        }
        System.arraycopy(other.headers, 0, headers, headerUsed, other.headerUsed);
        System.arraycopy(other.floats, 0, floats, floatUsed, other.floatUsed);
        headerUsed = requiredHeaders;
        floatUsed = requiredFloats;
        vertexCount = vertexCount == 0 ? other.vertexCount : vertexCount + 2 + other.vertexCount;
    }

    void enqueue() {
        submitRecorded();
    }

    void drawDirect() {
        draw(false);
    }

    @Override
    protected void releaseParameters() {
        headerUsed = 0;
        floatUsed = 0;
        vertexCount = 0;
        alphaScale = 0.0f;
        if (headers.length <= MAX_POOLED_GROUPS * GROUP_HEADER_INTS && floats.length <= MAX_POOLED_FLOATS) {
            IDLE.offer(this);
        }
    }

    @Override
    protected ByteBuffer expand() {
        int bytes = Math.multiplyExact(vertexCount, VERTEX_BYTES);
        ByteBuffer out = VERTICES.get();
        if (bytes > out.capacity()) {
            out = ByteBuffer.allocateDirect(grownCapacity(out.capacity(), bytes)).order(ByteOrder.nativeOrder());
            VERTICES.set(out);
        }
        out.clear();

        final int[] hdrs = this.headers;
        final float[] data = this.floats;
        final int hdrEnd = this.headerUsed;
        final float scale = this.alphaScale;

        int fp = 0;
        boolean hasWritten = false;
        float lastX = 0.0f;
        float lastY = 0.0f;
        float lastU = 0.0f;
        int lastPacked = 0;

        for (int h = 0; h < hdrEnd; h += GROUP_HEADER_INTS) {
            int header = hdrs[h];
            int count = header & ~TAIL_FLAG;
            boolean hasTail = (header & TAIL_FLAG) != 0;
            int argb = hdrs[h + 1];
            float duration = Float.intBitsToFloat(hdrs[h + 2]);
            float fadeWindow = duration <= 0.0f ? 0.5f : Math.min(0.5f, 0.05f / duration);
            float invFadeSpan = 1.0f - fadeWindow;
            int baseAlpha = argb >>> 24;
            int rgb = argb << 8;

            if (hasWritten) {
                out.putFloat(lastX).putFloat(lastY).putFloat(lastU).putFloat(0.99f).putInt(lastPacked);
                out.putFloat(lastX).putFloat(lastY).putFloat(lastU).putFloat(0.99f).putInt(lastPacked);
            }

            for (int i = 0; i < count; i++, fp += SEGMENT_FLOATS) {
                float x = data[fp];
                float y = data[fp + 1];
                float nx = data[fp + 2];
                float ny = data[fp + 3];
                float width = data[fp + 4] * 0.5f;
                float u = data[fp + 5];
                float progress = data[fp + 6];
                float alphaMult = data[fp + 7];

                float brightness = progress < fadeWindow ? progress * 10.0f : (1.0f - progress) / invFadeSpan;
                brightness *= scale;
                int alpha = Math.clamp((int) (baseAlpha * alphaMult * brightness), 0, 255);
                int rgba = rgb | alpha;
                int packed = LITTLE_ENDIAN ? Integer.reverseBytes(rgba) : rgba;

                float dx = nx * width;
                float dy = ny * width;
                float rx = x + dx;
                float ry = y + dy;
                out.putFloat(x - dx).putFloat(y - dy).putFloat(u).putFloat(0.01f).putInt(packed);
                out.putFloat(rx).putFloat(ry).putFloat(u).putFloat(0.99f).putInt(packed);
                lastX = rx;
                lastY = ry;
                lastU = u;
                lastPacked = packed;
                hasWritten = true;
            }

            if (hasTail) {
                float x = data[fp];
                float y = data[fp + 1];
                float nx = data[fp + 2];
                float ny = data[fp + 3];
                float width = data[fp + 4] * 0.25f;
                float u = data[fp + 5];
                fp += TAIL_FLOATS;

                int packed = LITTLE_ENDIAN ? Integer.reverseBytes(rgb) : rgb;
                float dx = nx * width;
                float dy = ny * width;
                float rx = x + dx;
                float ry = y + dy;
                out.putFloat(x - dx).putFloat(y - dy).putFloat(u).putFloat(0.01f).putInt(packed);
                out.putFloat(rx).putFloat(ry).putFloat(u).putFloat(0.99f).putInt(packed);
                lastX = rx;
                lastY = ry;
                lastU = u;
                lastPacked = packed;
                hasWritten = true;
            }
        }
        return out.flip();
    }

    private static int grownCapacity(int oldCapacity, int required) {
        int doubled = oldCapacity << 1;
        if (doubled < 0) {
            return required;
        }
        return Math.max(required, doubled);
    }
}
