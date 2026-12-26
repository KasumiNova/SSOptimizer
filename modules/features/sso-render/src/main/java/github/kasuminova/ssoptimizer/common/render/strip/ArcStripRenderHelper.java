package github.kasuminova.ssoptimizer.common.render.strip;

import com.fs.graphics.TextureObject;
import github.kasuminova.flare2d.bridge.opengl.mirror.GL11;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.ssoptimizer.common.render.EffectVertices;
import com.fs.starfarer.prototype.Utils;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.awt.Color;

public final class ArcStripRenderHelper {
    static final int MAX_ENTRIES = 1024;
    static final int ADAPTIVE_SEGMENT_THRESHOLD = 4096;
    static final int MAX_ARC_SEGMENTS = 32768;
    static final int MAX_CACHED_SEGMENTS = 4096;

    private static final double MAX_CHORD_ERROR_PX = 0.25;
    private static final float[] EMPTY = new float[0];
    private static final ThreadLocal<Long2ObjectOpenHashMap<float[]>> DIRECTION_CACHE =
            ThreadLocal.withInitial(Long2ObjectOpenHashMap::new);

    private ArcStripRenderHelper() {
    }

    public static void renderArc(
            TextureObject texture,
            float x, float y,
            float startAngle, float endAngle,
            float segmentLength,
            float radius, float width,
            Color color,
            int alphaStart, int alphaEnd,
            float alphaMult,
            boolean additive) {
        float startRad = (float) Math.toRadians(startAngle);
        float endRad = (float) Math.toRadians(endAngle);
        float span = Utils.normalizeAngle(endRad - startRad);
        float count = arcSegmentCount(span, radius, segmentLength);
        float step = span / count;

        GL11.glPushMatrix();
        GL11.glTranslatef(x, y, 0.0F);
        GL11.glRotatef(startAngle, 0.0F, 0.0F, 1.0F);
        if (texture != null) {
            GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
            texture.bind();
        } else {
            GL11.glDisable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
            GL11.glEnable(org.lwjgl.opengl.GL11.GL_LINE_SMOOTH);
            GL11.glHint(org.lwjgl.opengl.GL11.GL_LINE_SMOOTH_HINT, org.lwjgl.opengl.GL11.GL_NICEST);
            GL11.glLineWidth(width);
        }
        GL11.glEnable(org.lwjgl.opengl.GL11.GL_BLEND);
        GL11.glBlendFunc(org.lwjgl.opengl.GL11.GL_SRC_ALPHA,
                additive ? org.lwjgl.opengl.GL11.GL_ONE : org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA);

        int mode = texture != null ? org.lwjgl.opengl.GL11.GL_TRIANGLE_STRIP : lineMode(startAngle, endAngle);
        new Arc(mode, count, step, radius, width, color, null, 1, alphaStart, alphaEnd, alphaMult).draw();

        GL11.glPopMatrix();
        if (texture == null) {
            GL11.glDisable(org.lwjgl.opengl.GL11.GL_LINE_SMOOTH);
        }
    }

    public static void renderLineArc(
            float x, float y,
            float startAngle, float endAngle,
            float segmentLength,
            float radius, float lineWidth,
            Color color, Color dashColor,
            int dashSegments,
            int alphaStart, int alphaEnd,
            float alphaMult,
            boolean additive) {
        float startRad = (float) Math.toRadians(startAngle);
        float endRad = (float) Math.toRadians(endAngle);
        float span = Utils.normalizeAngle(endRad - startRad);
        dashSegments = normalizeDashSegments(dashSegments);
        float count = lineArcSegmentCount(span, radius, segmentLength, dashSegments, dashColor != null);
        float step = span / count;

        GL11.glPushMatrix();
        GL11.glTranslatef(x, y, 0.0F);
        GL11.glRotatef(startAngle, 0.0F, 0.0F, 1.0F);
        GL11.glDisable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
        GL11.glEnable(org.lwjgl.opengl.GL11.GL_LINE_SMOOTH);
        GL11.glHint(org.lwjgl.opengl.GL11.GL_LINE_SMOOTH_HINT, org.lwjgl.opengl.GL11.GL_NICEST);
        GL11.glLineWidth(lineWidth);
        GL11.glEnable(org.lwjgl.opengl.GL11.GL_BLEND);
        GL11.glBlendFunc(org.lwjgl.opengl.GL11.GL_SRC_ALPHA,
                additive ? org.lwjgl.opengl.GL11.GL_ONE : org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA);

        int mode = dashColor == null ? lineMode(startAngle, endAngle) : org.lwjgl.opengl.GL11.GL_LINES;
        new Arc(mode, count, step, radius, lineWidth, color, dashColor, dashSegments,
                alphaStart, alphaEnd, alphaMult).draw();

        GL11.glPopMatrix();
        GL11.glDisable(org.lwjgl.opengl.GL11.GL_LINE_SMOOTH);
    }

    private static int lineMode(float startAngle, float endAngle) {
        return Math.abs(startAngle - endAngle) >= 360.0F
                ? org.lwjgl.opengl.GL11.GL_LINE_LOOP
                : org.lwjgl.opengl.GL11.GL_LINE_STRIP;
    }

    record Arc(int mode, float count, float step, float radius, float width,
               Color color, Color dash, int dashSegments, int alphaStart, int alphaEnd,
               float alphaMult) implements EffectVertices.Mesh {
        void draw() {
            if (GlDispatch.canSubmitOwnedDraw() && color != null && color.getClass() == Color.class
                    && (dash == null || dash.getClass() == Color.class)) {
                EffectVertices.submit(this);
            } else {
                emit(EffectVertices.RECORDED);
            }
        }

        @Override
        public void emit(EffectVertices out) {
            if (!Float.isFinite(count) || count <= 0.0F || !Float.isFinite(step)) {
                return;
            }
            float[] directions = directions(step, count);
            float mid = radius - width / 2.0F;
            float inner = radius - width;
            Color current = dash;
            float dashLength = dash == null ? 0.0F : (int) (count / Math.min(dashSegments, (int) count));
            out.begin(mode);
            try {
                for (int i = 0; i < (int) count + 1; i++) {
                    float pos = 1.0F - 2.0F * Math.min(i / count, (count - i) / count);
                    int alpha = (int) (((int) ((alphaEnd - alphaStart) * pos) + alphaStart) * alphaMult);
                    float c = directions[i * 2];
                    float s = directions[i * 2 + 1];
                    if (dash == null) {
                        setColor(out, color, alpha);
                        if (mode == org.lwjgl.opengl.GL11.GL_TRIANGLE_STRIP) {
                            out.uv(0.0F, 0.0F);
                            out.vertex(c * radius, s * radius);
                            out.uv(0.0F, 1.0F);
                            out.vertex(c * inner, s * inner);
                        } else {
                            out.vertex(c * mid, s * mid);
                        }
                    } else {
                        if (i == 0) dashVertex(out, current, alpha, c * mid, s * mid);
                        dashVertex(out, current, alpha, c * mid, s * mid);
                        if (i % dashLength == 0.0F) current = current == dash ? color : dash;
                        if (i != (int) count) dashVertex(out, current, alpha, c * mid, s * mid);
                    }
                }
            } finally {
                out.end();
            }
        }

        private static void dashVertex(EffectVertices out, Color color, int alpha, float x, float y) {
            byte r = (byte) color.getRed(), g = (byte) color.getGreen(), b = (byte) color.getBlue();
            out.color(r, g, b, (byte) (color.getAlpha() * (alpha / 255.0F)));
            out.vertex(x, y);
        }

        private static void setColor(EffectVertices out, Color color, int alpha) {
            out.color((byte) color.getRed(), (byte) color.getGreen(), (byte) color.getBlue(), (byte) alpha);
        }
    }

    static float arcSegmentCount(float span, float radius, float segmentLength) {
        if (!Float.isFinite(span) || !Float.isFinite(radius)
                || !Float.isFinite(segmentLength)
                || span <= 0.0F || radius <= 0.0F || segmentLength <= 0.0F) {
            return -1.0F;
        }
        double raw = Math.ceil((double) span * (double) radius / (double) segmentLength);
        if (raw <= ADAPTIVE_SEGMENT_THRESHOLD) {
            float count = (float) Math.ceil(span * radius / segmentLength);
            if ((int) count % 4 != 0) {
                count = (int) count / 4 * 4 + 4;
            }
            return count;
        }
        return adaptiveSegmentCount(span, radius, raw, 4);
    }

    static float lineArcSegmentCount(
            float span, float radius, float segmentLength, int dashSegments, boolean dashed) {
        if (!Float.isFinite(span) || !Float.isFinite(radius)
                || !Float.isFinite(segmentLength)
                || span <= 0.0F || radius <= 0.0F || segmentLength <= 0.0F) {
            return -1.0F;
        }
        int align = dashed ? normalizeDashSegments(dashSegments) : 4;
        double raw = Math.ceil((double) span * (double) radius / (double) segmentLength);
        if (raw <= ADAPTIVE_SEGMENT_THRESHOLD) {
            float count = (float) Math.ceil(span * radius / segmentLength);
            if ((int) count % align != 0) {
                count = (int) count / align * align + align;
            }
            return count;
        }
        return adaptiveSegmentCount(span, radius, raw, align);
    }

    private static float adaptiveSegmentCount(float span, float radius, double raw, int align) {
        double sagittaLimit = Math.ceil(
                (double) span * Math.sqrt((double) radius / (8.0 * MAX_CHORD_ERROR_PX)));
        int target = (int) Math.min(raw, Math.min(
                (double) MAX_ARC_SEGMENTS,
                Math.max((double) ADAPTIVE_SEGMENT_THRESHOLD, sagittaLimit)));
        return (float) alignToCap(target, align);
    }

    private static int alignToCap(int target, int align) {
        if (align <= 1 || target % align == 0) {
            return Math.min(target, MAX_ARC_SEGMENTS);
        }
        int up = (target / align + 1) * align;
        if (up > 0 && up <= MAX_ARC_SEGMENTS) {
            return up;
        }
        if (align <= MAX_ARC_SEGMENTS) {
            return Math.max(align, (MAX_ARC_SEGMENTS / align) * align);
        }
        return MAX_ARC_SEGMENTS;
    }

    static int normalizeDashSegments(int dashSegments) {
        return dashSegments <= 0 ? 1 : dashSegments;
    }

    static float[] directions(float step, float count) {
        if (!Float.isFinite(step) || !Float.isFinite(count) || count < 0.0F) {
            return EMPTY;
        }
        int n = (int) count;
        if (n > MAX_CACHED_SEGMENTS) {
            return computeDirections(step, n);
        }
        long key = (long) Float.floatToRawIntBits(step) << 32 | n & 0xFFFFFFFFL;
        var cache = DIRECTION_CACHE.get();
        float[] entry = cache.get(key);
        if (entry != null) {
            return entry;
        }
        entry = computeDirections(step, n);
        if (cache.size() < MAX_ENTRIES) {
            cache.put(key, entry);
        }
        return entry;
    }

    private static float[] computeDirections(float step, int n) {
        float[] entry = new float[(n + 1) * 2];
        for (int i = 0; i <= n; i++) {
            float angle = step * i;
            entry[i * 2] = (float) Math.cos(angle);
            entry[i * 2 + 1] = (float) Math.sin(angle);
        }
        return entry;
    }

    static int cacheSize() {
        return DIRECTION_CACHE.get().size();
    }

    static void clearCache() {
        DIRECTION_CACHE.remove();
    }

}
