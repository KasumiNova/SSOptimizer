package github.kasuminova.ssoptimizer.common.render.particle;

import com.fs.graphics.particle.BaseParticle;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.parallel.CommandEncoderPool;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendFactor;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import org.jspecify.annotations.Nullable;

public final class ParticleBatchGl {

    private static final int MAX_SHARED_SHORT_QUADS = 16383;

    private static final int QUAD_BYTES = ParticleParameters.VERTEX_BYTES * 4;

    private static final BlendMode BLEND_ADDITIVE_INHERIT_EQ = BlendMode.ofInheritingEquation(
            BlendFactor.SRC_ALPHA.glFactor(), BlendFactor.ONE.glFactor());
    private static final BlendMode BLEND_ALPHA_INHERIT_EQ    = BlendMode.ofInheritingEquation(
            BlendFactor.SRC_ALPHA.glFactor(), BlendFactor.ONE_MINUS_SRC_ALPHA.glFactor());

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
        final int boundTex = BridgeSupport.currentRecordingTexture2d();
        final int textureId = boundTex > 0 ? boundTex : CommandEncoder.TEXTURE_INHERIT_LEGACY;
        try {
            final CommandSegment segment = encodeSegment(pipeline, blend, textureId, params);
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

    static String diagnoseRejection(final ParticleParameters params) {
        final int quadCount = params.quadCount();
        final long maxChunkBytes = (long) Math.min(quadCount, MAX_SHARED_SHORT_QUADS) * QUAD_BYTES;
        final int maxDrawBytes = Standard2DPipelines.maxDrawBytes();
        if (maxChunkBytes > maxDrawBytes) {
            return "exceedsMaxDrawBytes(" + maxChunkBytes + ">" + maxDrawBytes + ")";
        }
        return BridgeSupport.diagnoseOwnedDrawRejection(true);
    }

    /**
     * 在主线程依据粒子类型与首粒子实例解析固定混合模式；逐段指定混合模式的类型返回 {@code null}。
     */
    static @Nullable BlendMode resolveFixedBlendMode(final ParticleParameters.Kind kind, final BaseParticle first) {
        return switch (kind) {
            case SMOKE -> BLEND_ALPHA_INHERIT_EQ;
            case SMOOTH -> (first instanceof ParticlePackable packable && packable.ssoptimizer$isSmoothAlphaBlend())
                    ? BLEND_ALPHA_INHERIT_EQ
                    : BLEND_ADDITIVE_INHERIT_EQ;
            case NEGATIVE -> BLEND_ADDITIVE_INHERIT_EQ;
            case GENERIC, NEBULA -> null;
        };
    }

    /**
     * 根据段级混合因子构造沿用当前混合方程的 {@link BlendMode}，可在工作线程安全调用。
     */
    static BlendMode resolveBlendMode(final int blendSrc, final int blendDst) {
        if (blendSrc == BlendFactor.SRC_ALPHA.glFactor()) {
            if (blendDst == BlendFactor.ONE.glFactor()) {
                return BLEND_ADDITIVE_INHERIT_EQ;
            }
            if (blendDst == BlendFactor.ONE_MINUS_SRC_ALPHA.glFactor()) {
                return BLEND_ALPHA_INHERIT_EQ;
            }
        }
        return BlendMode.ofInheritingEquation(blendSrc, blendDst);
    }

    /**
     * 在工作线程将粒子参数直接展开编码为不含尾状态回调的纯绘制 {@link CommandSegment}，便于跨段合批。
     */
    static @Nullable CommandSegment encodePureDrawSegment(final RenderPipeline pipeline,
                                                          final BlendMode blend,
                                                          final ParticleParameters params) {
        final int quadCount = params.quadCount();
        if (quadCount <= 0) {
            return null;
        }
        final CommandEncoderPool encoderPool = Standard2DPipelines.largeEncoderPool();
        final CommandEncoder encoder = encoderPool.acquire();
        try {
            encoder.drawQuads(pipeline, blend, CommandEncoder.TEXTURE_INHERIT_LEGACY, quadCount, params::expandInterleaved);
            return encoderPool.sealToPool(encoder);
        } catch (RuntimeException | Error failure) {
            if (!encoder.isSealed()) {
                encoderPool.releaseUnused(encoder);
            }
            throw failure;
        }
    }

    /**
     * 在整组预编码粒子段提交完成后，仅于组尾同步一次兼容域末尾顶点颜色与纹理坐标状态。
     */
    static void submitTrailingState(final int lastRgba, final boolean smooth) {
        final byte lr = (byte) (lastRgba >>> 24);
        final byte lg = (byte) (lastRgba >>> 16);
        final byte lb = (byte) (lastRgba >>> 8);
        final byte la = (byte) lastRgba;
        final CommandEncoderPool encoderPool = Standard2DPipelines.encoderPool();
        final CommandEncoder encoder = encoderPool.acquire();
        CommandSegment segment = null;
        try {
            encoder.recordLegacy(() -> BridgeSupport.syncLegacyTrailingVertexState(lr, lg, lb, la, smooth, 1.0f, 0.0f));
            segment = encoderPool.sealToPool(encoder);
        } catch (RuntimeException | Error failure) {
            if (!encoder.isSealed()) {
                encoderPool.releaseUnused(encoder);
            }
            throw failure;
        }
        Standard2DPipelines.submitSegment(segment);
    }

    private static CommandSegment encodeSegment(final RenderPipeline pipeline,
                                                final BlendMode blend,
                                                final int textureId,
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
            encoder.drawQuads(pipeline, blend, textureId, quadCount, params::expandInterleaved);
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
