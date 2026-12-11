package github.kasuminova.ssoptimizer.bridge.batch;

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
}
