package github.kasuminova.flare2d.bridge.opengl.sprite;

import java.nio.FloatBuffer;

/**
 * 32 层 2D 仿射矩阵栈，折叠列主序 2x3 变换并维护每层相对增量以便同步回 OpenGL 矩阵栈。
 */
public final class SpriteMatrixStack {

    public static final int    MAX_DEPTH  = 32;
    private static final float DEG_TO_RAD = 0.017453292519943295769f;
    private static final int   STRIDE     = 6;

    // 列主序 2x3：[m00, m10, m01, m11, tx, ty]
    private final float[]   total      = new float[MAX_DEPTH * STRIDE];
    private final float[]   delta      = new float[MAX_DEPTH * STRIDE];
    private final boolean[] deltaDirty = new boolean[MAX_DEPTH];

    private int     depth;
    private boolean totalDirty;

    public SpriteMatrixStack() {
        reset();
    }

    public void reset() {
        depth = 0;
        totalDirty = false;
        setIdentity(total, 0);
        setIdentity(delta, 0);
        deltaDirty[0] = false;
    }

    public int depth() {
        return depth;
    }

    public boolean isTotalDirty() {
        return totalDirty;
    }

    public boolean hasPendingState() {
        return depth > 0 || deltaDirty[0];
    }

    public boolean isLayerDirty(final int layer) {
        return deltaDirty[layer];
    }

    public boolean tryPush() {
        if (depth + 1 >= MAX_DEPTH) {
            return false;
        }
        final int prev = depth * STRIDE;
        depth++;
        final int curr = depth * STRIDE;
        System.arraycopy(total, prev, total, curr, STRIDE);
        setIdentity(delta, curr);
        deltaDirty[depth] = false;
        return true;
    }

    public boolean tryPop() {
        if (depth == 0) {
            return false;
        }
        depth--;
        totalDirty = isNonIdentity(total, depth * STRIDE);
        return true;
    }

    public boolean tryTranslate2d(final float x, final float y, final float z) {
        if (z != 0.0f) {
            return false;
        }
        if (x == 0.0f && y == 0.0f) {
            return true;
        }
        final int base = depth * STRIDE;
        applyTranslate(total, base, x, y);
        applyTranslate(delta, base, x, y);
        deltaDirty[depth] = isNonIdentity(delta, base);
        totalDirty = isNonIdentity(total, base);
        return true;
    }

    public boolean tryScale2d(final float sx, final float sy, final float sz) {
        if (sz != 1.0f) {
            return false;
        }
        if (sx == 1.0f && sy == 1.0f) {
            return true;
        }
        final int base = depth * STRIDE;
        applyScale(total, base, sx, sy);
        applyScale(delta, base, sx, sy);
        deltaDirty[depth] = isNonIdentity(delta, base);
        totalDirty = isNonIdentity(total, base);
        return true;
    }

    public boolean tryRotateZ(final float angleDeg, final float x, final float y, final float z) {
        if (x != 0.0f || y != 0.0f || z == 0.0f) {
            return false;
        }
        if (angleDeg == 0.0f) {
            return true;
        }
        final float effectiveDeg = z > 0.0f ? angleDeg : -angleDeg;
        final double radians = effectiveDeg * (double) DEG_TO_RAD;
        final float cos = (float) Math.cos(radians);
        final float sin = (float) Math.sin(radians);
        final int base = depth * STRIDE;
        applyRotate(total, base, cos, sin);
        applyRotate(delta, base, cos, sin);
        deltaDirty[depth] = isNonIdentity(delta, base);
        totalDirty = isNonIdentity(total, base);
        return true;
    }

    /**
     * 将 xyz 交错顶点缓冲区中指定范围的 xy 坐标按当前栈顶 2D 仿射矩阵原地变换，z 分量保持不变。
     */
    public void transformXyInPlace(final FloatBuffer posBuf, final int firstVertex, final int vertexCount) {
        if (!totalDirty || vertexCount <= 0) {
            return;
        }
        final int base = depth * STRIDE;
        final float m00 = total[base];
        final float m10 = total[base + 1];
        final float m01 = total[base + 2];
        final float m11 = total[base + 3];
        final float tx = total[base + 4];
        final float ty = total[base + 5];
        final int end = firstVertex + vertexCount;
        for (int v = firstVertex; v < end; v++) {
            final int p3 = v * 3;
            final float x = posBuf.get(p3);
            final float y = posBuf.get(p3 + 1);
            posBuf.put(p3, m00 * x + m01 * y + tx);
            posBuf.put(p3 + 1, m10 * x + m11 * y + ty);
        }
    }

    /**
     * 将 Sprite 局部参数（明确像素枢轴 centerX/centerY，不再使用哨兵值）与当前栈顶 2D 仿射矩阵复合为矩形基向量。
     * 四角坐标为 P(s, t) = (ox + s*ux + t*vx, oy + s*uy + t*vy)。
     */
    public void computeSpriteBasis(final float x, final float y, final float width, final float height,
                                   final float centerX, final float centerY, final float angleDeg,
                                   final float[] out) {
        final float pivotX = x + width * 0.5f;
        final float pivotY = y + height * 0.5f;

        final float lx;
        final float ly;
        final float lux;
        final float luy;
        final float lvx;
        final float lvy;

        if (angleDeg == 0.0f) {
            lx = pivotX - centerX;
            ly = pivotY - centerY;
            lux = width;
            luy = 0.0f;
            lvx = 0.0f;
            lvy = height;
        } else {
            final float radians = angleDeg * DEG_TO_RAD;
            final float sin = (float) Math.sin(radians);
            final float cos = (float) Math.cos(radians);
            final float left = -centerX;
            final float bottom = -centerY;
            lx = pivotX + left * cos - bottom * sin;
            ly = pivotY + left * sin + bottom * cos;
            lux = width * cos;
            luy = width * sin;
            lvx = -height * sin;
            lvy = height * cos;
        }

        if (!totalDirty) {
            out[0] = lx;
            out[1] = ly;
            out[2] = lux;
            out[3] = luy;
            out[4] = lvx;
            out[5] = lvy;
            return;
        }

        final int base = depth * STRIDE;
        final float m00 = total[base];
        final float m10 = total[base + 1];
        final float m01 = total[base + 2];
        final float m11 = total[base + 3];
        final float tx = total[base + 4];
        final float ty = total[base + 5];

        out[0] = m00 * lx + m01 * ly + tx;
        out[1] = m10 * lx + m11 * ly + ty;
        out[2] = m00 * lux + m01 * luy;
        out[3] = m10 * lux + m11 * luy;
        out[4] = m00 * lvx + m01 * lvy;
        out[5] = m10 * lvx + m11 * lvy;
    }

    public void writeLayerDelta4x4(final int layer, final FloatBuffer out) {
        final int base = layer * STRIDE;
        out.clear();
        out.put(delta[base]).put(delta[base + 1]).put(0.0f).put(0.0f);
        out.put(delta[base + 2]).put(delta[base + 3]).put(0.0f).put(0.0f);
        out.put(0.0f).put(0.0f).put(1.0f).put(0.0f);
        out.put(delta[base + 4]).put(delta[base + 5]).put(0.0f).put(1.0f);
        out.flip();
    }

    private static void setIdentity(final float[] m, final int base) {
        m[base] = 1.0f;
        m[base + 1] = 0.0f;
        m[base + 2] = 0.0f;
        m[base + 3] = 1.0f;
        m[base + 4] = 0.0f;
        m[base + 5] = 0.0f;
    }

    private static boolean isNonIdentity(final float[] m, final int base) {
        return m[base] != 1.0f
                || m[base + 1] != 0.0f
                || m[base + 2] != 0.0f
                || m[base + 3] != 1.0f
                || m[base + 4] != 0.0f
                || m[base + 5] != 0.0f;
    }

    private static void applyTranslate(final float[] m, final int base, final float x, final float y) {
        m[base + 4] += m[base] * x + m[base + 2] * y;
        m[base + 5] += m[base + 1] * x + m[base + 3] * y;
    }

    private static void applyScale(final float[] m, final int base, final float sx, final float sy) {
        m[base] *= sx;
        m[base + 1] *= sx;
        m[base + 2] *= sy;
        m[base + 3] *= sy;
    }

    private static void applyRotate(final float[] m, final int base, final float cos, final float sin) {
        final float m00 = m[base];
        final float m10 = m[base + 1];
        final float m01 = m[base + 2];
        final float m11 = m[base + 3];
        m[base] = m00 * cos + m01 * sin;
        m[base + 1] = m10 * cos + m11 * sin;
        m[base + 2] = -m00 * sin + m01 * cos;
        m[base + 3] = -m10 * sin + m11 * cos;
    }

}
