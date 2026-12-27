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

import java.nio.ByteBuffer;

public abstract class ContrailDraw {
    private static final Logger LOGGER = Logger.getLogger(ContrailDraw.class);
    protected static final int VERTEX_BYTES = Standard2DPipelines.POS_UV_COLOR_VERTEX_BYTES;
    protected static final int STRIP_LIMIT = 262_144;

    private int lastExpandedRgba;
    protected CurrentColor currentColor;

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

    /** 线程安全：供 Stride 工作线程在 FrozenFramePlan 中并行展开尾迹顶点到 CommandEncoder。 */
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

    private void writeVerticesIntoPage(final ByteBuffer dst, final int byteOffset) {
        lastExpandedRgba = expandInto(dst, byteOffset);
    }

    private CommandSegment encodeToSegment(final BlendMode blend, final int textureId) {
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangleStrip();
        final CommandEncoderPool pool = Standard2DPipelines.largeEncoderPool();
        final int count = vertexCount();
        final int maxDrawBytes = Math.max(VERTEX_BYTES * 4, Standard2DPipelines.maxDrawBytes() - VERTEX_BYTES);
        final int maxChunkVertices = Math.max(4, (maxDrawBytes / VERTEX_BYTES) & ~1);
        final CommandEncoder encoder = pool.acquire();
        try {
            if (count <= maxChunkVertices) {
                encoder.drawArrays(pipeline, blend, textureId, count, this::writeVerticesIntoPage);
            } else {
                encodeChunkedStrip(encoder, pipeline, blend, textureId, count, maxChunkVertices);
            }
            return pool.sealToPool(encoder);
        } catch (RuntimeException | Error failure) {
            if (!encoder.isSealed()) {
                pool.releaseUnused(encoder);
            }
            throw failure;
        }
    }

    private void encodeChunkedStrip(final CommandEncoder encoder,
                                    final RenderPipeline pipeline,
                                    final BlendMode blend,
                                    final int textureId,
                                    final int count,
                                    final int maxChunkVertices) {
        final ByteBuffer full = expand();
        if (full.limit() >= 4) {
            final int tailColorOffset = full.limit() - 4;
            lastExpandedRgba = ((full.get(tailColorOffset) & 0xFF) << 24)
                    | ((full.get(tailColorOffset + 1) & 0xFF) << 16)
                    | ((full.get(tailColorOffset + 2) & 0xFF) << 8)
                    | (full.get(tailColorOffset + 3) & 0xFF);
        }
        int start = 0;
        while (start < count) {
            final int chunk = Math.min(count - start, maxChunkVertices);
            if (chunk < 3) {
                break;
            }
            final int srcByteOffset = start * VERTEX_BYTES;
            final int chunkBytes = chunk * VERTEX_BYTES;
            encoder.drawArrays(pipeline, blend, textureId, chunk,
                    (dst, dstOffset) -> dst.put(dstOffset, full, srcByteOffset, chunkBytes));
            if (start + chunk >= count) {
                break;
            }
            // 相邻条带分块重叠最后一对顶点，保证跨块处连续。
            start += chunk - 2;
        }
    }
}
