package github.kasuminova.ssoptimizer.common.font.gl;

import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.bridge.opengl.batch.VertexSink;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.RecordingContext;
import github.kasuminova.flare2d.bridge.opengl.state.SimulatedGlState;
import github.kasuminova.ssoptimizer.common.font.gl.FontDraw.GlyphVertices;
import github.kasuminova.ssoptimizer.common.font.gl.FontDraw.PackedText;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

import static org.lwjgl.opengl.GL11.GL_BLEND;
import static org.lwjgl.opengl.GL11.GL_QUADS;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_2D;

final class FontTextDraw {
    static final int VERTEX_BYTES = 20;
    private static final int QUAD_BYTES = VERTEX_BYTES * 4;

    record EncodedExitState(boolean hasQuads, boolean hasLastTexture, int lastTextureId, int lastColor) {
        static final EncodedExitState EMPTY = new EncodedExitState(false, false, 0, 0);
    }

    private final PackedText packed;
    private final float offsetX;
    private final float offsetY;
    private final int shadowColor;
    private final int strokeColor;
    private final int fillColor;
    private final boolean atlas;
    private final int blendSrc;
    private final int blendDst;

    private FontTextDraw(final PackedText packed,
                         final float offsetX,
                         final float offsetY,
                         final int shadowColor,
                         final int strokeColor,
                         final int fillColor,
                         final boolean atlas,
                         final int blendSrc,
                         final int blendDst) {
        this.packed = packed;
        this.offsetX = offsetX;
        this.offsetY = offsetY;
        this.shadowColor = shadowColor;
        this.strokeColor = strokeColor;
        this.fillColor = fillColor;
        this.atlas = atlas;
        this.blendSrc = blendSrc;
        this.blendDst = blendDst;
    }

    static FontTextDraw fromPacked(final PackedText packed,
                                   final float offsetX,
                                   final float offsetY,
                                   final int shadowColor,
                                   final int strokeColor,
                                   final int fillColor,
                                   final boolean atlas,
                                   final int blendSrc,
                                   final int blendDst) {
        return new FontTextDraw(packed, offsetX, offsetY, shadowColor, strokeColor, fillColor, atlas, blendSrc, blendDst);
    }

    static <P> FontTextDraw capture(final List<P> passes,
                                    final Function<? super P, ? extends List<? extends GlyphVertices>> glyphs,
                                    final boolean atlas,
                                    final int blendSrc,
                                    final int blendDst) {
        int totalQuads = 0;
        for (final P pass : passes) {
            totalQuads += glyphs.apply(pass).size();
        }
        if (totalQuads == 0) {
            return null;
        }

        final float[] geometry = new float[totalQuads * PackedText.SHEARED_STRIDE];
        final int[] colors = new int[totalQuads];
        int[] runTextures = new int[4];
        int[] runEnds = new int[4];
        int runCount = 0;
        int currentTex = 0;
        boolean hasRun = false;
        int quadIndex = 0;

        for (final P pass : passes) {
            final List<? extends GlyphVertices> quads = glyphs.apply(pass);
            for (int i = 0, size = quads.size(); i < size; i++) {
                final GlyphVertices q = quads.get(i);
                final int tex = atlas ? q.textureId() : 0;
                if (!hasRun || currentTex != tex) {
                    if (runCount == runTextures.length) {
                        final int nextLen = runTextures.length << 1;
                        runTextures = Arrays.copyOf(runTextures, nextLen);
                        runEnds = Arrays.copyOf(runEnds, nextLen);
                    }
                    runTextures[runCount] = tex;
                    runCount++;
                    currentTex = tex;
                    hasRun = true;
                }
                final int base = quadIndex * PackedText.SHEARED_STRIDE;
                geometry[base] = q.x1();
                geometry[base + 1] = q.y1();
                geometry[base + 2] = q.u1();
                geometry[base + 3] = q.v1();
                geometry[base + 4] = q.x2();
                geometry[base + 5] = q.y2();
                geometry[base + 6] = q.u2();
                geometry[base + 7] = q.v2();
                geometry[base + 8] = q.x3();
                geometry[base + 9] = q.y3();
                geometry[base + 10] = q.u3();
                geometry[base + 11] = q.v3();
                geometry[base + 12] = q.x4();
                geometry[base + 13] = q.y4();
                geometry[base + 14] = q.u4();
                geometry[base + 15] = q.v4();
                colors[quadIndex] = q.color();
                quadIndex++;
                runEnds[runCount - 1] = quadIndex;
            }
        }

        final byte[] roles = new byte[runCount];
        Arrays.fill(roles, PackedText.COLOR_ROLE_PER_QUAD);
        final PackedText packed = new PackedText(
                geometry, false, quadIndex,
                Arrays.copyOf(runTextures, runCount),
                Arrays.copyOf(runEnds, runCount),
                roles, colors);
        return new FontTextDraw(packed, 0f, 0f, 0, 0, 0, atlas, blendSrc, blendDst);
    }

    void updateRecordingState(final RecordingContext ctx) {
        updateRecordingState(ctx, packed, atlas, blendSrc, blendDst);
    }

    static void updateRecordingState(final RecordingContext ctx,
                                     final PackedText packed,
                                     final boolean atlas,
                                     final int blendSrc,
                                     final int blendDst) {
        final SimulatedGlState state = ctx.simulatedState;
        final boolean hasTexture = atlas && !packed.isEmpty();
        final int lastTexture = hasTexture ? packed.lastTextureId : 0;
        if (atlas) {
            state.onEnable(GL_TEXTURE_2D);
            final int runCount = packed.runTextureIds.length;
            if (runCount == 1) {
                state.onBindTexture(GL_TEXTURE_2D, lastTexture);
            } else if (runCount > 1) {
                int bound = Integer.MIN_VALUE;
                for (int i = 0; i < runCount; i++) {
                    final int tex = packed.runTextureIds[i];
                    if (tex != bound) {
                        state.onBindTexture(GL_TEXTURE_2D, tex);
                        bound = tex;
                    }
                }
            }
        }
        state.onBlendFunc(blendSrc, blendDst);
        state.onDisable(GL_BLEND);
        if (BridgeSupport.canTrackStreamShadowState(ctx)) {
            ctx.stateDedup.recordFontTextState(
                    BridgeSupport.currentDedupFrame(ctx), atlas, hasTexture, lastTexture, blendSrc, blendDst);
        } else {
            ctx.stateDedup.invalidate();
        }
    }

    EncodedExitState encodeModern(final RenderPipeline pipeline,
                                  final BlendMode blendMode,
                                  final CommandEncoder encoder) {
        return encodeModern(
                packed, offsetX, offsetY, shadowColor, strokeColor, fillColor, atlas, pipeline, blendMode, encoder);
    }

    static EncodedExitState encodeModern(final PackedText packed,
                                         final float offsetX,
                                         final float offsetY,
                                         final int shadowColor,
                                         final int strokeColor,
                                         final int fillColor,
                                         final boolean atlas,
                                         final RenderPipeline pipeline,
                                         final BlendMode blendMode,
                                         final CommandEncoder encoder) {
        if (packed == null || packed.isEmpty()) {
            return EncodedExitState.EMPTY;
        }
        final int runCount = packed.runEndQuads.length;
        boolean hasQuads = false;
        boolean hasLastTexture = false;
        int lastTextureId = 0;
        int lastColor = 0;

        int runIndex = 0;
        int startQuad = 0;
        while (runIndex < runCount) {
            final int endQuad = packed.runEndQuads[runIndex];
            if (endQuad <= startQuad) {
                runIndex++;
                continue;
            }
            final int firstRun = runIndex;
            final int firstStartQuad = startQuad;
            final int targetTex = atlas ? packed.runTextureIds[firstRun] : CommandEncoder.TEXTURE_INHERIT_LEGACY;

            int groupQuads = 0;
            int curStart = startQuad;
            int scanRun = firstRun;
            while (scanRun < runCount) {
                final int scanEnd = packed.runEndQuads[scanRun];
                if (scanEnd <= curStart) {
                    scanRun++;
                    continue;
                }
                if (atlas && packed.runTextureIds[scanRun] != targetTex) {
                    break;
                }
                groupQuads += scanEnd - curStart;
                lastColor = resolveQuadColor(packed, scanRun, scanEnd - 1, shadowColor, strokeColor, fillColor);
                curStart = scanEnd;
                scanRun++;
            }

            final int lastRunExclusive = scanRun;
            encoder.drawQuads(pipeline, blendMode, targetTex, groupQuads, (dst, dstOffset) ->
                    writeRunRange(packed, firstRun, lastRunExclusive, firstStartQuad,
                            offsetX, offsetY, shadowColor, strokeColor, fillColor, dst, dstOffset));

            hasQuads = true;
            if (atlas) {
                hasLastTexture = true;
                lastTextureId = targetTex;
            }
            startQuad = curStart;
            runIndex = lastRunExclusive;
        }

        if (!hasQuads) {
            return EncodedExitState.EMPTY;
        }
        return new EncodedExitState(true, hasLastTexture, lastTextureId, lastColor);
    }

    private static int resolveQuadColor(final PackedText packed,
                                        final int runIndex,
                                        final int quadIndex,
                                        final int shadowColor,
                                        final int strokeColor,
                                        final int fillColor) {
        final byte role = packed.runColorRoles[runIndex];
        if (role == PackedText.COLOR_ROLE_PER_QUAD) {
            return packed.perQuadColors[quadIndex];
        }
        return resolveRoleColor(role, shadowColor, strokeColor, fillColor);
    }

    private static void writeRunRange(final PackedText packed,
                                      final int firstRun,
                                      final int lastRunExclusive,
                                      final int firstStartQuad,
                                      final float offsetX,
                                      final float offsetY,
                                      final int shadowColor,
                                      final int strokeColor,
                                      final int fillColor,
                                      final ByteBuffer dst,
                                      final int dstOffset) {
        final float[] geometry = packed.geometry;
        final boolean axisAligned = packed.axisAligned;
        final int[] perQuadColors = packed.perQuadColors;
        int pos = dstOffset;
        int startQuad = firstStartQuad;

        for (int r = firstRun; r < lastRunExclusive; r++) {
            final int endQuad = packed.runEndQuads[r];
            if (endQuad <= startQuad) {
                continue;
            }
            final byte role = packed.runColorRoles[r];
            if (role != PackedText.COLOR_ROLE_PER_QUAD) {
                final int argb = resolveRoleColor(role, shadowColor, strokeColor, fillColor);
                final byte cr = (byte) (argb >>> 16);
                final byte cg = (byte) (argb >>> 8);
                final byte cb = (byte) argb;
                final byte ca = (byte) (argb >>> 24);
                if (axisAligned) {
                    for (int q = startQuad; q < endQuad; q++) {
                        pos = writeAxisAlignedQuad(
                                geometry, q * PackedText.AXIS_ALIGNED_STRIDE, offsetX, offsetY,
                                cr, cg, cb, ca, dst, pos);
                    }
                } else {
                    for (int q = startQuad; q < endQuad; q++) {
                        pos = writeShearedQuad(
                                geometry, q * PackedText.SHEARED_STRIDE, offsetX, offsetY,
                                cr, cg, cb, ca, dst, pos);
                    }
                }
            } else if (axisAligned) {
                for (int q = startQuad; q < endQuad; q++) {
                    final int argb = perQuadColors[q];
                    pos = writeAxisAlignedQuad(
                            geometry, q * PackedText.AXIS_ALIGNED_STRIDE, offsetX, offsetY,
                            (byte) (argb >>> 16), (byte) (argb >>> 8), (byte) argb, (byte) (argb >>> 24),
                            dst, pos);
                }
            } else {
                for (int q = startQuad; q < endQuad; q++) {
                    final int argb = perQuadColors[q];
                    pos = writeShearedQuad(
                            geometry, q * PackedText.SHEARED_STRIDE, offsetX, offsetY,
                            (byte) (argb >>> 16), (byte) (argb >>> 8), (byte) argb, (byte) (argb >>> 24),
                            dst, pos);
                }
            }
            startQuad = endQuad;
        }
    }

    private static int writeAxisAlignedQuad(final float[] geometry,
                                            final int base,
                                            final float offsetX,
                                            final float offsetY,
                                            final byte r,
                                            final byte g,
                                            final byte b,
                                            final byte a,
                                            final ByteBuffer dst,
                                            final int offset) {
        final float x0 = geometry[base] + offsetX;
        final float yTop = geometry[base + 1] + offsetY;
        final float x1 = geometry[base + 2] + offsetX;
        final float yBottom = geometry[base + 3] + offsetY;
        final float u0 = geometry[base + 4];
        final float v0 = geometry[base + 5];
        final float u1 = geometry[base + 6];
        final float v1 = geometry[base + 7];
        putVertex(dst, offset, x0, yTop, u0, v1, r, g, b, a);
        putVertex(dst, offset + VERTEX_BYTES, x0, yBottom, u0, v0, r, g, b, a);
        putVertex(dst, offset + VERTEX_BYTES * 2, x1, yBottom, u1, v0, r, g, b, a);
        putVertex(dst, offset + VERTEX_BYTES * 3, x1, yTop, u1, v1, r, g, b, a);
        return offset + QUAD_BYTES;
    }

    private static int writeShearedQuad(final float[] geometry,
                                        final int base,
                                        final float offsetX,
                                        final float offsetY,
                                        final byte r,
                                        final byte g,
                                        final byte b,
                                        final byte a,
                                        final ByteBuffer dst,
                                        final int offset) {
        putVertex(dst, offset,
                geometry[base] + offsetX, geometry[base + 1] + offsetY,
                geometry[base + 2], geometry[base + 3], r, g, b, a);
        putVertex(dst, offset + VERTEX_BYTES,
                geometry[base + 4] + offsetX, geometry[base + 5] + offsetY,
                geometry[base + 6], geometry[base + 7], r, g, b, a);
        putVertex(dst, offset + VERTEX_BYTES * 2,
                geometry[base + 8] + offsetX, geometry[base + 9] + offsetY,
                geometry[base + 10], geometry[base + 11], r, g, b, a);
        putVertex(dst, offset + VERTEX_BYTES * 3,
                geometry[base + 12] + offsetX, geometry[base + 13] + offsetY,
                geometry[base + 14], geometry[base + 15], r, g, b, a);
        return offset + QUAD_BYTES;
    }

    private static void putVertex(final ByteBuffer dst,
                                  final int offset,
                                  final float x,
                                  final float y,
                                  final float u,
                                  final float v,
                                  final byte r,
                                  final byte g,
                                  final byte b,
                                  final byte a) {
        dst.putFloat(offset, x);
        dst.putFloat(offset + 4, y);
        dst.putFloat(offset + 8, u);
        dst.putFloat(offset + 12, v);
        dst.put(offset + 16, r);
        dst.put(offset + 17, g);
        dst.put(offset + 18, b);
        dst.put(offset + 19, a);
    }

    void replay(final VertexSink sink) {
        final int runCount = packed.runEndQuads.length;
        if (runCount == 0 || packed.quadCount == 0) {
            return;
        }
        if (atlas) {
            sink.enable(GL_TEXTURE_2D);
        }
        sink.enable(GL_BLEND);
        sink.blendFunc(blendSrc, blendDst);

        final float[] geometry = packed.geometry;
        final boolean axisAligned = packed.axisAligned;
        final int[] perQuadColors = packed.perQuadColors;
        int boundTexture = Integer.MIN_VALUE;
        boolean batchOpen = false;
        int currentColor = 0;
        boolean hasColor = false;
        int startQuad = 0;

        for (int r = 0; r < runCount; r++) {
            final int endQuad = packed.runEndQuads[r];
            if (endQuad <= startQuad) {
                continue;
            }
            if (atlas) {
                final int texture = packed.runTextureIds[r];
                if (!batchOpen || boundTexture != texture) {
                    if (batchOpen) {
                        sink.end();
                    }
                    sink.bindTexture(texture);
                    sink.begin(GL_QUADS);
                    boundTexture = texture;
                    batchOpen = true;
                }
            } else if (!batchOpen) {
                sink.begin(GL_QUADS);
                batchOpen = true;
            }

            final byte role = packed.runColorRoles[r];
            if (role != PackedText.COLOR_ROLE_PER_QUAD) {
                final int argb = resolveRoleColor(role, shadowColor, strokeColor, fillColor);
                if (axisAligned) {
                    sink.appendTextQuads(
                            geometry,
                            startQuad,
                            endQuad - startQuad,
                            offsetX,
                            offsetY,
                            1.0f,
                            (argb >>> 16) & 0xFF,
                            (argb >>> 8) & 0xFF,
                            argb & 0xFF,
                            (argb >>> 24) & 0xFF
                    );
                    currentColor = argb;
                    hasColor = true;
                } else {
                    if (!hasColor || currentColor != argb) {
                        emitColor(sink, argb);
                        currentColor = argb;
                        hasColor = true;
                    }
                    emitShearedUniformRun(sink, geometry, startQuad, endQuad, offsetX, offsetY);
                }
            } else if (axisAligned) {
                for (int q = startQuad; q < endQuad; q++) {
                    final int argb = perQuadColors[q];
                    if (!hasColor || currentColor != argb) {
                        emitColor(sink, argb);
                        currentColor = argb;
                        hasColor = true;
                    }
                    emitAxisAlignedQuad(sink, geometry, q * PackedText.AXIS_ALIGNED_STRIDE, offsetX, offsetY);
                }
            } else {
                for (int q = startQuad; q < endQuad; q++) {
                    final int argb = perQuadColors[q];
                    if (!hasColor || currentColor != argb) {
                        emitColor(sink, argb);
                        currentColor = argb;
                        hasColor = true;
                    }
                    emitShearedQuad(sink, geometry, q * PackedText.SHEARED_STRIDE, offsetX, offsetY);
                }
            }
            startQuad = endQuad;
        }
        if (batchOpen) {
            sink.end();
        }
        sink.disable(GL_BLEND);
    }

    private static int resolveRoleColor(final byte role,
                                        final int shadowColor,
                                        final int strokeColor,
                                        final int fillColor) {
        return switch (role) {
            case PackedText.COLOR_ROLE_SHADOW -> shadowColor;
            case PackedText.COLOR_ROLE_STROKE -> strokeColor;
            default -> fillColor;
        };
    }

    private static void emitColor(final VertexSink sink, final int argb) {
        sink.color4ub((byte) (argb >>> 16), (byte) (argb >>> 8), (byte) argb, (byte) (argb >>> 24));
    }

    private static void emitAxisAlignedQuad(final VertexSink sink,
                                            final float[] geometry,
                                            final int base,
                                            final float offsetX,
                                            final float offsetY) {
        final float x0 = geometry[base] + offsetX;
        final float yTop = geometry[base + 1] + offsetY;
        final float x1 = geometry[base + 2] + offsetX;
        final float yBottom = geometry[base + 3] + offsetY;
        final float u0 = geometry[base + 4];
        final float v0 = geometry[base + 5];
        final float u1 = geometry[base + 6];
        final float v1 = geometry[base + 7];
        sink.texCoord2f(u0, v1);
        sink.vertex2f(x0, yTop);
        sink.texCoord2f(u0, v0);
        sink.vertex2f(x0, yBottom);
        sink.texCoord2f(u1, v0);
        sink.vertex2f(x1, yBottom);
        sink.texCoord2f(u1, v1);
        sink.vertex2f(x1, yTop);
    }

    private static void emitShearedUniformRun(final VertexSink sink,
                                              final float[] geometry,
                                              final int startQuad,
                                              final int endQuad,
                                              final float offsetX,
                                              final float offsetY) {
        for (int q = startQuad; q < endQuad; q++) {
            emitShearedQuad(sink, geometry, q * PackedText.SHEARED_STRIDE, offsetX, offsetY);
        }
    }

    private static void emitShearedQuad(final VertexSink sink,
                                        final float[] geometry,
                                        final int base,
                                        final float offsetX,
                                        final float offsetY) {
        sink.texCoord2f(geometry[base + 2], geometry[base + 3]);
        sink.vertex2f(geometry[base] + offsetX, geometry[base + 1] + offsetY);
        sink.texCoord2f(geometry[base + 6], geometry[base + 7]);
        sink.vertex2f(geometry[base + 4] + offsetX, geometry[base + 5] + offsetY);
        sink.texCoord2f(geometry[base + 10], geometry[base + 11]);
        sink.vertex2f(geometry[base + 8] + offsetX, geometry[base + 9] + offsetY);
        sink.texCoord2f(geometry[base + 14], geometry[base + 15]);
        sink.vertex2f(geometry[base + 12] + offsetX, geometry[base + 13] + offsetY);
    }
}
