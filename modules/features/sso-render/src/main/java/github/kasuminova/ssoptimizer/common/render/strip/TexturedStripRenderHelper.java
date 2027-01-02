package github.kasuminova.ssoptimizer.common.render.strip;

import com.fs.graphics.TextureObject;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.parallel.CommandEncoderPool;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.common.render.warroom.WarroomTaskLineBatch;

import java.awt.Color;
import java.nio.ByteBuffer;

public final class TexturedStripRenderHelper {

    static final int VERTICES_PER_STRIP = 12;
    static final int VERTEX_BYTES       = Standard2DPipelines.POS_UV_COLOR_SLOT_VERTEX_BYTES;
    static final int BYTES_PER_STRIP    = VERTICES_PER_STRIP * VERTEX_BYTES;

    private TexturedStripRenderHelper() {
    }

    public static void renderTexturedStrip(
            final TextureObject texture,
            final float startX, final float startY,
            final float endX, final float endY,
            final float startWidth, final float endWidth,
            final Color color,
            final float startEdgeAlphaScale,
            final float centerAlphaScale,
            final float endEdgeAlphaScale,
            final boolean additive) {
        if (WarroomTaskLineBatch.isCollecting()) {
            WarroomTaskLineBatch.addStrip(texture, startX, startY, endX, endY,
                    startWidth, endWidth, color,
                    startEdgeAlphaScale, centerAlphaScale, endEdgeAlphaScale, additive,
                    TexturedStripRenderHelper::renderStripBatch);
            return;
        }
        final int textureId = resolveTextureId(texture);
        final BlendMode blend = additive ? BlendMode.ADDITIVE : BlendMode.ALPHA;
        final int red = color.getRed();
        final int green = color.getGreen();
        final int blue = color.getBlue();
        final int alpha = color.getAlpha();

        final CommandEncoderPool pool = Standard2DPipelines.encoderPool();
        final CommandEncoder encoder = pool.acquire();
        final CommandSegment segment;
        try {
            encoder.drawArrays(Standard2DPipelines.texturedWorldTriangles(), blend, textureId, VERTICES_PER_STRIP,
                    (dst, dstOffset) -> writeStripTriangles(dst, dstOffset,
                            startX, startY, endX, endY, startWidth, endWidth,
                            red, green, blue, alpha,
                            startEdgeAlphaScale, centerAlphaScale, endEdgeAlphaScale));
            segment = pool.sealToPool(encoder);
        } catch (RuntimeException | Error failure) {
            if (!encoder.isSealed()) {
                pool.releaseUnused(encoder);
            }
            throw failure;
        }
        submitSegment(segment);
    }

    public static void beginStripBatch() {
        WarroomTaskLineBatch.beginCollect();
    }

    public static void endStripBatch() {
        WarroomTaskLineBatch.endCollect(TexturedStripRenderHelper::renderStripBatch);
    }

    public static void renderStripBatch(
            final TextureObject texture,
            final boolean additive,
            final float[] geometry,
            final int[] colors,
            final int stripCount) {
        if (stripCount <= 0) {
            return;
        }
        final int textureId = resolveTextureId(texture);
        final BlendMode blend = additive ? BlendMode.ADDITIVE : BlendMode.ALPHA;
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();
        final int maxStripsPerChunk = Math.max(1, Standard2DPipelines.maxDrawBytes() / BYTES_PER_STRIP);

        final CommandEncoderPool pool = Standard2DPipelines.encoderPool();
        final CommandEncoder encoder = pool.acquire();
        final CommandSegment segment;
        try {
            int startStrip = 0;
            while (startStrip < stripCount) {
                final int chunkStrips = Math.min(stripCount - startStrip, maxStripsPerChunk);
                final int blockStart = startStrip;
                encoder.drawArrays(pipeline, blend, textureId, chunkStrips * VERTICES_PER_STRIP,
                        (dst, dstOffset) -> writeBatchTriangles(dst, dstOffset, geometry, colors, blockStart, chunkStrips));
                startStrip += chunkStrips;
            }
            segment = pool.sealToPool(encoder);
        } catch (RuntimeException | Error failure) {
            if (!encoder.isSealed()) {
                pool.releaseUnused(encoder);
            }
            throw failure;
        }
        submitSegment(segment);
    }

    static void writeBatchTriangles(final ByteBuffer dst, final int dstOffset,
                                    final float[] geometry, final int[] colors,
                                    final int startStrip, final int stripCount) {
        int p = dstOffset;
        final int endStrip = startStrip + stripCount;
        for (int strip = startStrip; strip < endStrip; strip++) {
            final int base = strip * 9;
            final int rgba = colors[strip];
            p = writeStripTriangles(dst, p,
                    geometry[base], geometry[base + 1],
                    geometry[base + 2], geometry[base + 3],
                    geometry[base + 4], geometry[base + 5],
                    (rgba >>> 24) & 0xFF, (rgba >>> 16) & 0xFF, (rgba >>> 8) & 0xFF, rgba & 0xFF,
                    geometry[base + 6], geometry[base + 7], geometry[base + 8]);
        }
    }

    private static int writeStripTriangles(final ByteBuffer dst, final int dstOffset,
                                           final float startX, final float startY,
                                           final float endX, final float endY,
                                           final float startWidth, final float endWidth,
                                           final int red, final int green, final int blue, final int alpha,
                                           final float startEdgeAlphaScale,
                                           final float centerAlphaScale,
                                           final float endEdgeAlphaScale) {
        final float dx = endX - startX;
        final float dy = endY - startY;
        final float length = (float) Math.sqrt(dx * dx + dy * dy);
        final float invLength = length == 0.0f ? 0.0f : 1.0f / length;
        final float normalX = dy * invLength;
        final float normalY = -dx * invLength;

        final float startOffsetX = normalX * startWidth * 0.5f;
        final float startOffsetY = normalY * startWidth * 0.5f;
        final float endOffsetX = normalX * endWidth * 0.5f;
        final float endOffsetY = normalY * endWidth * 0.5f;

        final float cx = (startX + endX) * 0.5f;
        final float cy = (startY + endY) * 0.5f;

        final float p0x = startX - startOffsetX;
        final float p0y = startY - startOffsetY;
        final float p1x = startX + startOffsetX;
        final float p1y = startY + startOffsetY;
        final float p2x = endX + endOffsetX;
        final float p2y = endY + endOffsetY;
        final float p3x = endX - endOffsetX;
        final float p3y = endY - endOffsetY;

        final int centerAbgr = Standard2DPipelines.packAbgr(red, green, blue, scaleAlpha(alpha, centerAlphaScale));
        final int startAbgr = Standard2DPipelines.packAbgr(red, green, blue, scaleAlpha(alpha, startEdgeAlphaScale));
        final int endAbgr = Standard2DPipelines.packAbgr(red, green, blue, scaleAlpha(alpha, endEdgeAlphaScale));

        int p = dstOffset;
        // 三角形 0: center -> p0(start-) -> p1(start+)
        p = putVertex(dst, p, cx, cy, 0.5f, 0.5f, centerAbgr);
        p = putVertex(dst, p, p0x, p0y, 0.0f, 0.0f, startAbgr);
        p = putVertex(dst, p, p1x, p1y, 0.0f, 1.0f, startAbgr);

        // 三角形 1: center -> p1(start+) -> p2(end+)
        p = putVertex(dst, p, cx, cy, 0.5f, 0.5f, centerAbgr);
        p = putVertex(dst, p, p1x, p1y, 0.0f, 1.0f, startAbgr);
        p = putVertex(dst, p, p2x, p2y, 1.0f, 1.0f, endAbgr);

        // 三角形 2: center -> p2(end+) -> p3(end-)
        p = putVertex(dst, p, cx, cy, 0.5f, 0.5f, centerAbgr);
        p = putVertex(dst, p, p2x, p2y, 1.0f, 1.0f, endAbgr);
        p = putVertex(dst, p, p3x, p3y, 1.0f, 0.0f, endAbgr);

        // 三角形 3: center -> p3(end-) -> p0(start-)
        p = putVertex(dst, p, cx, cy, 0.5f, 0.5f, centerAbgr);
        p = putVertex(dst, p, p3x, p3y, 1.0f, 0.0f, endAbgr);
        p = putVertex(dst, p, p0x, p0y, 0.0f, 0.0f, startAbgr);
        return p;
    }

    private static int putVertex(final ByteBuffer dst, final int offset,
                                 final float x, final float y, final float u, final float v, final int abgr) {
        dst.putFloat(offset, x);
        dst.putFloat(offset + 4, y);
        dst.putFloat(offset + 8, u);
        dst.putFloat(offset + 12, v);
        dst.putInt(offset + 16, abgr);
        dst.putFloat(offset + 20, 0.0f);
        return offset + VERTEX_BYTES;
    }

    private static int resolveTextureId(final TextureObject texture) {
        if (texture == null) {
            return 0;
        }
        if (texture.getClass() == TextureObject.class) {
            return texture.getTextureId();
        }
        texture.bind();
        return BridgeSupport.currentRecordingTexture2d();
    }

    private static void submitSegment(final CommandSegment segment) {
        boolean submitted = false;
        try {
            BridgeSupport.submitCommandSegment(segment);
            submitted = true;
        } finally {
            if (!submitted) {
                segment.release();
            }
        }
    }

    private static int scaleAlpha(final int baseAlpha, final float scale) {
        return clampColorComponent((int) (baseAlpha * scale));
    }

    private static int clampColorComponent(final int value) {
        if (value < 0) {
            return 0;
        }
        if (value > 255) {
            return 255;
        }
        return value;
    }

}
