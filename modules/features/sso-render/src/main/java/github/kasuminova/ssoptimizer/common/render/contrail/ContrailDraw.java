package github.kasuminova.ssoptimizer.common.render.contrail;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.RecordingContext;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.parallel.CommandEncoderPool;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendEquation;
import github.kasuminova.flare2d.state.BlendFactor;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;

public abstract class ContrailDraw {

    private static final Logger LOGGER           = Logger.getLogger(ContrailDraw.class);
    protected static final int  VERTEX_BYTES     = Standard2DPipelines.POS_UV_COLOR_VERTEX_BYTES;
    private static final int    TRI_VERTEX_BYTES = Standard2DPipelines.POS_UV_COLOR_SLOT_VERTEX_BYTES;
    private static final int    TRI_BYTES        = TRI_VERTEX_BYTES * 3;
    protected static final int  STRIP_LIMIT      = 262_144;

    private int lastExpandedRgba;

    protected @Nullable CurrentColor currentColor;

    record EncodedSegment(CommandSegment segment, int lastRgba) {
    }

    public static final class CurrentColor {

        private byte r;
        private byte g;
        private byte b;
        private byte a;

        void setRgba(final int rgba) {
            this.r = (byte) (rgba >>> 24);
            this.g = (byte) (rgba >>> 16);
            this.b = (byte) (rgba >>> 8);
            this.a = (byte) rgba;
        }

        public void restore(final boolean queued) {
            if (queued) {
                BridgeSupport.recordColor4ub(r, g, b, a);
            } else {
                BridgeSupport.syncLegacyTrailingVertexState(r, g, b, a, false, 0.0f, 0.0f);
            }
        }

    }

    protected abstract ByteBuffer expand();

    protected abstract int vertexCount();

    protected abstract int expandInto(ByteBuffer dst, int byteOffset);

    protected abstract void releaseParameters();

    static boolean canBeginRecording() {
        if (BridgeSupport.isRecordingCompilingDisplayList() || BridgeSupport.isCompilingDisplayList()) {
            return false;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        return !ctx.auxNative && !ctx.vertexStream.hasOpenSegment();
    }

    static BlendMode resolveBucketBlendMode(final BlendMode baseBlend, final boolean glow) {
        final int eqRgb = baseBlend.equationRgb();
        final int eqAlpha = baseBlend.equationAlpha();
        if (eqRgb == BlendMode.INHERIT_EQUATION) {
            return glow ? BlendMode.ADDITIVE_INHERIT_EQUATION : BlendMode.ALPHA_INHERIT_EQUATION;
        }
        if (eqRgb == eqAlpha) {
            if (eqRgb == BlendEquation.ADD.glEquation()) {
                return glow ? BlendMode.ADDITIVE : BlendMode.ALPHA;
            }
            if (eqRgb == BlendEquation.REVERSE_SUBTRACT.glEquation()) {
                return glow ? BlendMode.REVERSE_SUBTRACT_ADDITIVE : BlendMode.REVERSE_SUBTRACT_ALPHA;
            }
        }
        final int src = BlendFactor.SRC_ALPHA.glFactor();
        final int dst = (glow ? BlendFactor.ONE : BlendFactor.ONE_MINUS_SRC_ALPHA).glFactor();
        return new BlendMode(true, src, dst, src, dst, eqRgb, eqAlpha);
    }

    /**
     * 线程安全：供 Stride 工作线程在 FrozenFramePlan 中并行展开尾迹顶点到 CommandEncoder。
     */
    static EncodedSegment encodeBatchToSegment(final ContrailDraw batch, final BlendMode blend) {
        try {
            final CommandSegment segment = batch.encodeToSegment(blend, CommandEncoder.TEXTURE_INHERIT_LEGACY);
            return new EncodedSegment(segment, batch.lastExpandedRgba);
        } finally {
            batch.discard();
        }
    }

    protected final void submitRecorded() {
        try {
            if (vertexCount() < 3) {
                return;
            }
            final BlendMode blend = BridgeSupport.resolveRecordingBlendMode(true);
            if (blend == null) {
                LOGGER.warn("[SSOptimizer] 尾迹合批录制状态不兼容，跳过本次批次提交");
                return;
            }
            final int boundTex = BridgeSupport.currentRecordingTexture2d();
            final int textureId = boundTex > 0 ? boundTex : CommandEncoder.TEXTURE_INHERIT_LEGACY;
            final CurrentColor targetColor = this.currentColor;
            final CommandSegment segment = encodeToSegment(blend, textureId);
            boolean submitted = false;
            try {
                BridgeSupport.submitCommandSegment(segment);
                submitted = true;
            } finally {
                if (!submitted) {
                    segment.release();
                }
            }
            if (targetColor != null) {
                targetColor.setRgba(lastExpandedRgba);
            }
        } finally {
            discard();
        }
    }

    public final void discard() {
        currentColor = null;
        lastExpandedRgba = 0;
        releaseParameters();
    }

    private CommandSegment encodeToSegment(final BlendMode blend, final int textureId) {
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();
        final CommandEncoderPool pool = Standard2DPipelines.largeEncoderPool();
        final int count = vertexCount();
        final int maxDrawBytes = Math.max(TRI_BYTES, Standard2DPipelines.maxDrawBytes() - TRI_VERTEX_BYTES);
        final int maxTrisPerChunk = Math.max(1, maxDrawBytes / TRI_BYTES);
        final CommandEncoder encoder = pool.acquire();
        try {
            if (count >= 3) {
                final ByteBuffer strip = expand();
                if (strip.limit() >= 4) {
                    final int tailColorOffset = strip.limit() - 4;
                    lastExpandedRgba = ((strip.get(tailColorOffset) & 0xFF) << 24)
                            | ((strip.get(tailColorOffset + 1) & 0xFF) << 16)
                            | ((strip.get(tailColorOffset + 2) & 0xFF) << 8)
                            | (strip.get(tailColorOffset + 3) & 0xFF);
                }
                encodeStripAsTriangles(encoder, pipeline, blend, textureId, strip, count, maxTrisPerChunk);
            }
            return pool.sealToPool(encoder);
        } catch (RuntimeException | Error failure) {
            if (!encoder.isSealed()) {
                pool.releaseUnused(encoder);
            }
            throw failure;
        }
    }

    private static void encodeStripAsTriangles(final CommandEncoder encoder,
                                               final RenderPipeline pipeline,
                                               final BlendMode blend,
                                               final int textureId,
                                               final ByteBuffer strip,
                                               final int stripVertexCount,
                                               final int maxTrisPerChunk) {
        final int totalStripTris = stripVertexCount - 2;
        int i = 0;
        while (i < totalStripTris) {
            final int segStart = i;
            int validTris = 0;
            while (i < totalStripTris && validTris < maxTrisPerChunk) {
                if (!isDegenerateStripTriangle(strip, i)) {
                    validTris++;
                }
                i++;
            }
            if (validTris == 0) {
                break;
            }
            final int segEnd = i;
            encoder.drawArrays(pipeline, blend, textureId, validTris * 3,
                    (dst, dstOffset) -> writeStripTriangles(strip, segStart, segEnd, dst, dstOffset));
        }
    }

    static boolean isDegenerateStripTriangle(final ByteBuffer strip, final int stripTriIndex) {
        final int o0 = stripTriIndex * VERTEX_BYTES;
        final int o1 = o0 + VERTEX_BYTES;
        final int o2 = o1 + VERTEX_BYTES;
        final float x0 = strip.getFloat(o0);
        final float y0 = strip.getFloat(o0 + 4);
        final float x1 = strip.getFloat(o1);
        final float y1 = strip.getFloat(o1 + 4);
        final float x2 = strip.getFloat(o2);
        final float y2 = strip.getFloat(o2 + 4);
        return (x0 == x1 && y0 == y1)
                || (x1 == x2 && y1 == y2)
                || (x0 == x2 && y0 == y2);
    }

    static int writeStripTriangles(final ByteBuffer strip,
                                   final int startStripTri,
                                   final int endStripTri,
                                   final ByteBuffer dst,
                                   final int dstOffset) {
        int p = dstOffset;
        int writtenTris = 0;
        for (int i = startStripTri; i < endStripTri; i++) {
            final int o0 = i * VERTEX_BYTES;
            final int o1 = o0 + VERTEX_BYTES;
            final int o2 = o1 + VERTEX_BYTES;
            final float x0 = strip.getFloat(o0);
            final float y0 = strip.getFloat(o0 + 4);
            final float x1 = strip.getFloat(o1);
            final float y1 = strip.getFloat(o1 + 4);
            final float x2 = strip.getFloat(o2);
            final float y2 = strip.getFloat(o2 + 4);
            if ((x0 == x1 && y0 == y1)
                    || (x1 == x2 && y1 == y2)
                    || (x0 == x2 && y0 == y2)) {
                continue;
            }
            if ((i & 1) == 0) {
                putExpandedVertex(dst, p, x0, y0, strip, o0);
                putExpandedVertex(dst, p + TRI_VERTEX_BYTES, x1, y1, strip, o1);
            } else {
                putExpandedVertex(dst, p, x1, y1, strip, o1);
                putExpandedVertex(dst, p + TRI_VERTEX_BYTES, x0, y0, strip, o0);
            }
            putExpandedVertex(dst, p + TRI_VERTEX_BYTES * 2, x2, y2, strip, o2);
            p += TRI_BYTES;
            writtenTris++;
        }
        return writtenTris;
    }

    private static void putExpandedVertex(final ByteBuffer dst,
                                          final int dstOffset,
                                          final float x,
                                          final float y,
                                          final ByteBuffer src,
                                          final int srcOffset) {
        dst.putFloat(dstOffset, x);
        dst.putFloat(dstOffset + 4, y);
        dst.putFloat(dstOffset + 8, src.getFloat(srcOffset + 8));
        dst.putFloat(dstOffset + 12, src.getFloat(srcOffset + 12));
        dst.putInt(dstOffset + 16, src.getInt(srcOffset + 16));
        dst.putFloat(dstOffset + 20, 0.0F);
    }

}
