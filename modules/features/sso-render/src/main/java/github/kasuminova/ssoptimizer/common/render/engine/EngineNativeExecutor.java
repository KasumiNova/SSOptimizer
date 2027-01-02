package github.kasuminova.ssoptimizer.common.render.engine;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.RecordingContext;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.parallel.CommandEncoderPool;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.FlatBatch;
import org.jspecify.annotations.Nullable;

public final class EngineNativeExecutor {

    public static final EngineNativeExecutor INSTANCE = new EngineNativeExecutor();

    private static final int MAX_SHARED_SHORT_QUADS = 16_383;

    private static final int QUAD_BYTES = EngineInstanceCollector.VERTEX_BYTES * 4;

    private EngineNativeExecutor() {
    }

    boolean canBeginRecording() {
        if (BridgeSupport.isRecordingCompilingDisplayList() || BridgeSupport.isCompilingDisplayList()) {
            return false;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        return !ctx.auxNative && !ctx.vertexStream.hasOpenSegment();
    }

    boolean submitBatch(final @Nullable FlatBatch batch, final BlendMode blend) {
        if (batch == null || batch.isEmpty()) {
            return true;
        }
        final CommandSegment segment = encodeBatchToSegment(batch, blend);
        if (segment == null) {
            return true;
        }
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
    }

    private static @Nullable CommandSegment encodeBatchToSegment(final FlatBatch batch, final BlendMode blend) {
        final CommandEncoderPool pool = Standard2DPipelines.encoderPool();
        final CommandEncoder encoder = pool.acquire();
        try {
            encodeBatchInto(encoder, batch, blend);
            if (encoder.isEmpty()) {
                pool.releaseUnused(encoder);
                return null;
            }
            return pool.sealToPool(encoder);
        } catch (RuntimeException | Error e) {
            if (!encoder.isSealed()) {
                pool.releaseUnused(encoder);
            }
            throw e;
        }
    }

    /**
     * 将扁平引擎批次直接展开并编码进调用方 {@link CommandEncoder} 的数据页。
     */
    public static void encodeBatchInto(final CommandEncoder encoder,
                                       final @Nullable FlatBatch batch,
                                       final BlendMode blend) {
        if (batch == null || batch.isEmpty()) {
            return;
        }
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();
        final int maxBytes = Math.max(QUAD_BYTES * 2,
                Standard2DPipelines.maxDrawBytes() - EngineInstanceCollector.VERTEX_BYTES);
        final int maxQuadsPerChunk = Math.max(2, Math.min(MAX_SHARED_SHORT_QUADS, maxBytes / QUAD_BYTES));
        final int maxStripInstances = Math.max(1, maxQuadsPerChunk >>> 1);

        for (int g = 0, groups = batch.stripGroupCount(); g < groups; g++) {
            final int count = batch.stripCount(g);
            final int textureId = batch.stripTextureId(g);
            for (int start = 0; start < count; start += maxStripInstances) {
                final int chunk = Math.min(count - start, maxStripInstances);
                batch.bindChunkWrite(0, g, start, chunk);
                encoder.drawQuads(pipeline, blend, textureId, chunk * 2, batch.chunkWriter);
            }
        }
        for (int g = 0, groups = batch.coreGroupCount(); g < groups; g++) {
            final int count = batch.coreCount(g);
            final int textureId = batch.coreTextureId(g);
            for (int start = 0; start < count; start += maxQuadsPerChunk) {
                final int chunk = Math.min(count - start, maxQuadsPerChunk);
                batch.bindChunkWrite(1, g, start, chunk);
                encoder.drawQuads(pipeline, blend, textureId, chunk, batch.chunkWriter);
            }
        }
        for (int g = 0, groups = batch.glowGroupCount(); g < groups; g++) {
            final int count = batch.glowCount(g);
            final int textureId = batch.glowTextureId(g);
            for (int start = 0; start < count; start += maxQuadsPerChunk) {
                final int chunk = Math.min(count - start, maxQuadsPerChunk);
                batch.bindChunkWrite(2, g, start, chunk);
                encoder.drawQuads(pipeline, blend, textureId, chunk, batch.chunkWriter);
            }
        }
    }

}
