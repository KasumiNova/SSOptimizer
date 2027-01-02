package github.kasuminova.ssoptimizer.common.render.particle;

import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.util.buffer.LittleEndianBytes;
import github.kasuminova.ssoptimizer.util.math.MathBits;
import org.jctools.queues.MpmcArrayQueue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;

public final class ParticleParameters {

    static final int VERTEX_BYTES         = Standard2DPipelines.POS_UV_COLOR_SLOT_VERTEX_BYTES;
    static final int INITIAL_PARTICLES    = 128;
    static final int MAX_POOLED_PARTICLES = 4096;
    static final int POOL_CAPACITY        = 64;

    public enum Kind {

        SMOOTH(4),
        NEGATIVE(4),
        SMOKE(7),
        GENERIC(12),
        NEBULA(12);

        final int words;
        final int maxPooledWords;

        final MpmcArrayQueue<ParticleParameters> idle = new MpmcArrayQueue<>(POOL_CAPACITY);

        Kind(int words) {
            this.words = words;
            this.maxPooledWords = MAX_POOLED_PARTICLES * words;
        }

        ParticleParameters acquire() {
            ParticleParameters batch = idle.relaxedPoll();
            if (batch == null) {
                batch = idle.poll();
            }
            return batch == null ? new ParticleParameters(this) : batch;
        }

        int pooledCount() {
            return idle.size();
        }

    }

    public static final class Vertices {

        private final ByteBuffer  colors;
        private final ByteBuffer  positionBytes;
        private final ByteBuffer  texCoordBytes;
        private final FloatBuffer positions;
        private final FloatBuffer texCoords;

        private Vertices(int quads) {
            this.colors = buffer(quads * 16);
            this.positionBytes = buffer(quads * 32);
            this.texCoordBytes = buffer(quads * 32);
            this.positions = this.positionBytes.asFloatBuffer();
            this.texCoords = this.texCoordBytes.asFloatBuffer();
        }

        public ByteBuffer colors() {
            return colors;
        }

        public FloatBuffer positions() {
            return positions;
        }

        public FloatBuffer texCoords() {
            return texCoords;
        }

        public ByteBuffer positionBytes() {
            return positionBytes;
        }

        public ByteBuffer texCoordBytes() {
            return texCoordBytes;
        }

        private static ByteBuffer buffer(int bytes) {
            return ByteBuffer.allocate(bytes).order(ByteOrder.nativeOrder());
        }

    }

    private static final ThreadLocal<Vertices> SCRATCH = new ThreadLocal<>();

    private final Kind kind;
    private int[]      words;
    private int        used;
    private int        quads;

    private ParticleParameters(Kind kind) {
        this.kind = kind;
        this.words = new int[INITIAL_PARTICLES * kind.words];
    }

    static int rgba(int r, int g, int b, int a) {
        return r << 24 | (g & 255) << 16 | (b & 255) << 8 | (a & 255);
    }

    public void release() {
        used = 0;
        quads = 0;
        if (words.length <= kind.maxPooledWords) {
            kind.idle.offer(this);
        }
    }

    public boolean smooth() {
        return kind == Kind.SMOOTH;
    }

    Kind kind() {
        return kind;
    }

    boolean isEmpty() {
        return used == 0;
    }

    int quadCount() {
        return quads;
    }

    int lastColorRgba() {
        return used == 0 ? 0 : words[used - kind.words];
    }

    int wordCapacity() {
        return words.length;
    }

    void appendFrom(ParticleParameters other) {
        if (other == null || other.used == 0) {
            return;
        }
        int required = used + other.used;
        ensureWordCapacity(required);
        System.arraycopy(other.words, 0, words, used, other.used);
        used = required;
        quads += other.quads;
    }

    private void ensureWordCapacity(int required) {
        if (required <= words.length) {
            return;
        }
        int next = words.length;
        while (next < required) {
            int doubled = next << 1;
            if (doubled < 0) {
                next = required;
                break;
            }
            next = doubled;
        }
        words = Arrays.copyOf(words, next);
    }

    private int append(int color, int count) {
        int start = used;
        int end = start + kind.words;
        if (end > words.length) {
            ensureWordCapacity(end);
        }
        words[start] = color;
        used = end;
        quads += count;
        return start + 1;
    }

    void axis(int color, float x, float y, float size) {
        int i = append(color, 1);
        words[i] = Float.floatToRawIntBits(x);
        words[i + 1] = Float.floatToRawIntBits(y);
        words[i + 2] = Float.floatToRawIntBits(size);
    }

    private int rotated(int color, int count, float x, float y, float angle, float ox, float oy, float width) {
        int i = append(color, count);
        words[i] = Float.floatToRawIntBits(x);
        words[i + 1] = Float.floatToRawIntBits(y);
        words[i + 2] = Float.floatToRawIntBits(angle);
        words[i + 3] = Float.floatToRawIntBits(ox);
        words[i + 4] = Float.floatToRawIntBits(oy);
        words[i + 5] = Float.floatToRawIntBits(width);
        return i + 6;
    }

    void smoke(int color, float x, float y, float angle, float ox, float oy, float size) {
        rotated(color, 1, x, y, angle, ox, oy, size);
    }

    void generic(int color, float x, float y, float angle, float ox, float oy, float width, float height,
                 float tw, float th, int first, int count) {
        int i = rotated(color, count, x, y, angle, ox, oy, width);
        words[i] = Float.floatToRawIntBits(height);
        words[i + 1] = Float.floatToRawIntBits(tw);
        words[i + 2] = Float.floatToRawIntBits(th);
        words[i + 3] = first;
        words[i + 4] = count;
    }

    void nebula(int color, float x, float y, float angle, float ox, float oy, float width, float height,
                float u0, float v0, float u1, float v1) {
        int i = rotated(color, 1, x, y, angle, ox, oy, width);
        words[i] = Float.floatToRawIntBits(height);
        words[i + 1] = Float.floatToRawIntBits(u0);
        words[i + 2] = Float.floatToRawIntBits(v0);
        words[i + 3] = Float.floatToRawIntBits(u1);
        words[i + 4] = Float.floatToRawIntBits(v1);
    }

    public Vertices expand() {
        Vertices out = SCRATCH.get();
        if (out == null || out.colors.capacity() < quads * 16) {
            out = new Vertices(MathBits.nextPowerOfTwo(Math.max(16, quads)));
            SCRATCH.set(out);
        }
        out.colors.clear();
        out.positions.clear();
        out.texCoords.clear();
        for (int i = 0; i < used; i += kind.words) {
            int color = words[i];
            float x = at(i + 1);
            float y = at(i + 2);
            if (kind == Kind.SMOOTH || kind == Kind.NEGATIVE) {
                float size = at(i + 3);
                out.positions.put(x).put(y).put(x).put(y + size).put(x + size).put(y + size).put(x + size).put(y);
                attributes(out, color, 0, 0, 1, 1);
                continue;
            }
            float radians = (float) Math.toRadians(at(i + 3));
            float cos = (float) Math.cos(radians);
            float sin = (float) Math.sin(radians);
            float ox = at(i + 4);
            float oy = at(i + 5);
            float width = at(i + 6);
            switch (kind) {
                case SMOKE -> {
                    positions(out.positions, x, y, cos, sin, ox, oy, width, width);
                    attributes(out, color, 0, 0, 1, 1);
                }
                case NEBULA -> {
                    positions(out.positions, x, y, cos, sin, ox, oy, width, at(i + 7));
                    attributes(out, color, at(i + 8), at(i + 9), at(i + 10), at(i + 11));
                }
                case GENERIC -> {
                    float height = at(i + 7);
                    float tw = at(i + 8);
                    float th = at(i + 9);
                    int first = words[i + 10];
                    int end = first + words[i + 11];
                    for (int repeat = first; repeat < end; repeat++) {
                        positions(out.positions, x, y, cos, sin, ox + repeat, oy, width, height);
                        attributes(out, color, 0, 0, tw, th);
                    }
                }
                default -> throw new AssertionError(kind);
            }
        }
        out.colors.flip();
        out.positions.flip();
        out.texCoords.flip();
        return out;
    }

    void expandInterleaved(final ByteBuffer dst, final int byteOffset) {
        final boolean littleEndian = dst.order() == ByteOrder.LITTLE_ENDIAN;
        final int[] w = this.words;
        final int len = this.used;
        switch (kind) {
            case SMOOTH, NEGATIVE -> expandAxisInterleaved(w, len, dst, byteOffset, littleEndian);
            case SMOKE -> expandSmokeInterleaved(w, len, dst, byteOffset, littleEndian);
            case NEBULA -> expandNebulaInterleaved(w, len, dst, byteOffset, littleEndian);
            case GENERIC -> expandGenericInterleaved(w, len, dst, byteOffset, littleEndian);
        }
    }

    private static void expandAxisInterleaved(final int[] w, final int len,
                                              final ByteBuffer dst, final int byteOffset,
                                              final boolean littleEndian) {
        int p = byteOffset;
        for (int i = 0; i < len; i += 4) {
            final int color = w[i];
            final int packed = littleEndian ? Integer.reverseBytes(color) : color;
            final float x = Float.intBitsToFloat(w[i + 1]);
            final float y = Float.intBitsToFloat(w[i + 2]);
            final float size = Float.intBitsToFloat(w[i + 3]);
            final float x1 = x + size;
            final float y1 = y + size;
            putInterleavedVertex(dst, p, x, y, 0.0f, 0.0f, packed);
            putInterleavedVertex(dst, p + VERTEX_BYTES, x, y1, 0.0f, 1.0f, packed);
            putInterleavedVertex(dst, p + VERTEX_BYTES * 2, x1, y1, 1.0f, 1.0f, packed);
            putInterleavedVertex(dst, p + VERTEX_BYTES * 3, x1, y, 1.0f, 0.0f, packed);
            p += VERTEX_BYTES * 4;
        }
    }

    private static void expandSmokeInterleaved(final int[] w, final int len,
                                               final ByteBuffer dst, final int byteOffset,
                                               final boolean littleEndian) {
        int p = byteOffset;
        for (int i = 0; i < len; i += 7) {
            final int color = w[i];
            final int packed = littleEndian ? Integer.reverseBytes(color) : color;
            final float x = Float.intBitsToFloat(w[i + 1]);
            final float y = Float.intBitsToFloat(w[i + 2]);
            final float angle = Float.intBitsToFloat(w[i + 3]);
            final float cos;
            final float sin;
            if (angle == 0.0f) {
                cos = 1.0f;
                sin = 0.0f;
            } else {
                final float radians = (float) Math.toRadians(angle);
                cos = (float) Math.cos(radians);
                sin = (float) Math.sin(radians);
            }
            final float ox = Float.intBitsToFloat(w[i + 4]);
            final float oy = Float.intBitsToFloat(w[i + 5]);
            final float size = Float.intBitsToFloat(w[i + 6]);
            putRotatedInterleavedQuad(dst, p, x, y, cos, sin, ox, oy, size, size,
                    0.0f, 0.0f, 1.0f, 1.0f, packed);
            p += VERTEX_BYTES * 4;
        }
    }

    private static void expandNebulaInterleaved(final int[] w, final int len,
                                                final ByteBuffer dst, final int byteOffset,
                                                final boolean littleEndian) {
        int p = byteOffset;
        for (int i = 0; i < len; i += 12) {
            final int color = w[i];
            final int packed = littleEndian ? Integer.reverseBytes(color) : color;
            final float x = Float.intBitsToFloat(w[i + 1]);
            final float y = Float.intBitsToFloat(w[i + 2]);
            final float angle = Float.intBitsToFloat(w[i + 3]);
            final float cos;
            final float sin;
            if (angle == 0.0f) {
                cos = 1.0f;
                sin = 0.0f;
            } else {
                final float radians = (float) Math.toRadians(angle);
                cos = (float) Math.cos(radians);
                sin = (float) Math.sin(radians);
            }
            putRotatedInterleavedQuad(dst, p, x, y, cos, sin,
                    Float.intBitsToFloat(w[i + 4]), Float.intBitsToFloat(w[i + 5]),
                    Float.intBitsToFloat(w[i + 6]), Float.intBitsToFloat(w[i + 7]),
                    Float.intBitsToFloat(w[i + 8]), Float.intBitsToFloat(w[i + 9]),
                    Float.intBitsToFloat(w[i + 10]), Float.intBitsToFloat(w[i + 11]),
                    packed);
            p += VERTEX_BYTES * 4;
        }
    }

    private static void expandGenericInterleaved(final int[] w, final int len,
                                                 final ByteBuffer dst, final int byteOffset,
                                                 final boolean littleEndian) {
        int p = byteOffset;
        for (int i = 0; i < len; i += 12) {
            final int color = w[i];
            final int packed = littleEndian ? Integer.reverseBytes(color) : color;
            final float x = Float.intBitsToFloat(w[i + 1]);
            final float y = Float.intBitsToFloat(w[i + 2]);
            final float angle = Float.intBitsToFloat(w[i + 3]);
            final float cos;
            final float sin;
            if (angle == 0.0f) {
                cos = 1.0f;
                sin = 0.0f;
            } else {
                final float radians = (float) Math.toRadians(angle);
                cos = (float) Math.cos(radians);
                sin = (float) Math.sin(radians);
            }
            final float ox = Float.intBitsToFloat(w[i + 4]);
            final float oy = Float.intBitsToFloat(w[i + 5]);
            final float width = Float.intBitsToFloat(w[i + 6]);
            final float height = Float.intBitsToFloat(w[i + 7]);
            final float tw = Float.intBitsToFloat(w[i + 8]);
            final float th = Float.intBitsToFloat(w[i + 9]);
            final int first = w[i + 10];
            final int end = first + w[i + 11];
            for (int repeat = first; repeat < end; repeat++) {
                putRotatedInterleavedQuad(dst, p, x, y, cos, sin, ox + repeat, oy, width, height,
                        0.0f, 0.0f, tw, th, packed);
                p += VERTEX_BYTES * 4;
            }
        }
    }

    private static void putRotatedInterleavedQuad(final ByteBuffer dst, final int offset,
                                                  final float x, final float y, final float cos, final float sin,
                                                  final float ox, final float oy, final float width, final float height,
                                                  final float u0, final float v0, final float u1, final float v1,
                                                  final int packedColor) {
        final float right = ox + width;
        final float top = oy + height;
        final float oxCos = ox * cos;
        final float oxSin = ox * sin;
        final float oyCos = oy * cos;
        final float oySin = oy * sin;
        final float rightCos = right * cos;
        final float rightSin = right * sin;
        final float topCos = top * cos;
        final float topSin = top * sin;
        if (LittleEndianBytes.isLittleEndianHeap(dst)) {
            final byte[] arr = dst.array();
            final int base = LittleEndianBytes.checkHeapSliceBounds(dst, offset, VERTEX_BYTES * 4);
            Standard2DPipelines.putPosUvColorSlot0(arr, base, x + oxCos - oySin, y + oxSin + oyCos, u0, v0, packedColor);
            Standard2DPipelines.putPosUvColorSlot0(arr, base + VERTEX_BYTES, x + oxCos - topSin, y + oxSin + topCos, u0, v1, packedColor);
            Standard2DPipelines.putPosUvColorSlot0(arr, base + VERTEX_BYTES * 2,
                    x + rightCos - topSin, y + rightSin + topCos, u1, v1, packedColor);
            Standard2DPipelines.putPosUvColorSlot0(arr, base + VERTEX_BYTES * 3,
                    x + rightCos - oySin, y + rightSin + oyCos, u1, v0, packedColor);
            return;
        }
        putInterleavedVertex(dst, offset, x + oxCos - oySin, y + oxSin + oyCos, u0, v0, packedColor);
        putInterleavedVertex(dst, offset + VERTEX_BYTES, x + oxCos - topSin, y + oxSin + topCos, u0, v1, packedColor);
        putInterleavedVertex(dst, offset + VERTEX_BYTES * 2,
                x + rightCos - topSin, y + rightSin + topCos, u1, v1, packedColor);
        putInterleavedVertex(dst, offset + VERTEX_BYTES * 3,
                x + rightCos - oySin, y + rightSin + oyCos, u1, v0, packedColor);
    }

    private static void putInterleavedVertex(ByteBuffer dst, int offset,
                                             float x, float y, float u, float v, int packedColor) {
        if (LittleEndianBytes.isLittleEndianHeap(dst)) {
            final int base = LittleEndianBytes.checkHeapSliceBounds(dst, offset, VERTEX_BYTES);
            Standard2DPipelines.putPosUvColorSlot0(dst.array(), base, x, y, u, v, packedColor);
            return;
        }
        dst.putFloat(offset, x);
        dst.putFloat(offset + 4, y);
        dst.putFloat(offset + 8, u);
        dst.putFloat(offset + 12, v);
        dst.putInt(offset + 16, packedColor);
        dst.putFloat(offset + 20, 0.0f);
    }

    private float at(int index) {
        return Float.intBitsToFloat(words[index]);
    }

    private static void positions(FloatBuffer out, float x, float y, float cos, float sin,
                                  float ox, float oy, float width, float height) {
        float right = ox + width;
        float top = oy + height;
        out.put(x + ox * cos - oy * sin).put(y + ox * sin + oy * cos);
        out.put(x + ox * cos - top * sin).put(y + ox * sin + top * cos);
        out.put(x + right * cos - top * sin).put(y + right * sin + top * cos);
        out.put(x + right * cos - oy * sin).put(y + right * sin + oy * cos);
    }

    private static void attributes(Vertices out, int color, float u0, float v0, float u1, float v1) {
        int rgba = ByteOrder.nativeOrder() == ByteOrder.BIG_ENDIAN ? color : Integer.reverseBytes(color);
        out.colors.putInt(rgba).putInt(rgba).putInt(rgba).putInt(rgba);
        out.texCoords.put(u0).put(v0).put(u0).put(v1).put(u1).put(v1).put(u1).put(v0);
    }

}
