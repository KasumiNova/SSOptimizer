package github.kasuminova.ssoglib.pipeline;

public final class SpriteQuadMath {
    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0);
    private static final float TANGENT_NEG_DEG_TO_RAD = -0.0174533f;

    private SpriteQuadMath() {
    }

    /**
     * 按原版 Sprite.renderAtCenter(x, y) 语义计算四个角的世界坐标，结果写入 out[0..7]：
     * (x0,y0) 左下, (x1,y1) 右下, (x2,y2) 右上, (x3,y3) 左上。
     */
    public static void computeCenteredQuadCorners(float pivotX, float pivotY,
                                                  float width, float height,
                                                  float centerX, float centerY,
                                                  float angleDeg,
                                                  float[] out) {
        boolean hasCenter = centerX != -1.0f && centerY != -1.0f;
        float cx = hasCenter ? centerX : width * 0.5f;
        float cy = hasCenter ? centerY : height * 0.5f;

        float ox;
        float oy;
        float ux;
        float uy;
        float vx;
        float vy;

        if (angleDeg == 0.0f) {
            ox = pivotX - cx;
            oy = pivotY - cy;
            ux = width;
            uy = 0.0f;
            vx = 0.0f;
            vy = height;
        } else {
            float rad = angleDeg * DEG_TO_RAD;
            float sin = (float) Math.sin(rad);
            float cos = (float) Math.cos(rad);
            float left = -cx;
            float bottom = -cy;
            ox = pivotX + left * cos - bottom * sin;
            oy = pivotY + left * sin + bottom * cos;
            ux = width * cos;
            uy = width * sin;
            vx = -height * sin;
            vy = height * cos;
        }

        out[0] = ox;
        out[1] = oy;
        out[2] = ox + ux;
        out[3] = oy + uy;
        out[4] = ox + ux + vx;
        out[5] = oy + uy + vy;
        out[6] = ox + vx;
        out[7] = oy + vy;
    }

    /**
     * 计算与 GraphicsLib 2dtangent.frag 完全一致的 2x2 切线旋转与翻转复合矩阵，写入 out[0..3]：
     * rotX = vc.x * m00 + vc.y * m01, rotY = vc.x * m10 + vc.y * m11。
     */
    public static void computeNormalMatrix2x2(float angleDeg, float flipH, float flipV, float[] out) {
        float rad = angleDeg * TANGENT_NEG_DEG_TO_RAD;
        float cs = (float) Math.cos(rad);
        float sn = (float) Math.sin(rad);
        out[0] = cs * flipH;
        out[1] = -sn * flipV;
        out[2] = sn * flipH;
        out[3] = cs * flipV;
    }

    /**
     * 将 4 个纹理槽位索引打包为 19 位无损整数（可精确存入 IEEE-754 float 尾数）：
     * baseSlot in [0..15]，matSlot/normSlot/surfSlot in [-1..15]（-1 表示该通道无独立贴图）。
     */
    public static int packTextureSlots(int baseSlot, int matSlot, int normSlot, int surfSlot) {
        if (baseSlot < 0 || baseSlot > 15
                || matSlot < -1 || matSlot > 15
                || normSlot < -1 || normSlot > 15
                || surfSlot < -1 || surfSlot > 15) {
            throw new IllegalArgumentException("纹理槽位越界: "
                    + baseSlot + "," + matSlot + "," + normSlot + "," + surfSlot);
        }
        return (baseSlot & 15)
                | (((matSlot + 1) & 31) << 4)
                | (((normSlot + 1) & 31) << 9)
                | (((surfSlot + 1) & 31) << 14);
    }
}
