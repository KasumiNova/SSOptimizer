package github.kasuminova.ssoptimizer.common.render.particle;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.parallel.CommandEncoderPool;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;

public final class ParticleBatchGl {
    private static final int MAX_SHARED_SHORT_QUADS = 16383;
    private static final int QUAD_BYTES = ParticleParameters.VERTEX_BYTES * 4;

    private ParticleBatchGl() {
    }

    static boolean canSubmitOnRecordingThread() {
        return canSubmitOnRecordingThread(false);
    }

    static boolean canSubmitOnRecordingThread(final boolean allowUnknownBlendFunc) {
        return GlDispatch.canSubmitOwnedDraw()
                && !BridgeSupport.isRecordingCompilingDisplayList()
                && BridgeSupport.resolveRecordingBlendMode(true, allowUnknownBlendFunc) != null;
    }

    static int maxQuadsPerBatch() {
        final int maxByRing = Standard2DPipelines.maxDrawBytes() / QUAD_BYTES;
        return Math.min(ParticleBatchHelper.MAX_PARTICLES, Math.max(1, maxByRing));
    }

    public static boolean trySubmit(final ParticleParameters params) {
        final int quadCount = params.quadCount();
        if (quadCount <= 0) {
            params.release();
            return true;
        }
        if (!GlDispatch.canSubmitOwnedDraw() || BridgeSupport.isRecordingCompilingDisplayList()) {
            return false;
        }
        final long maxChunkBytes = (long) Math.min(quadCount, MAX_SHARED_SHORT_QUADS) * QUAD_BYTES;
        if (maxChunkBytes > Standard2DPipelines.maxDrawBytes()) {
            return false;
        }
        final BlendMode blend = BridgeSupport.resolveRecordingBlendMode(true);
        if (blend == null) {
            return false;
        }
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();
        try {
            final CommandSegment segment = encodeSegment(pipeline, blend, params);
            boolean submitted = false;
            try {
                BridgeSupport.submitCommandSegment(segment);
                submitted = true;
            } finally {
                if (!submitted) {
                    segment.release();
                }
            }
            return true;
        } finally {
            params.release();
        }
    }

    private static CommandSegment encodeSegment(final RenderPipeline pipeline,
                                                final BlendMode blend,
                                                final ParticleParameters params) {
        final int quadCount = params.quadCount();
        final int lastRgba = params.lastColorRgba();
        final boolean smooth = params.smooth();
        final byte lr = (byte) (lastRgba >>> 24);
        final byte lg = (byte) (lastRgba >>> 16);
        final byte lb = (byte) (lastRgba >>> 8);
        final byte la = (byte) lastRgba;

        final CommandEncoderPool encoderPool = Standard2DPipelines.largeEncoderPool();
        final CommandEncoder encoder = encoderPool.acquire();
        try {
            encoder.drawQuads(pipeline, blend, CommandEncoder.TEXTURE_INHERIT_LEGACY, quadCount, params::expandInterleaved);
            encoder.recordLegacy(() -> BridgeSupport.syncLegacyTrailingVertexState(lr, lg, lb, la, smooth, 1.0f, 0.0f));
            return encoderPool.sealToPool(encoder);
        } catch (RuntimeException | Error failure) {
            if (!encoder.isSealed()) {
                encoderPool.releaseUnused(encoder);
            }
            throw failure;
        }
    }
}
