package github.kasuminova.flare2d.bridge.opengl.batch;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import org.lwjgl.opengl.GL12;

/**
 * 仅在渲染线程回放跨批次未闭合、显示列表编译或 aux 原生线程的 immediate 图元段。
 */
public enum ImmediateVertexSink implements VertexSink {

    INSTANCE;

    private static final float DEG_TO_RAD = 0.017453292519943295769f;

    @Override
    public void begin(int mode) {
        org.lwjgl.opengl.GL11.glBegin(mode);
    }

    @Override
    public void end() {
        org.lwjgl.opengl.GL11.glEnd();
    }

    @Override
    public void vertex2f(float x, float y) {
        org.lwjgl.opengl.GL11.glVertex2f(x, y);
    }

    @Override
    public void vertex3f(float x, float y, float z) {
        org.lwjgl.opengl.GL11.glVertex3f(x, y, z);
    }

    @Override
    public void vertex2d(double x, double y) {
        org.lwjgl.opengl.GL11.glVertex2d(x, y);
    }

    @Override
    public void vertex3d(double x, double y, double z) {
        org.lwjgl.opengl.GL11.glVertex3d(x, y, z);
    }

    @Override
    public void texCoord2f(float s, float t) {
        org.lwjgl.opengl.GL11.glTexCoord2f(s, t);
    }

    @Override
    public void texCoord2d(double s, double t) {
        org.lwjgl.opengl.GL11.glTexCoord2d(s, t);
    }

    @Override
    public void multiTexCoord1f(int target, float s) {
        org.lwjgl.opengl.GL13.glMultiTexCoord1f(target, s);
    }

    @Override
    public void multiTexCoord2f(int target, float s, float t) {
        org.lwjgl.opengl.GL13.glMultiTexCoord2f(target, s, t);
    }

    @Override
    public void color4ub(byte red, byte green, byte blue, byte alpha) {
        org.lwjgl.opengl.GL11.glColor4ub(red, green, blue, alpha);
    }

    @Override
    public void color3ub(byte red, byte green, byte blue) {
        org.lwjgl.opengl.GL11.glColor3ub(red, green, blue);
    }

    @Override
    public void color3f(float red, float green, float blue) {
        org.lwjgl.opengl.GL11.glColor3f(red, green, blue);
    }

    @Override
    public void color4f(float red, float green, float blue, float alpha) {
        org.lwjgl.opengl.GL11.glColor4f(red, green, blue, alpha);
    }

    @Override
    public void color3d(double red, double green, double blue) {
        org.lwjgl.opengl.GL11.glColor3d(red, green, blue);
    }

    @Override
    public void normal3f(float nx, float ny, float nz) {
        org.lwjgl.opengl.GL11.glNormal3f(nx, ny, nz);
    }

    @Override
    public void enable(int cap) {
        org.lwjgl.opengl.GL11.glEnable(cap);
        BridgeSupport.onExecutedEnable(cap);
    }

    @Override
    public void disable(int cap) {
        org.lwjgl.opengl.GL11.glDisable(cap);
        BridgeSupport.onExecutedDisable(cap);
    }

    @Override
    public void blendFunc(int src, int dst) {
        org.lwjgl.opengl.GL11.glBlendFunc(src, dst);
        BridgeSupport.onExecutedBlendFunc(src, dst);
    }

    @Override
    public void bindTexture(int texture) {
        org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, texture);
        BridgeSupport.onExecutedBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, texture);
    }

    @Override
    public void pushMatrix() {
        org.lwjgl.opengl.GL11.glPushMatrix();
        BridgeSupport.onExecutedPushMatrix();
    }

    @Override
    public void popMatrix() {
        org.lwjgl.opengl.GL11.glPopMatrix();
        BridgeSupport.onExecutedPopMatrix();
    }

    @Override
    public void loadIdentity() {
        org.lwjgl.opengl.GL11.glLoadIdentity();
        BridgeSupport.onExecutedMatrixLoadIdentity();
    }

    @Override
    public void translatef(float x, float y, float z) {
        org.lwjgl.opengl.GL11.glTranslatef(x, y, z);
        BridgeSupport.onExecutedMatrixModified();
    }

    @Override
    public void rotatef(float angle, float x, float y, float z) {
        org.lwjgl.opengl.GL11.glRotatef(angle, x, y, z);
        BridgeSupport.onExecutedMatrixModified();
    }

    @Override
    public void scalef(float x, float y, float z) {
        org.lwjgl.opengl.GL11.glScalef(x, y, z);
        BridgeSupport.onExecutedMatrixModified();
    }

    @Override
    public void matrixMode(int mode) {
        org.lwjgl.opengl.GL11.glMatrixMode(mode);
        BridgeSupport.onExecutedMatrixMode(mode);
    }

    @Override
    public void uniform1i(int location, int v0) {
        org.lwjgl.opengl.GL20.glUniform1i(location, v0);
    }

    @Override
    public void uniform1f(int location, float v0) {
        org.lwjgl.opengl.GL20.glUniform1f(location, v0);
    }

    @Override
    public void uniform2f(int location, float v0, float v1) {
        org.lwjgl.opengl.GL20.glUniform2f(location, v0, v1);
    }

    @Override
    public void uniform3f(int location, float v0, float v1, float v2) {
        org.lwjgl.opengl.GL20.glUniform3f(location, v0, v1, v2);
    }

    @Override
    public void uniform4f(int location, float v0, float v1, float v2, float v3) {
        org.lwjgl.opengl.GL20.glUniform4f(location, v0, v1, v2, v3);
    }

    @Override
    public void stencilFunc(int func, int ref, int mask) {
        org.lwjgl.opengl.GL11.glStencilFunc(func, ref, mask);
        BridgeSupport.onExecutedStencilFunc(func, ref, mask);
    }

    @Override
    public void stencilOp(int fail, int zfail, int zpass) {
        org.lwjgl.opengl.GL11.glStencilOp(fail, zfail, zpass);
        BridgeSupport.onExecutedStencilOp(fail, zfail, zpass);
    }

    @Override
    public void colorMask(int maskBits) {
        final boolean red = (maskBits & 1) != 0;
        final boolean green = (maskBits & 2) != 0;
        final boolean blue = (maskBits & 4) != 0;
        final boolean alpha = (maskBits & 8) != 0;
        org.lwjgl.opengl.GL11.glColorMask(red, green, blue, alpha);
        BridgeSupport.onExecutedColorMask(red, green, blue, alpha);
    }

    @Override
    public void alphaFunc(int func, float ref) {
        org.lwjgl.opengl.GL11.glAlphaFunc(func, ref);
        BridgeSupport.onExecutedAlphaFunc(func, ref);
    }

    @Override
    public void lineWidth(float width) {
        org.lwjgl.opengl.GL11.glLineWidth(width);
    }

    @Override
    public void hint(int target, int mode) {
        org.lwjgl.opengl.GL11.glHint(target, mode);
    }

    @Override
    public void sprite(int flags, int textureId, int rgba, int blendSrc, int blendDest,
                       float x, float y, float width, float height,
                       float centerX, float centerY, float angle,
                       float u, float v, float texWidth, float texHeight) {
        final boolean bindTexture = (flags & VertexStream.SPRITE_FLAG_BIND_TEXTURE) != 0;
        final boolean clamp = (flags & VertexStream.SPRITE_FLAG_CLAMP) != 0;
        if (bindTexture) {
            org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, textureId);
            BridgeSupport.onExecutedBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, textureId);
        }
        if (clamp) {
            org.lwjgl.opengl.GL11.glTexParameteri(
                    org.lwjgl.opengl.GL11.GL_TEXTURE_2D, org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            org.lwjgl.opengl.GL11.glTexParameteri(
                    org.lwjgl.opengl.GL11.GL_TEXTURE_2D, org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        }
        try {
            org.lwjgl.opengl.GL11.glColor4ub(
                    (byte) (rgba >>> 24), (byte) (rgba >>> 16), (byte) (rgba >>> 8), (byte) rgba);
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
            BridgeSupport.onExecutedEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_BLEND);
            BridgeSupport.onExecutedEnable(org.lwjgl.opengl.GL11.GL_BLEND);
            org.lwjgl.opengl.GL11.glBlendFunc(blendSrc, blendDest);
            BridgeSupport.onExecutedBlendFunc(blendSrc, blendDest);
            emitImmediateQuad(x, y, width, height, centerX, centerY, angle, u, v, texWidth, texHeight);
            org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_BLEND);
            BridgeSupport.onExecutedDisable(org.lwjgl.opengl.GL11.GL_BLEND);
        } finally {
            if (clamp) {
                org.lwjgl.opengl.GL11.glTexParameteri(
                        org.lwjgl.opengl.GL11.GL_TEXTURE_2D, org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_S, org.lwjgl.opengl.GL11.GL_REPEAT);
                org.lwjgl.opengl.GL11.glTexParameteri(
                        org.lwjgl.opengl.GL11.GL_TEXTURE_2D, org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_T, org.lwjgl.opengl.GL11.GL_REPEAT);
            }
        }
    }

    public static void emitImmediateQuad(float x, float y, float width, float height,
                                         float centerX, float centerY, float angle,
                                         float u, float v, float texWidth, float texHeight) {
        final float originX = x + width * 0.5f;
        final float originY = y + height * 0.5f;
        final float u1 = u + texWidth;
        final float v1 = v + texHeight;

        org.lwjgl.opengl.GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
        try {
            if (angle == 0.0f) {
                final float x0 = originX - centerX;
                final float y0 = originY - centerY;
                final float x1 = x0 + width;
                final float y1 = y0 + height;
                org.lwjgl.opengl.GL11.glTexCoord2f(u, v);
                org.lwjgl.opengl.GL11.glVertex2f(x0, y0);
                org.lwjgl.opengl.GL11.glTexCoord2f(u, v1);
                org.lwjgl.opengl.GL11.glVertex2f(x0, y1);
                org.lwjgl.opengl.GL11.glTexCoord2f(u1, v1);
                org.lwjgl.opengl.GL11.glVertex2f(x1, y1);
                org.lwjgl.opengl.GL11.glTexCoord2f(u1, v);
                org.lwjgl.opengl.GL11.glVertex2f(x1, y0);
            } else {
                final float left = -centerX;
                final float right = width - centerX;
                final float bottom = -centerY;
                final float top = height - centerY;
                final float radians = angle * DEG_TO_RAD;
                final float sin = (float) Math.sin(radians);
                final float cos = (float) Math.cos(radians);
                org.lwjgl.opengl.GL11.glTexCoord2f(u, v);
                org.lwjgl.opengl.GL11.glVertex2f(originX + left * cos - bottom * sin, originY + left * sin + bottom * cos);
                org.lwjgl.opengl.GL11.glTexCoord2f(u, v1);
                org.lwjgl.opengl.GL11.glVertex2f(originX + left * cos - top * sin, originY + left * sin + top * cos);
                org.lwjgl.opengl.GL11.glTexCoord2f(u1, v1);
                org.lwjgl.opengl.GL11.glVertex2f(originX + right * cos - top * sin, originY + right * sin + top * cos);
                org.lwjgl.opengl.GL11.glTexCoord2f(u1, v);
                org.lwjgl.opengl.GL11.glVertex2f(originX + right * cos - bottom * sin, originY + right * sin + bottom * cos);
            }
        } finally {
            org.lwjgl.opengl.GL11.glEnd();
        }
    }

}
