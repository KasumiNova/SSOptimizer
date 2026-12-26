package github.kasuminova.ssoptimizer.common.render.particle;

import github.kasuminova.ssoptimizer.util.math.MathBits;
import org.jctools.queues.MpmcArrayQueue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;

public final class ParticleParameters {
    static final int VERTEX_BYTES = 4 * Float.BYTES + 4;
    static final int INITIAL_PARTICLES = 128;
    static final int MAX_POOLED_PARTICLES = 4096;
    static final int POOL_CAPACITY = 64;

    public enum Kind {
        SMOOTH(4), NEGATIVE(4), SMOKE(7), GENERIC(12), NEBULA(12);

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
        private final ByteBuffer colors;
        private final ByteBuffer positionBytes;
        private final ByteBuffer texCoordBytes;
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
            return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
        }
    }

    private static final ThreadLocal<Vertices> SCRATCH = new ThreadLocal<>();
    private final Kind kind;
    private int[] words;
    private int used;
    private int quads;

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
            float x = at(i + 1), y = at(i + 2);
            if (kind == Kind.SMOOTH || kind == Kind.NEGATIVE) {
                float size = at(i + 3);
                out.positions.put(x).put(y).put(x).put(y + size).put(x + size).put(y + size).put(x + size).put(y);
                attributes(out, color, 0, 0, 1, 1);
                continue;
            }
            float radians = (float) Math.toRadians(at(i + 3));
            float cos = (float) Math.cos(radians), sin = (float) Math.sin(radians);
            float ox = at(i + 4), oy = at(i + 5), width = at(i + 6);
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
                    float height = at(i + 7), tw = at(i + 8), th = at(i + 9);
                    int first = words[i + 10], end = first + words[i + 11];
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

    void expandInterleaved(ByteBuffer dst, int byteOffset) {
        final boolean littleEndian = dst.order() == ByteOrder.LITTLE_ENDIAN;
        int p = byteOffset;
        for (int i = 0; i < used; i += kind.words) {
            int color = words[i];
            int packed = littleEndian ? Integer.reverseBytes(color) : color;
            float x = at(i + 1), y = at(i + 2);
            if (kind == Kind.SMOOTH || kind == Kind.NEGATIVE) {
                float size = at(i + 3);
                putInterleavedVertex(dst, p, x, y, 0.0f, 0.0f, packed);
                putInterleavedVertex(dst, p + VERTEX_BYTES, x, y + size, 0.0f, 1.0f, packed);
                putInterleavedVertex(dst, p + VERTEX_BYTES * 2, x + size, y + size, 1.0f, 1.0f, packed);
                putInterleavedVertex(dst, p + VERTEX_BYTES * 3, x + size, y, 1.0f, 0.0f, packed);
                p += VERTEX_BYTES * 4;
                continue;
            }
            float radians = (float) Math.toRadians(at(i + 3));
            float cos = (float) Math.cos(radians), sin = (float) Math.sin(radians);
            float ox = at(i + 4), oy = at(i + 5), width = at(i + 6);
            switch (kind) {
                case SMOKE -> {
                    putRotatedInterleavedQuad(dst, p, x, y, cos, sin, ox, oy, width, width,
                            0.0f, 0.0f, 1.0f, 1.0f, packed);
                    p += VERTEX_BYTES * 4;
                }
                case NEBULA -> {
                    putRotatedInterleavedQuad(dst, p, x, y, cos, sin, ox, oy, width, at(i + 7),
                            at(i + 8), at(i + 9), at(i + 10), at(i + 11), packed);
                    p += VERTEX_BYTES * 4;
                }
                case GENERIC -> {
                    float height = at(i + 7), tw = at(i + 8), th = at(i + 9);
                    int first = words[i + 10], end = first + words[i + 11];
                    for (int repeat = first; repeat < end; repeat++) {
                        putRotatedInterleavedQuad(dst, p, x, y, cos, sin, ox + repeat, oy, width, height,
                                0.0f, 0.0f, tw, th, packed);
                        p += VERTEX_BYTES * 4;
                    }
                }
                default -> throw new AssertionError(kind);
            }
        }
    }

    private static void putRotatedInterleavedQuad(ByteBuffer dst, int offset,
                                                  float x, float y, float cos, float sin,
                                                  float ox, float oy, float width, float height,
                                                  float u0, float v0, float u1, float v1, int packedColor) {
        float right = ox + width, top = oy + height;
        putInterleavedVertex(dst, offset,
                x + ox * cos - oy * sin, y + ox * sin + oy * cos, u0, v0, packedColor);
        putInterleavedVertex(dst, offset + VERTEX_BYTES,
                x + ox * cos - top * sin, y + ox * sin + top * cos, u0, v1, packedColor);
        putInterleavedVertex(dst, offset + VERTEX_BYTES * 2,
                x + right * cos - top * sin, y + right * sin + top * cos, u1, v1, packedColor);
        putInterleavedVertex(dst, offset + VERTEX_BYTES * 3,
                x + right * cos - oy * sin, y + right * sin + oy * cos, u1, v0, packedColor);
    }

    private static void putInterleavedVertex(ByteBuffer dst, int offset,
                                             float x, float y, float u, float v, int packedColor) {
        dst.putFloat(offset, x);
        dst.putFloat(offset + 4, y);
        dst.putFloat(offset + 8, u);
        dst.putFloat(offset + 12, v);
        dst.putInt(offset + 16, packedColor);
    }

    private float at(int index) {
        return Float.intBitsToFloat(words[index]);
    }

    private static void positions(FloatBuffer out, float x, float y, float cos, float sin,
                                  float ox, float oy, float width, float height) {
        float right = ox + width, top = oy + height;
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
