package github.kasuminova.flare2d.bridge.opengl.batch;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.EXTDirectStateAccess;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GLContext;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.Objects;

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

    public static void popMatrix() {
        GL11.glPopMatrix();
    }

    public static void loadIdentity() {
        GL11.glLoadIdentity();
    }

    public static void translatef(final float x, final float y, final float z) {
        GL11.glTranslatef(x, y, z);
    }

    public static void rotatef(final float angle, final float x, final float y, final float z) {
        GL11.glRotatef(angle, x, y, z);
    }

    public static void scalef(final float x, final float y, final float z) {
        GL11.glScalef(x, y, z);
    }

    public static void matrixMode(final int mode) {
        GL11.glMatrixMode(mode);
    }

    public static void multMatrix(final FloatBuffer matrix4x4) {
        GL11.glMultMatrix(matrix4x4);
    }

    public static void color4ub(final byte r, final byte g, final byte b, final byte a) {
        GL11.glColor4ub(r, g, b, a);
    }

    public static void texCoord2f(final float s, final float t) {
        GL11.glTexCoord2f(s, t);
    }

    public static void multiTexCoord1f(final int target, final float s) {
        GL13.glMultiTexCoord1f(target, s);
    }

    public static void multiTexCoord2f(final int target, final float s, final float t) {
        GL13.glMultiTexCoord2f(target, s, t);
    }

    public static void normal3f(final float nx, final float ny, final float nz) {
        GL11.glNormal3f(nx, ny, nz);
    }

    public static void lineWidth(final float width) {
        GL11.glLineWidth(width);
    }

    public static void hint(final int target, final int mode) {
        GL11.glHint(target, mode);
    }

    public static void enableClientState(final int array) {
        GL11.glEnableClientState(array);
    }

    public static void disableClientState(final int array) {
        GL11.glDisableClientState(array);
    }

    public static void setSeparateVboClientPointers(final long posOffset,
                                                    final boolean hasTex, final long texOffset,
                                                    final boolean hasColor, final long colorOffset,
                                                    final boolean hasNorm, final long normOffset) {
        GL11.glVertexPointer(3, GL11.GL_FLOAT, 0, posOffset);
        if (hasTex) {
            GL11.glTexCoordPointer(2, GL11.GL_FLOAT, 0, texOffset);
        }
        if (hasColor) {
            GL11.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, 0, colorOffset);
        }
        if (hasNorm) {
            GL11.glNormalPointer(GL11.GL_FLOAT, 0, normOffset);
        }
    }

    public static void setSeparateMemoryClientPointers(final FloatBuffer posBuf,
                                                       final FloatBuffer texBuf,
                                                       final ByteBuffer colorBuf,
                                                       final @Nullable FloatBuffer normBuf) {
        GL11.glVertexPointer(3, 0, posBuf);
        GL11.glTexCoordPointer(2, 0, texBuf);
        GL11.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, 0, colorBuf);
        if (normBuf != null) {
            // LWJGL2 双参重载 glNormalPointer(int stride, FloatBuffer)：首参是 stride 而非 type（type 硬编码 GL_FLOAT）
            GL11.glNormalPointer(0, normBuf);
        }
    }

    public static void emitImmediateVertices(final int mode, final int first, final int count,
                                             final boolean hasTex, final boolean hasColor, final boolean hasNorm,
                                             final FloatBuffer posBuf, final FloatBuffer texBuf,
                                             final ByteBuffer colorBuf, final @Nullable FloatBuffer normBuf) {
        final int end = first + count;
        final FloatBuffer normals = hasNorm ? Objects.requireNonNull(normBuf) : null;
        GL11.glBegin(mode);
        try {
            for (int v = first; v < end; v++) {
                if (normals != null) {
                    final int nb = v * 3;
                    GL11.glNormal3f(normals.get(nb), normals.get(nb + 1), normals.get(nb + 2));
                }
                if (hasColor) {
                    final int cb = v * 4;
                    GL11.glColor4ub(
                            colorBuf.get(cb),
                            colorBuf.get(cb + 1),
                            colorBuf.get(cb + 2),
                            colorBuf.get(cb + 3));
                }
                if (hasTex) {
                    final int tb = v * 2;
                    GL11.glTexCoord2f(texBuf.get(tb), texBuf.get(tb + 1));
                }
                final int pb = v * 3;
                GL11.glVertex3f(posBuf.get(pb), posBuf.get(pb + 1), posBuf.get(pb + 2));
            }
        } finally {
            GL11.glEnd();
        }
    }

    public static void emitImmediateVerticesWithMultiTex(final int mode, final int first, final int count,
                                                         final boolean hasTex, final boolean hasColor,
                                                         final boolean hasNorm,
                                                         final FloatBuffer posBuf, final FloatBuffer texBuf,
                                                         final ByteBuffer colorBuf, final @Nullable FloatBuffer normBuf,
                                                         final int extraStart, final int extraEnd,
                                                         final int[] extraVertexIdx, final int[] extraTarget,
                                                         final float[] extraS, final float[] extraT,
                                                         final boolean[] extraIs1f) {
        final int end = first + count;
        final FloatBuffer normals = hasNorm ? Objects.requireNonNull(normBuf) : null;
        int ei = extraStart;
        GL11.glBegin(mode);
        try {
            for (int v = first; v < end; v++) {
                while (ei < extraEnd && extraVertexIdx[ei] == v) {
                    if (extraIs1f[ei]) {
                        GL13.glMultiTexCoord1f(extraTarget[ei], extraS[ei]);
                    } else {
                        GL13.glMultiTexCoord2f(extraTarget[ei], extraS[ei], extraT[ei]);
                    }
                    ei++;
                }
                if (normals != null) {
                    final int nb = v * 3;
                    GL11.glNormal3f(normals.get(nb), normals.get(nb + 1), normals.get(nb + 2));
                }
                if (hasColor) {
                    final int cb = v * 4;
                    GL11.glColor4ub(
                            colorBuf.get(cb),
                            colorBuf.get(cb + 1),
                            colorBuf.get(cb + 2),
                            colorBuf.get(cb + 3));
                }
                if (hasTex) {
                    final int tb = v * 2;
                    GL11.glTexCoord2f(texBuf.get(tb), texBuf.get(tb + 1));
                }
                final int pb = v * 3;
                GL11.glVertex3f(posBuf.get(pb), posBuf.get(pb + 1), posBuf.get(pb + 2));
            }
            while (ei < extraEnd) {
                if (extraIs1f[ei]) {
                    GL13.glMultiTexCoord1f(extraTarget[ei], extraS[ei]);
                } else {
                    GL13.glMultiTexCoord2f(extraTarget[ei], extraS[ei], extraT[ei]);
                }
                ei++;
            }
        } finally {
            GL11.glEnd();
        }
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
        BridgeSupport.onExecutedClientActiveTexture(textureUnit);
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

    /**
     * 向当前已打开的 GL_TRIANGLES 立即模式写入按索引排列的 pos2/uv2/color4 顶点。
     */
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

    public static boolean canIsolateClientVertexArrays(final int boundVao) {
        final ContextCapabilities caps = GLContext.getCapabilities();
        if (caps == null || !caps.GL_EXT_direct_state_access) {
            return false;
        }
        return !(caps.OpenGL30 || caps.GL_ARB_vertex_array_object || caps.GL_APPLE_vertex_array_object)
                || boundVao == 0;
    }

    public static void resetClientVertexArraysExt() {
        EXTDirectStateAccess.glClientAttribDefaultEXT(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        GL13.glClientActiveTexture(GL13.GL_TEXTURE0);
        BridgeSupport.onExecutedClientActiveTexture(GL13.GL_TEXTURE0);
    }

    public static void setSeparate2dVboPointers(final long posOffset, final long uvOffset, final long colorOffset) {
        GL11.glVertexPointer(2, GL11.GL_FLOAT, 0, posOffset);
        GL11.glTexCoordPointer(2, GL11.GL_FLOAT, 0, uvOffset);
        GL11.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, 0, colorOffset);
    }

    public static void setSeparate2dMemoryPointers(final ByteBuffer colors,
                                                   final FloatBuffer xy,
                                                   final FloatBuffer uv) {
        GL11.glColorPointer(4, true, 0, colors);
        GL11.glVertexPointer(2, 0, xy);
        GL11.glTexCoordPointer(2, 0, uv);
    }

    public static void setInterleaved2dMemoryPointers(final ByteBuffer vertices, final int stride) {
        vertices.position(0);
        GL11.glVertexPointer(2, GL11.GL_FLOAT, stride, vertices);
        vertices.position(8);
        GL11.glTexCoordPointer(2, GL11.GL_FLOAT, stride, vertices);
        vertices.position(16);
        GL11.glColorPointer(4, true, stride, vertices);
    }

    public static void drawArraysOrCompileDisplayList(final int mode,
                                                      final int count,
                                                      final boolean compilingDisplayList) {
        if (compilingDisplayList) {
            GL11.glBegin(mode);
            try {
                for (int i = 0; i < count; i++) {
                    GL11.glArrayElement(i);
                }
            } finally {
                GL11.glEnd();
            }
        } else {
            GL11.glDrawArrays(mode, 0, count);
        }
    }

    public static void emitImmediateQuads2d(final ByteBuffer colors,
                                            final FloatBuffer positions,
                                            final FloatBuffer uv,
                                            final int count) {
        GL11.glBegin(GL11.GL_QUADS);
        try {
            for (int i = 0; i < count; i++) {
                if ((i & 3) == 0) {
                    final int c = i * 4;
                    GL11.glColor4ub(colors.get(c), colors.get(c + 1), colors.get(c + 2), colors.get(c + 3));
                }
                GL11.glTexCoord2f(uv.get(i * 2), uv.get(i * 2 + 1));
                GL11.glVertex2f(positions.get(i * 2), positions.get(i * 2 + 1));
            }
        } finally {
            GL11.glEnd();
        }
    }

}
