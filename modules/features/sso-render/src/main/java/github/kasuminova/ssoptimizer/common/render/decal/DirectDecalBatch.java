package github.kasuminova.ssoptimizer.common.render.decal;

import com.fs.graphics.TextureObject;
import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/** 仅在 Direct 渲染模式（单主线程）下复用的动态贴花批缓冲，避免按 50 格创建碎片 VBO。 */
public final class DirectDecalBatch {
    private static final int INITIAL_QUADS = 256;
    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0);

    private static final DirectDecalBatch INSTANCE = new DirectDecalBatch();

    private ByteBuffer posBytes;
    private ByteBuffer uvBytes;
    private ByteBuffer colorBuf;
    private FloatBuffer posBuf;
    private FloatBuffer uvBuf;
    private int capacityQuads;
    private int quadCount;

    private DirectDecalBatch() {
        allocate(INITIAL_QUADS);
    }

    public static DirectDecalBatch shared() {
        return INSTANCE;
    }

    public void begin() {
        quadCount = 0;
    }

    public boolean isEmpty() {
        return quadCount == 0;
    }

    public void addQuad(
            final float centerX, final float centerY,
            final float width, final float height,
            final float angleDeg,
            final float u, final float v, final float uWidth, final float vHeight,
            final int rgba) {
        ensureCapacity(quadCount + 1);
        final float hw = width * 0.5f;
        final float hh = height * 0.5f;

        final float x0;
        final float y0;
        final float x1;
        final float y1;
        final float x2;
        final float y2;
        final float x3;
        final float y3;
        if (angleDeg == 0.0f) {
            x0 = centerX - hw;
            y0 = centerY - hh;
            x1 = centerX + hw;
            y1 = y0;
            x2 = x1;
            y2 = centerY + hh;
            x3 = x0;
            y3 = y2;
        } else {
            final double rad = angleDeg * DEG_TO_RAD;
            final float sin = (float) Math.sin(rad);
            final float cos = (float) Math.cos(rad);
            final float hwc = hw * cos;
            final float hws = hw * sin;
            final float hhc = hh * cos;
            final float hhs = hh * sin;
            x0 = -hwc + hhs + centerX;
            y0 = -hws - hhc + centerY;
            x1 = hwc + hhs + centerX;
            y1 = hws - hhc + centerY;
            x2 = hwc - hhs + centerX;
            y2 = hws + hhc + centerY;
            x3 = -hwc - hhs + centerX;
            y3 = -hws + hhc + centerY;
        }

        final int pBase = quadCount * 8;
        posBuf.put(pBase, x0);
        posBuf.put(pBase + 1, y0);
        posBuf.put(pBase + 2, x1);
        posBuf.put(pBase + 3, y1);
        posBuf.put(pBase + 4, x2);
        posBuf.put(pBase + 5, y2);
        posBuf.put(pBase + 6, x3);
        posBuf.put(pBase + 7, y3);

        final float u1 = u + uWidth;
        final float v1 = v + vHeight;
        uvBuf.put(pBase, u);
        uvBuf.put(pBase + 1, v);
        uvBuf.put(pBase + 2, u1);
        uvBuf.put(pBase + 3, v);
        uvBuf.put(pBase + 4, u1);
        uvBuf.put(pBase + 5, v1);
        uvBuf.put(pBase + 6, u);
        uvBuf.put(pBase + 7, v1);

        final byte r = (byte) (rgba >>> 24);
        final byte g = (byte) (rgba >>> 16);
        final byte b = (byte) (rgba >>> 8);
        final byte a = (byte) rgba;
        int cBase = quadCount * 16;
        for (int i = 0; i < 4; i++) {
            colorBuf.put(cBase, r);
            colorBuf.put(cBase + 1, g);
            colorBuf.put(cBase + 2, b);
            colorBuf.put(cBase + 3, a);
            cBase += 4;
        }
        quadCount++;
    }

    public void flush(final TextureObject texture, final int blendSrc, final int blendDst) {
        if (quadCount == 0) {
            return;
        }
        final int vertexCount = quadCount * 4;
        posBuf.position(0).limit(vertexCount * 2);
        uvBuf.position(0).limit(vertexCount * 2);
        colorBuf.position(0).limit(vertexCount * 4);

        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(blendSrc, blendDst);
        if (texture != null) {
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            texture.bind();
        } else {
            GL11.glDisable(GL11.GL_TEXTURE_2D);
        }

        GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
        GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
        try {
            GL11.glTexCoordPointer(2, 0, uvBuf);
            GL11.glColorPointer(4, true, 0, colorBuf);
            GL11.glVertexPointer(2, 0, posBuf);
            GL11.glDrawArrays(GL11.GL_QUADS, 0, vertexCount);
        } finally {
            GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);
            GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            GL11.glDisableClientState(GL11.GL_COLOR_ARRAY);
            GL11.glDisable(GL11.GL_BLEND);
            posBuf.clear();
            uvBuf.clear();
            colorBuf.clear();
            quadCount = 0;
        }
    }

    private void ensureCapacity(final int requiredQuads) {
        if (requiredQuads <= capacityQuads) {
            return;
        }
        int next = capacityQuads * 2;
        while (next < requiredQuads) {
            next *= 2;
        }
        final ByteBuffer oldPos = posBytes;
        final ByteBuffer oldUv = uvBytes;
        final ByteBuffer oldCol = colorBuf;
        final int usedQuads = quadCount;
        allocate(next);
        copyUsed(oldPos, usedQuads * 32, posBytes);
        copyUsed(oldUv, usedQuads * 32, uvBytes);
        copyUsed(oldCol, usedQuads * 16, colorBuf);
    }

    private void allocate(final int quads) {
        capacityQuads = quads;
        posBytes = ByteBuffer.allocateDirect(quads * 32).order(ByteOrder.nativeOrder());
        uvBytes = ByteBuffer.allocateDirect(quads * 32).order(ByteOrder.nativeOrder());
        colorBuf = ByteBuffer.allocateDirect(quads * 16).order(ByteOrder.nativeOrder());
        posBuf = posBytes.asFloatBuffer();
        uvBuf = uvBytes.asFloatBuffer();
    }

    private static void copyUsed(final ByteBuffer src, final int bytes, final ByteBuffer dst) {
        if (bytes <= 0) {
            return;
        }
        src.clear().limit(bytes);
        dst.clear();
        dst.put(src);
        dst.clear();
    }
}
