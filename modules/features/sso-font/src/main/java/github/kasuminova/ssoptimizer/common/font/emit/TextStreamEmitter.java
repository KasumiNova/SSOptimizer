package github.kasuminova.ssoptimizer.common.font.emit;

import com.fs.graphics.TextureObject;
import github.kasuminova.flare2d.bridge.opengl.mirror.GL11;
import github.kasuminova.ssoptimizer.common.font.gl.FontDraw;
import github.kasuminova.ssoptimizer.common.font.gl.FontDraw.PackedText;
import github.kasuminova.ssoptimizer.common.font.layout.CachedTextLayout;
import org.jspecify.annotations.Nullable;

public final class TextStreamEmitter {

    private static final int GL_TEXTURE_2D = 3553;
    private static final int GL_BLEND      = 3042;
    private static final int GL_QUADS      = 7;

    private TextStreamEmitter() {
    }

    public static void emit(final CachedTextLayout layout,
                            final float offsetX,
                            final float offsetY,
                            final int shadowColor,
                            final int strokeColor,
                            final int fillColor,
                            final @Nullable TextureObject texture,
                            final int blendSrc,
                            final int blendDst) {
        if (texture == null) {
            throw new IllegalStateException("字体纹理缺失（原版此处同样 NPE）：loadFontTexture 未执行");
        }
        if (layout.isEmpty()) {
            return;
        }
        GL11.streamEnable(GL_TEXTURE_2D);
        texture.bind();
        final PackedText packed = layout.packed();
        if (!FontDraw.trySubmit(packed, offsetX, offsetY, shadowColor, strokeColor, fillColor,
                false, blendSrc, blendDst)) {
            recordPacked(packed, offsetX, offsetY, shadowColor, strokeColor, fillColor, false, blendSrc, blendDst);
        }
    }

    public static void emit(final CachedTextLayout layout,
                            final float offsetX,
                            final float offsetY,
                            final int shadowColor,
                            final int strokeColor,
                            final int fillColor,
                            final int blendSrc,
                            final int blendDst) {
        if (layout.isEmpty()) {
            return;
        }
        final PackedText packed = layout.packed();
        if (!FontDraw.trySubmit(packed, offsetX, offsetY, shadowColor, strokeColor, fillColor,
                true, blendSrc, blendDst)) {
            GL11.streamEnable(GL_TEXTURE_2D);
            recordPacked(packed, offsetX, offsetY, shadowColor, strokeColor, fillColor, true, blendSrc, blendDst);
        }
    }

    private static void recordPacked(final PackedText packed,
                                     final float offsetX,
                                     final float offsetY,
                                     final int shadowColor,
                                     final int strokeColor,
                                     final int fillColor,
                                     final boolean atlas,
                                     final int blendSrc,
                                     final int blendDst) {
        GL11.streamEnable(GL_BLEND);
        GL11.streamBlendFunc(blendSrc, blendDst);

        final float[] geometry = packed.geometry();
        final boolean axisAligned = packed.axisAligned();
        final int[] perQuadColors = packed.perQuadColors();
        final int runCount = packed.runCount();

        int boundTexture = Integer.MIN_VALUE;
        boolean batchOpen = false;
        int currentColor = 0;
        boolean hasColor = false;
        int startQuad = 0;

        for (int r = 0; r < runCount; r++) {
            final int endQuad = packed.runEndQuad(r);
            if (endQuad <= startQuad) {
                continue;
            }
            if (atlas) {
                final int texture = packed.runTextureId(r);
                if (!batchOpen || boundTexture != texture) {
                    if (batchOpen) {
                        GL11.glEnd();
                    }
                    GL11.streamBindTexture(texture);
                    GL11.glBegin(GL_QUADS);
                    boundTexture = texture;
                    batchOpen = true;
                }
            } else if (!batchOpen) {
                GL11.glBegin(GL_QUADS);
                batchOpen = true;
            }

            final byte role = packed.runColorRole(r);
            if (role != PackedText.COLOR_ROLE_PER_QUAD) {
                final int argb = switch (role) {
                    case PackedText.COLOR_ROLE_SHADOW -> shadowColor;
                    case PackedText.COLOR_ROLE_STROKE -> strokeColor;
                    default -> fillColor;
                };
                if (!hasColor || currentColor != argb) {
                    emitColor(argb);
                    currentColor = argb;
                    hasColor = true;
                }
                if (axisAligned) {
                    for (int q = startQuad; q < endQuad; q++) {
                        emitAxisAlignedQuad(geometry, q * PackedText.AXIS_ALIGNED_STRIDE, offsetX, offsetY);
                    }
                } else {
                    for (int q = startQuad; q < endQuad; q++) {
                        emitShearedQuad(geometry, q * PackedText.SHEARED_STRIDE, offsetX, offsetY);
                    }
                }
            } else {
                if (perQuadColors == null) {
                    throw new IllegalStateException("PackedText 包含逐字颜色段但缺少 perQuadColors");
                }
                if (axisAligned) {
                    for (int q = startQuad; q < endQuad; q++) {
                        final int argb = perQuadColors[q];
                        if (!hasColor || currentColor != argb) {
                            emitColor(argb);
                            currentColor = argb;
                            hasColor = true;
                        }
                        emitAxisAlignedQuad(geometry, q * PackedText.AXIS_ALIGNED_STRIDE, offsetX, offsetY);
                    }
                } else {
                    for (int q = startQuad; q < endQuad; q++) {
                        final int argb = perQuadColors[q];
                        if (!hasColor || currentColor != argb) {
                            emitColor(argb);
                            currentColor = argb;
                            hasColor = true;
                        }
                        emitShearedQuad(geometry, q * PackedText.SHEARED_STRIDE, offsetX, offsetY);
                    }
                }
            }
            startQuad = endQuad;
        }
        if (batchOpen) {
            GL11.glEnd();
        }
        GL11.streamDisable(GL_BLEND);
    }

    private static void emitColor(final int argb) {
        GL11.glColor4ub((byte) (argb >>> 16), (byte) (argb >>> 8), (byte) argb, (byte) (argb >>> 24));
    }

    private static void emitAxisAlignedQuad(final float[] geometry, final int base,
                                            final float offsetX, final float offsetY) {
        final float x0 = geometry[base] + offsetX;
        final float yTop = geometry[base + 1] + offsetY;
        final float x1 = geometry[base + 2] + offsetX;
        final float yBottom = geometry[base + 3] + offsetY;
        final float u0 = geometry[base + 4];
        final float v0 = geometry[base + 5];
        final float u1 = geometry[base + 6];
        final float v1 = geometry[base + 7];
        GL11.glTexCoord2f(u0, v1);
        GL11.glVertex2f(x0, yTop);
        GL11.glTexCoord2f(u0, v0);
        GL11.glVertex2f(x0, yBottom);
        GL11.glTexCoord2f(u1, v0);
        GL11.glVertex2f(x1, yBottom);
        GL11.glTexCoord2f(u1, v1);
        GL11.glVertex2f(x1, yTop);
    }

    private static void emitShearedQuad(final float[] geometry, final int base,
                                        final float offsetX, final float offsetY) {
        GL11.glTexCoord2f(geometry[base + 2], geometry[base + 3]);
        GL11.glVertex2f(geometry[base] + offsetX, geometry[base + 1] + offsetY);
        GL11.glTexCoord2f(geometry[base + 6], geometry[base + 7]);
        GL11.glVertex2f(geometry[base + 4] + offsetX, geometry[base + 5] + offsetY);
        GL11.glTexCoord2f(geometry[base + 10], geometry[base + 11]);
        GL11.glVertex2f(geometry[base + 8] + offsetX, geometry[base + 9] + offsetY);
        GL11.glTexCoord2f(geometry[base + 14], geometry[base + 15]);
        GL11.glVertex2f(geometry[base + 12] + offsetX, geometry[base + 13] + offsetY);
    }

}
