package github.kasuminova.ssoptimizer.common.font.emit;

import github.kasuminova.ssoptimizer.bridge.draw.FontDraw.PackedText;
import github.kasuminova.ssoptimizer.common.font.layout.CachedTextLayout;
import github.kasuminova.ssoptimizer.common.font.layout.GlyphQuad;
import github.kasuminova.ssoptimizer.common.font.layout.TextPass;
import org.lwjgl.opengl.ARBTextureRectangle;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GLContext;

import java.util.List;

public final class DirectTextEmitter {
    private static ContextCapabilities textureUnitContext;
    private static int textureUnitCount;

    private DirectTextEmitter() {
    }

    private static synchronized int textureUnits(final ContextCapabilities context) {
        if (textureUnitContext != context) {
            textureUnitCount = GL11.glGetInteger(GL13.GL_MAX_TEXTURE_UNITS);
            textureUnitContext = context;
        }
        return textureUnitCount;
    }

    public static void emit(final CachedTextLayout layout,
                            final float offsetX,
                            final float offsetY,
                            final int shadowColor,
                            final int strokeColor,
                            final int fillColor,
                            final int blendSource,
                            final int blendDestination) {
        if (layout.isEmpty()) {
            return;
        }
        final int activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_CURRENT_BIT | GL11.GL_TEXTURE_BIT);
        boolean segmentOpen = false;
        try {
            prepareDirectGlState(blendSource, blendDestination);
            final PackedText packed = layout.packed();
            final float[] geometry = packed.geometry();
            final boolean axisAligned = packed.axisAligned();
            final int[] perQuadColors = packed.perQuadColors();
            final int runCount = packed.runCount();

            int texture = -1;
            int currentColor = 0;
            boolean hasColor = false;
            int startQuad = 0;
            for (int r = 0; r < runCount; r++) {
                final int endQuad = packed.runEndQuad(r);
                if (endQuad <= startQuad) {
                    continue;
                }
                final int texId = packed.runTextureId(r);
                if (texId <= 0) {
                    throw new IllegalStateException("Direct font rendering requires an uploaded atlas texture");
                }
                if (!segmentOpen || texture != texId) {
                    if (segmentOpen) {
                        GL11.glEnd();
                        segmentOpen = false;
                    }
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);
                    GL11.glBegin(GL11.GL_QUADS);
                    segmentOpen = true;
                    texture = texId;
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
                } else if (axisAligned) {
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
                startQuad = endQuad;
            }
        } finally {
            if (segmentOpen) {
                GL11.glEnd();
            }
            GL11.glPopAttrib();
            GL13.glActiveTexture(activeTexture);
        }
    }

    public static void emit(final List<TextPass> passes, final int blendSource, final int blendDestination) {
        final int activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_CURRENT_BIT | GL11.GL_TEXTURE_BIT);
        boolean segmentOpen = false;
        try {
            prepareDirectGlState(blendSource, blendDestination);
            int texture = -1;
            for (TextPass pass : passes) {
                for (GlyphQuad quad : pass.quads()) {
                    if (quad.textureId() <= 0) {
                        throw new IllegalStateException("Direct font rendering requires an uploaded atlas texture");
                    }
                    if (!segmentOpen || texture != quad.textureId()) {
                        if (segmentOpen) {
                            GL11.glEnd();
                            segmentOpen = false;
                        }
                        GL11.glBindTexture(GL11.GL_TEXTURE_2D, quad.textureId());
                        GL11.glBegin(GL11.GL_QUADS);
                        segmentOpen = true;
                        texture = quad.textureId();
                    }
                    emitColor(quad.color());
                    GL11.glTexCoord2f(quad.u1(), quad.v1());
                    GL11.glVertex2f(quad.x1(), quad.y1());
                    GL11.glTexCoord2f(quad.u2(), quad.v2());
                    GL11.glVertex2f(quad.x2(), quad.y2());
                    GL11.glTexCoord2f(quad.u3(), quad.v3());
                    GL11.glVertex2f(quad.x3(), quad.y3());
                    GL11.glTexCoord2f(quad.u4(), quad.v4());
                    GL11.glVertex2f(quad.x4(), quad.y4());
                }
            }
        } finally {
            if (segmentOpen) {
                GL11.glEnd();
            }
            GL11.glPopAttrib();
            GL13.glActiveTexture(activeTexture);
        }
    }

    private static void prepareDirectGlState(final int blendSource, final int blendDestination) {
        final ContextCapabilities context = GLContext.getCapabilities();
        final int textureUnits = textureUnits(context);
        for (int unit = 0; unit < textureUnits; unit++) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
            GL11.glDisable(GL11.GL_TEXTURE_1D);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDisable(GL12.GL_TEXTURE_3D);
            GL11.glDisable(GL13.GL_TEXTURE_CUBE_MAP);
            if (context.OpenGL31 || context.GL_ARB_texture_rectangle
                    || context.GL_EXT_texture_rectangle || context.GL_NV_texture_rectangle) {
                GL11.glDisable(ARBTextureRectangle.GL_TEXTURE_RECTANGLE_ARB);
            }
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glDisable(GL11.GL_TEXTURE_GEN_S);
        GL11.glDisable(GL11.GL_TEXTURE_GEN_T);
        GL11.glDisable(GL11.GL_TEXTURE_GEN_R);
        GL11.glDisable(GL11.GL_TEXTURE_GEN_Q);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(blendSource, blendDestination);
        GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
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
