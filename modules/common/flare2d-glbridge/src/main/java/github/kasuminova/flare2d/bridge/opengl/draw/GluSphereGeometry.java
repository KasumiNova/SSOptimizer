package github.kasuminova.flare2d.bridge.opengl.draw;

import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * 与 LWJGL 2 {@code org.lwjgl.util.glu.Sphere.draw} 在 {@code GLU_FILL} 模式下等价的单位球网格构建器。
 * 顶点数不超过 65535 时输出无符号 16 位索引以减半索引缓冲带宽，否则输出 32 位索引。
 */
public final class GluSphereGeometry {

    public static final int MAX_UNSIGNED_SHORT_VERTICES = 65535;

    private final float[] vertices;

    private final short @Nullable [] shortIndices;
    private final int @Nullable []   intIndices;

    private final int     vertexCount;
    private final int     indexCount;
    private final int     floatsPerVertex;
    private final int     normalOffsetBytes;
    private final int     texCoordOffsetBytes;
    private final boolean hasNormals;
    private final boolean inside;
    private final boolean hasTexCoords;

    private GluSphereGeometry(final float[] vertices,
                              final short @Nullable [] shortIndices,
                              final int @Nullable [] intIndices,
                              final int vertexCount,
                              final int indexCount,
                              final int floatsPerVertex,
                              final int normalOffsetBytes,
                              final int texCoordOffsetBytes,
                              final boolean hasNormals,
                              final boolean inside,
                              final boolean hasTexCoords) {
        this.vertices = vertices;
        this.shortIndices = shortIndices;
        this.intIndices = intIndices;
        this.vertexCount = vertexCount;
        this.indexCount = indexCount;
        this.floatsPerVertex = floatsPerVertex;
        this.normalOffsetBytes = normalOffsetBytes;
        this.texCoordOffsetBytes = texCoordOffsetBytes;
        this.hasNormals = hasNormals;
        this.inside = inside;
        this.hasTexCoords = hasTexCoords;
    }

    public static GluSphereGeometry build(final int slices,
                                          final int stacks,
                                          final boolean hasNormals,
                                          final boolean inside,
                                          final boolean hasTexCoords) {
        if (slices < 3 || stacks < 2) {
            throw new IllegalArgumentException(
                    "球体分段参数无效: slices=" + slices + ", stacks=" + stacks);
        }

        final float nsign = inside ? -1.0f : 1.0f;
        final float drho = (float) Math.PI / (float) stacks;
        final float dtheta = (float) (2.0 * Math.PI) / (float) slices;

        final int floatsPerVertex = 3 + (hasNormals ? 3 : 0) + (hasTexCoords ? 2 : 0);
        final int normalOffsetBytes = hasNormals ? 3 * Float.BYTES : -1;
        final int texCoordOffsetBytes = hasTexCoords ? (hasNormals ? 6 : 3) * Float.BYTES : -1;

        final float[] sinTheta = new float[slices];
        final float[] cosTheta = new float[slices];
        for (int j = 0; j < slices; j++) {
            final float theta = j * dtheta;
            sinTheta[j] = (float) Math.sin(theta);
            cosTheta[j] = (float) Math.cos(theta);
        }

        final long vertexCountLong = hasTexCoords
                ? (long) (stacks + 1) * (slices + 1)
                : 2L + (long) (stacks - 1) * slices;
        final long indexCountLong = 6L * slices * (stacks - 1);
        final long vertexFloatsLong = vertexCountLong * floatsPerVertex;
        if (vertexCountLong > Integer.MAX_VALUE
                || indexCountLong > Integer.MAX_VALUE
                || vertexFloatsLong > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "球体分段数过大导致网格数组溢出: slices=" + slices + ", stacks=" + stacks);
        }

        final int vertexCount = (int) vertexCountLong;
        final int indexCount = (int) indexCountLong;

        final float[] vertices = new float[(int) vertexFloatsLong];
        final boolean useShorts = vertexCount <= MAX_UNSIGNED_SHORT_VERTICES;
        final short[] shortIndices = useShorts ? new short[indexCount] : null;
        final int[] intIndices = useShorts ? null : new int[indexCount];

        if (hasTexCoords) {
            fillTexturedVertices(vertices, slices, stacks, drho, nsign, sinTheta, cosTheta, hasNormals);
            fillTexturedIndices(shortIndices, intIndices, slices, stacks);
        } else {
            fillUntexturedVertices(vertices, slices, stacks, drho, nsign, sinTheta, cosTheta, hasNormals);
            fillUntexturedIndices(shortIndices, intIndices, slices, stacks);
        }

        return new GluSphereGeometry(
                vertices,
                shortIndices,
                intIndices,
                vertexCount,
                indexCount,
                floatsPerVertex,
                normalOffsetBytes,
                texCoordOffsetBytes,
                hasNormals,
                inside,
                hasTexCoords);
    }

    private static void fillUntexturedVertices(final float[] out,
                                               final int slices,
                                               final int stacks,
                                               final float drho,
                                               final float nsign,
                                               final float[] sinTheta,
                                               final float[] cosTheta,
                                               final boolean hasNormals) {
        int p = 0;
        p = putVertex(out, p, 0.0f, 0.0f, nsign, hasNormals, 0.0f, 0.0f, 1.0f, false, 0.0f, 0.0f);

        for (int i = 1; i < stacks; i++) {
            final float rho = i * drho;
            final float sinRho = (float) Math.sin(rho);
            final float cosRho = (float) Math.cos(rho);
            final float z = nsign * cosRho;
            for (int j = 0; j < slices; j++) {
                final float x = -sinTheta[j] * sinRho;
                final float y = cosTheta[j] * sinRho;
                p = putVertex(out, p, x, y, z, hasNormals, x * nsign, y * nsign, cosRho, false, 0.0f, 0.0f);
            }
        }

        putVertex(out, p, 0.0f, 0.0f, -nsign, hasNormals, 0.0f, 0.0f, -1.0f, false, 0.0f, 0.0f);
    }

    private static void fillUntexturedIndices(final short @Nullable [] shortOut,
                                              final int @Nullable [] intOut,
                                              final int slices,
                                              final int stacks) {
        int idx = 0;

        for (int j = 0; j < slices; j++) {
            final int nextJ = (j + 1 == slices) ? 0 : j + 1;
            idx = putTriangle(shortOut, intOut, idx, 0, 1 + j, 1 + nextJ);
        }

        for (int i = 0; i < stacks - 2; i++) {
            final int row0 = 1 + i * slices;
            final int row1 = row0 + slices;
            for (int j = 0; j < slices; j++) {
                final int nextJ = (j + 1 == slices) ? 0 : j + 1;
                idx = putTriangle(shortOut, intOut, idx, row0 + j, row1 + j, row1 + nextJ);
                idx = putTriangle(shortOut, intOut, idx, row0 + j, row1 + nextJ, row0 + nextJ);
            }
        }

        final int lastRing = 1 + (stacks - 2) * slices;
        final int southPole = 1 + (stacks - 1) * slices;
        for (int j = 0; j < slices; j++) {
            final int nextJ = (j + 1 == slices) ? 0 : j + 1;
            idx = putTriangle(shortOut, intOut, idx, southPole, lastRing + nextJ, lastRing + j);
        }
    }

    private static void fillTexturedVertices(final float[] out,
                                             final int slices,
                                             final int stacks,
                                             final float drho,
                                             final float nsign,
                                             final float[] sinTheta,
                                             final float[] cosTheta,
                                             final boolean hasNormals) {
        final float ds = 1.0f / (float) slices;
        final float dt = 1.0f / (float) stacks;
        int p = 0;

        for (int i = 0; i <= stacks; i++) {
            final float t = (i == 0) ? 1.0f : (i == stacks ? 0.0f : 1.0f - i * dt);
            if (i == 0) {
                for (int j = 0; j <= slices; j++) {
                    final float s = (j == slices) ? 1.0f : j * ds;
                    p = putVertex(out, p, 0.0f, 0.0f, nsign, hasNormals, 0.0f, 0.0f, 1.0f, true, s, t);
                }
            } else if (i == stacks) {
                for (int j = 0; j <= slices; j++) {
                    final float s = (j == slices) ? 1.0f : j * ds;
                    p = putVertex(out, p, 0.0f, 0.0f, -nsign, hasNormals, 0.0f, 0.0f, -1.0f, true, s, t);
                }
            } else {
                final float rho = i * drho;
                final float sinRho = (float) Math.sin(rho);
                final float cosRho = (float) Math.cos(rho);
                final float z = nsign * cosRho;
                for (int j = 0; j <= slices; j++) {
                    final float s = (j == slices) ? 1.0f : j * ds;
                    final float st = (j == slices) ? 0.0f : sinTheta[j];
                    final float ct = (j == slices) ? 1.0f : cosTheta[j];
                    final float x = -st * sinRho;
                    final float y = ct * sinRho;
                    p = putVertex(out, p, x, y, z, hasNormals, x * nsign, y * nsign, cosRho, true, s, t);
                }
            }
        }
    }

    private static void fillTexturedIndices(final short @Nullable [] shortOut,
                                            final int @Nullable [] intOut,
                                            final int slices,
                                            final int stacks) {
        final int rowStride = slices + 1;
        int idx = 0;

        // 两极顶点沿经线重合但 UV 不同，跳过面积为零的退化三角形以保持与原版一致的覆盖范围。
        for (int j = 0; j < slices; j++) {
            idx = putTriangle(shortOut, intOut, idx, j, rowStride + j, rowStride + j + 1);
        }

        for (int i = 1; i < stacks - 1; i++) {
            final int row0 = i * rowStride;
            final int row1 = row0 + rowStride;
            for (int j = 0; j < slices; j++) {
                idx = putTriangle(shortOut, intOut, idx, row0 + j, row1 + j, row1 + j + 1);
                idx = putTriangle(shortOut, intOut, idx, row0 + j, row1 + j + 1, row0 + j + 1);
            }
        }

        final int southRing = (stacks - 1) * rowStride;
        final int southPoleRow = stacks * rowStride;
        for (int j = 0; j < slices; j++) {
            idx = putTriangle(shortOut, intOut, idx, southRing + j, southPoleRow + j + 1, southRing + j + 1);
        }
    }

    private static int putVertex(final float[] out,
                                 int p,
                                 final float x,
                                 final float y,
                                 final float z,
                                 final boolean hasNormals,
                                 final float nx,
                                 final float ny,
                                 final float nz,
                                 final boolean hasTexCoords,
                                 final float s,
                                 final float t) {
        out[p++] = x;
        out[p++] = y;
        out[p++] = z;
        if (hasNormals) {
            out[p++] = nx;
            out[p++] = ny;
            out[p++] = nz;
        }
        if (hasTexCoords) {
            out[p++] = s;
            out[p++] = t;
        }
        return p;
    }

    private static int putTriangle(final short @Nullable [] shortOut,
                                   final int @Nullable [] intOut,
                                   int idx,
                                   final int a,
                                   final int b,
                                   final int c) {
        if (shortOut != null) {
            shortOut[idx++] = (short) a;
            shortOut[idx++] = (short) b;
            shortOut[idx++] = (short) c;
        } else {
            final int[] ints = Objects.requireNonNull(intOut);
            ints[idx++] = a;
            ints[idx++] = b;
            ints[idx++] = c;
        }
        return idx;
    }

    public float[] vertices() {
        return vertices;
    }

    public short @Nullable [] shortIndices() {
        return shortIndices;
    }

    public int @Nullable [] intIndices() {
        return intIndices;
    }

    public boolean usesShortIndices() {
        return shortIndices != null;
    }

    public int vertexCount() {
        return vertexCount;
    }

    public int indexCount() {
        return indexCount;
    }

    public int floatsPerVertex() {
        return floatsPerVertex;
    }

    public int strideBytes() {
        return floatsPerVertex * Float.BYTES;
    }

    public int normalOffsetBytes() {
        return normalOffsetBytes;
    }

    public int texCoordOffsetBytes() {
        return texCoordOffsetBytes;
    }

    public boolean hasNormals() {
        return hasNormals;
    }

    public boolean inside() {
        return inside;
    }

    public boolean hasTexCoords() {
        return hasTexCoords;
    }

    public int indexAt(final int i) {
        return shortIndices != null ? (shortIndices[i] & 0xFFFF) : Objects.requireNonNull(intIndices)[i];
    }

}
