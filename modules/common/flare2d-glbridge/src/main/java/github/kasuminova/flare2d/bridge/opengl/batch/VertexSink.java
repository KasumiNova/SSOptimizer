package github.kasuminova.flare2d.bridge.opengl.batch;

public interface VertexSink {
    default void startReplay() {
    }

    default void finishReplay() {
    }

    public void begin(int mode);

    public void end();

    public void vertex2f(float x, float y);

    public void vertex3f(float x, float y, float z);

    public void vertex2d(double x, double y);

    public void vertex3d(double x, double y, double z);

    public void texCoord2f(float s, float t);

    public void texCoord2d(double s, double t);

    default void multiTexCoord1f(int target, float s) {
        throw new UnsupportedOperationException("sink 不支持流内多纹理坐标指令 multiTexCoord1f");
    }

    default void multiTexCoord2f(int target, float s, float t) {
        throw new UnsupportedOperationException("sink 不支持流内多纹理坐标指令 multiTexCoord2f");
    }

    public void color4ub(byte red, byte green, byte blue, byte alpha);

    public void color3ub(byte red, byte green, byte blue);

    public void color3f(float red, float green, float blue);

    public void color4f(float red, float green, float blue, float alpha);

    public void color3d(double red, double green, double blue);

    public void normal3f(float nx, float ny, float nz);

    public void enable(int cap);

    public void disable(int cap);

    public void blendFunc(int src, int dst);

    public void bindTexture(int texture);

    /** 默认拒绝矩阵指令，避免不支持该指令的接收方静默丢弃变换。 */
    default void pushMatrix() {
        throw new UnsupportedOperationException("sink 不支持流内矩阵指令 pushMatrix");
    }

    default void popMatrix() {
        throw new UnsupportedOperationException("sink 不支持流内矩阵指令 popMatrix");
    }

    default void loadIdentity() {
        throw new UnsupportedOperationException("sink 不支持流内矩阵指令 loadIdentity");
    }

    default void translatef(float x, float y, float z) {
        throw new UnsupportedOperationException("sink 不支持流内矩阵指令 translatef");
    }

    default void rotatef(float angle, float x, float y, float z) {
        throw new UnsupportedOperationException("sink 不支持流内矩阵指令 rotatef");
    }

    default void scalef(float x, float y, float z) {
        throw new UnsupportedOperationException("sink 不支持流内矩阵指令 scalef");
    }

    default void matrixMode(int mode) {
        throw new UnsupportedOperationException("sink 不支持流内矩阵指令 matrixMode");
    }

    default void spriteQuad(
            float x0, float y0, float x1, float y1,
            float x2, float y2, float x3, float y3,
            float texX, float texY, float texWidth, float texHeight) {
        begin(org.lwjgl.opengl.GL11.GL_QUADS);
        texCoord2f(texX, texY);
        vertex2f(x0, y0);
        texCoord2f(texX, texY + texHeight);
        vertex2f(x1, y1);
        texCoord2f(texX + texWidth, texY + texHeight);
        vertex2f(x2, y2);
        texCoord2f(texX + texWidth, texY);
        vertex2f(x3, y3);
        end();
    }

    default void sprite(
            int flags, int textureId, int rgba, int blendSrc, int blendDest,
            float x, float y, float width, float height,
            float centerX, float centerY, float angle,
            float u, float v, float texWidth, float texHeight) {
        throw new UnsupportedOperationException("sink 不支持流内紧凑 Sprite 指令");
    }

    default void uniform1i(int location, int v0) {
        throw new UnsupportedOperationException("sink 不支持流内 Uniform 指令 uniform1i");
    }

    default void uniform1f(int location, float v0) {
        throw new UnsupportedOperationException("sink 不支持流内 Uniform 指令 uniform1f");
    }

    default void uniform2f(int location, float v0, float v1) {
        throw new UnsupportedOperationException("sink 不支持流内 Uniform 指令 uniform2f");
    }

    default void uniform3f(int location, float v0, float v1, float v2) {
        throw new UnsupportedOperationException("sink 不支持流内 Uniform 指令 uniform3f");
    }

    default void uniform4f(int location, float v0, float v1, float v2, float v3) {
        throw new UnsupportedOperationException("sink 不支持流内 Uniform 指令 uniform4f");
    }

    default void stencilFunc(int func, int ref, int mask) {
        throw new UnsupportedOperationException("sink 不支持流内状态指令 stencilFunc");
    }

    default void stencilOp(int fail, int zfail, int zpass) {
        throw new UnsupportedOperationException("sink 不支持流内状态指令 stencilOp");
    }

    default void colorMask(int maskBits) {
        throw new UnsupportedOperationException("sink 不支持流内状态指令 colorMask");
    }

    default void alphaFunc(int func, float ref) {
        throw new UnsupportedOperationException("sink 不支持流内状态指令 alphaFunc");
    }

    default void lineWidth(float width) {
        throw new UnsupportedOperationException("sink 不支持流内状态指令 lineWidth");
    }

    default void hint(int target, int mode) {
        throw new UnsupportedOperationException("sink 不支持流内状态指令 hint");
    }

    default void appendTextQuads(
            float[] coords8PerQuad, int quadOffset, int quadCount,
            float offsetX, float offsetY, float scale,
            int r, int g, int b, int a) {
        if (quadCount <= 0) {
            return;
        }
        color4ub((byte) r, (byte) g, (byte) b, (byte) a);
        int idx = quadOffset * 8;
        for (int q = 0; q < quadCount; q++) {
            final float xL = offsetX + coords8PerQuad[idx] * scale;
            final float yT = offsetY + coords8PerQuad[idx + 1] * scale;
            final float xR = offsetX + coords8PerQuad[idx + 2] * scale;
            final float yB = offsetY + coords8PerQuad[idx + 3] * scale;
            final float u0 = coords8PerQuad[idx + 4];
            final float v0 = coords8PerQuad[idx + 5];
            final float u1 = coords8PerQuad[idx + 6];
            final float v1 = coords8PerQuad[idx + 7];
            texCoord2f(u0, v1);
            vertex2f(xL, yT);
            texCoord2f(u0, v0);
            vertex2f(xL, yB);
            texCoord2f(u1, v0);
            vertex2f(xR, yB);
            texCoord2f(u1, v1);
            vertex2f(xR, yT);
            idx += 8;
        }
    }
}
