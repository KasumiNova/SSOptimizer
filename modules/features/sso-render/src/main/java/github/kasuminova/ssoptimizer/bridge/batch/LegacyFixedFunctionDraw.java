package github.kasuminova.ssoptimizer.bridge.batch;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

/**
 * 桥接解释层共用的 OpenGL 1.1 固定管线原语入口，仅在渲染线程执行。
 * 供 Sprite VBO 回退、引擎固定管线回退及显示列表编译路径复用，避免现代绘制器直接依赖 LWJGL。
 */
public final class LegacyFixedFunctionDraw {

    private LegacyFixedFunctionDraw() {
    }

    public static void pushMatrix() {
        GL11.glPushMatrix();
    }

    public static void multMatrix(final FloatBuffer matrix4x4) {
        GL11.glMultMatrix(matrix4x4);
    }

    public static void color4ub(final byte r, final byte g, final byte b, final byte a) {
        GL11.glColor4ub(r, g, b, a);
    }

    public static void blendFunc(final int sfactor, final int dfactor) {
        GL11.glBlendFunc(sfactor, dfactor);
    }

    public static void enableTexturedColorVertexArrays() {
        GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
        GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
    }

    public static void disableTexturedColorVertexArrays() {
        GL11.glDisableClientState(GL11.GL_COLOR_ARRAY);
        GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);
    }

    public static void setInterleavedPos2Uv2Color4Pointers(final int vertexStride, final long baseOffset) {
        GL11.glVertexPointer(2, GL11.GL_FLOAT, vertexStride, baseOffset);
        GL11.glTexCoordPointer(2, GL11.GL_FLOAT, vertexStride, baseOffset + 8L);
        GL11.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, vertexStride, baseOffset + 16L);
    }

    public static void pushAttrib(final int mask) {
        GL11.glPushAttrib(mask);
    }

    public static void popAttrib() {
        GL11.glPopAttrib();
    }

    public static void pushClientAttrib(final int mask) {
        GL11.glPushClientAttrib(mask);
    }

    public static void popClientAttrib() {
        GL11.glPopClientAttrib();
    }

    public static void clientActiveTexture(final int textureUnit) {
        GL13.glClientActiveTexture(textureUnit);
    }

    public static int getClientActiveTexture() {
        return GL11.glGetInteger(GL13.GL_CLIENT_ACTIVE_TEXTURE);
    }

    public static void enable(final int cap) {
        GL11.glEnable(cap);
    }

    public static void bindTexture2d(final int textureId) {
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);
    }

    public static void beginTriangles() {
        GL11.glBegin(GL11.GL_TRIANGLES);
    }

    public static void endPrimitive() {
        GL11.glEnd();
    }

    /** 向当前已打开的 GL_TRIANGLES 立即模式写入按索引排列的 pos2/uv2/color4 顶点。 */
    public static void emitIndexedPos2Uv2Color4(final ByteBuffer vertices,
                                                final ByteBuffer shortIndices,
                                                final int vertexStride,
                                                final int clientTexUnit) {
        for (int i = 0; i < shortIndices.limit(); i += Short.BYTES) {
            final int p = shortIndices.getShort(i) * vertexStride;
            GL11.glColor4ub(vertices.get(p + 16), vertices.get(p + 17), vertices.get(p + 18), vertices.get(p + 19));
            GL13.glMultiTexCoord2f(clientTexUnit, vertices.getFloat(p + 8), vertices.getFloat(p + 12));
            GL11.glVertex2f(vertices.getFloat(p), vertices.getFloat(p + 4));
        }
    }
}
