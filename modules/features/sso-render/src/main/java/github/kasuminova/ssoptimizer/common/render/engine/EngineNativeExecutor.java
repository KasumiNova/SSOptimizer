package github.kasuminova.ssoptimizer.common.render.engine;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.RecordingContext;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.parallel.CommandEncoderPool;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CollectedBatch;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CoreGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CoreInstance;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.GlowGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.GlowInstance;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.StripGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.StripInstance;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

public final class EngineNativeExecutor {
    public static final EngineNativeExecutor INSTANCE = new EngineNativeExecutor();

    private static final int MAX_SHARED_SHORT_QUADS = 16_383;
    private static final int QUAD_BYTES = EngineInstanceCollector.VERTEX_BYTES * 4;

    static final int MAX_STRIP_INSTANCES_PER_CHUNK = 65535 / EngineInstanceCollector.STRIP_VERTICES;
    static final int MAX_CORE_INSTANCES_PER_CHUNK = 65535 / EngineInstanceCollector.CORE_VERTICES;
    static final int MAX_GLOW_INSTANCES_PER_CHUNK = 65535 / EngineInstanceCollector.GLOW_VERTICES;

    private EngineNativeExecutor() {
    }

    boolean canBeginRecording() {
        if (BridgeSupport.isRecordingCompilingDisplayList() || BridgeSupport.isCompilingDisplayList()) {
            return false;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        return !ctx.auxNative && !ctx.vertexStream.hasOpenSegment();
    }

    boolean submitBatch(final CollectedBatch batch, final BlendMode blend) {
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

    static ByteBuffer buildStripIndexBuffer(final int instanceCount) {
        final ByteBuffer buf = ByteBuffer.allocateDirect(
                        instanceCount * EngineInstanceCollector.STRIP_INDICES * Short.BYTES)
                .order(ByteOrder.nativeOrder());
        EngineInstanceCollector.fillStripIndices(buf, instanceCount);
        buf.flip();
        return buf;
    }

    static ByteBuffer buildCoreIndexBuffer(final int instanceCount) {
        final ByteBuffer buf = ByteBuffer.allocateDirect(
                        instanceCount * EngineInstanceCollector.CORE_INDICES * Short.BYTES)
                .order(ByteOrder.nativeOrder());
        EngineInstanceCollector.fillCoreIndices(buf, instanceCount);
        buf.flip();
        return buf;
    }

    static ByteBuffer buildGlowIndexBuffer(final int instanceCount) {
        final ByteBuffer buf = ByteBuffer.allocateDirect(
                        instanceCount * EngineInstanceCollector.GLOW_INDICES * Short.BYTES)
                .order(ByteOrder.nativeOrder());
        EngineInstanceCollector.fillGlowIndices(buf, instanceCount);
        buf.flip();
        return buf;
    }

    private static CommandSegment encodeBatchToSegment(final CollectedBatch batch, final BlendMode blend) {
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

    /** 将已收集的引擎批次直接编码进调用方提供的 {@link CommandEncoder}，供并行实体复用。 */
    public static void encodeBatchInto(final CommandEncoder encoder,
                                       final CollectedBatch batch,
                                       final BlendMode blend) {
        if (batch == null || batch.isEmpty()) {
            return;
        }
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();
        final int maxBytes = Math.max(QUAD_BYTES * 2,
                Standard2DPipelines.maxDrawBytes() - EngineInstanceCollector.VERTEX_BYTES);
        final int maxQuadsPerChunk = Math.max(2, Math.min(MAX_SHARED_SHORT_QUADS, maxBytes / QUAD_BYTES));
        final int maxStripInstances = Math.max(1, maxQuadsPerChunk >>> 1);

        for (int g = 0; g < batch.strips.size(); g++) {
            final StripGroup group = batch.strips.get(g);
            final List<StripInstance> instances = group.instances();
            final int count = instances.size();
            for (int start = 0; start < count; start += maxStripInstances) {
                final int chunk = Math.min(count - start, maxStripInstances);
                final int chunkStart = start;
                encoder.drawQuads(
                        pipeline,
                        blend,
                        group.textureId(),
                        chunk * 2,
                        (dst, dstOffset) -> writeStripQuadRange(instances, chunkStart, chunk, dst, dstOffset)
                );
            }
        }
        for (int g = 0; g < batch.cores.size(); g++) {
            final CoreGroup group = batch.cores.get(g);
            final List<CoreInstance> instances = group.instances();
            final int count = instances.size();
            for (int start = 0; start < count; start += maxQuadsPerChunk) {
                final int chunk = Math.min(count - start, maxQuadsPerChunk);
                final int chunkStart = start;
                encoder.drawQuads(
                        pipeline,
                        blend,
                        group.textureId(),
                        chunk,
                        (dst, dstOffset) -> writeCoreQuadRange(instances, chunkStart, chunk, dst, dstOffset)
                );
            }
        }
        for (int g = 0; g < batch.glows.size(); g++) {
            final GlowGroup group = batch.glows.get(g);
            final List<GlowInstance> instances = group.instances();
            final int count = instances.size();
            for (int start = 0; start < count; start += maxQuadsPerChunk) {
                final int chunk = Math.min(count - start, maxQuadsPerChunk);
                final int chunkStart = start;
                encoder.drawQuads(
                        pipeline,
                        blend,
                        group.textureId(),
                        chunk,
                        (dst, dstOffset) -> writeGlowRange(instances, chunkStart, chunk, dst, dstOffset)
                );
            }
        }
    }

    private static void writeStripQuadRange(final List<StripInstance> instances,
                                            final int start,
                                            final int count,
                                            final ByteBuffer dst,
                                            final int dstOffset) {
        int pos = dstOffset;
        final int end = start + count;
        for (int i = start; i < end; i++) {
            pos = EngineInstanceCollector.writeStripAsQuads(instances.get(i), dst, pos);
        }
    }

    private static void writeCoreQuadRange(final List<CoreInstance> instances,
                                           final int start,
                                           final int count,
                                           final ByteBuffer dst,
                                           final int dstOffset) {
        int pos = dstOffset;
        final int end = start + count;
        for (int i = start; i < end; i++) {
            pos = EngineInstanceCollector.writeCoreAsQuads(instances.get(i), dst, pos);
        }
    }

    private static void writeGlowRange(final List<GlowInstance> instances,
                                       final int start,
                                       final int count,
                                       final ByteBuffer dst,
                                       final int dstOffset) {
        int pos = dstOffset;
        final int end = start + count;
        for (int i = start; i < end; i++) {
            pos = EngineInstanceCollector.writeGlowVertices(instances.get(i), dst, pos);
        }
    }
}
