package github.kasuminova.ssoptimizer.common.render.campaign;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.RecordingContext;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.parallel.CommandEncoderPool;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import org.apache.log4j.Logger;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class CampaignArrayDraw {
    private static final Logger LOGGER = Logger.getLogger(CampaignArrayDraw.class);
    private static final int QUAD_VERTEX_BYTES = Standard2DPipelines.POS_UV_COLOR_SLOT_VERTEX_BYTES;
    private static final int STRIP_VERTEX_BYTES = Standard2DPipelines.POS_UV_COLOR_VERTEX_BYTES;
    private static final int MAX_SHARED_SHORT_QUADS = 16_383;
    private static final int QUAD_BYTES = QUAD_VERTEX_BYTES * 4;
    private static final int MAX_POOLED_SCRATCH_BYTES = 2 * 1024 * 1024;

    private static final ThreadLocal<InterleavedVertexWriter> VERTEX_WRITER =
            ThreadLocal.withInitial(InterleavedVertexWriter::new);
    private static final ThreadLocal<ByteBuffer> CHUNK_SCRATCH = new ThreadLocal<>();

    private CampaignArrayDraw() {
    }

    static boolean canBeginRecording() {
        if (BridgeSupport.isRecordingCompilingDisplayList() || BridgeSupport.isCompilingDisplayList()) {
            return false;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        return !ctx.auxNative && !ctx.vertexStream.hasOpenSegment();
    }

    public static boolean submit(final CampaignArrayMesh mesh) {
        if (mesh == null || mesh.vertexCount() <= 0) {
            return true;
        }
        if (!canBeginRecording()) {
            LOGGER.warn("[SSOptimizer] 战役数组当前不处于可录制 CommandSegment 状态，跳过提交");
            return false;
        }
        final BlendMode blend = BridgeSupport.resolveRecordingBlendMode(true);
        if (blend == null) {
            LOGGER.warn("[SSOptimizer] 战役数组录制状态不兼容，跳过提交");
            return false;
        }
        final int boundTex = BridgeSupport.currentRecordingTexture2d();
        final int textureId = boundTex > 0 ? boundTex : CommandEncoder.TEXTURE_INHERIT_LEGACY;
        final CommandSegment segment = encodeSegment(mesh, blend, textureId);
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

    private static CommandSegment encodeSegment(final CampaignArrayMesh mesh,
                                                final BlendMode blend,
                                                final int textureId) {
        final CampaignArrayMesh.MeshKind kind = mesh.kind();
        final int vertexCount = mesh.vertexCount();
        final int maxBytes = Math.max(QUAD_VERTEX_BYTES * 4, Standard2DPipelines.maxDrawBytes() - QUAD_VERTEX_BYTES);
        final CommandEncoderPool pool = Standard2DPipelines.largeEncoderPool();
        final CommandEncoder encoder = pool.acquire();
        try {
            if (kind == CampaignArrayMesh.MeshKind.QUADS) {
                if ((vertexCount & 3) != 0) {
                    throw new IllegalArgumentException("QUADS 顶点数必须为 4 的倍数: " + vertexCount);
                }
                final int quads = vertexCount >>> 2;
                if (quads <= 0) {
                    pool.releaseUnused(encoder);
                    return null;
                }
                final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();
                final int maxQuadsPerChunk = Math.max(1, Math.min(MAX_SHARED_SHORT_QUADS, maxBytes / QUAD_BYTES));
                if (quads <= maxQuadsPerChunk) {
                    encoder.drawQuads(pipeline, blend, textureId, quads,
                            (dst, byteOffset) -> expandInto(mesh, dst, byteOffset, QUAD_VERTEX_BYTES));
                } else {
                    encodeChunkedQuads(encoder, pipeline, blend, textureId, mesh, quads, maxQuadsPerChunk);
                }
            } else {
                if (vertexCount < 3) {
                    pool.releaseUnused(encoder);
                    return null;
                }
                final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangleStrip();
                final int maxVertsPerChunk = Math.max(4, (maxBytes / STRIP_VERTEX_BYTES) & ~1);
                if (vertexCount <= maxVertsPerChunk) {
                    encoder.drawArrays(pipeline, blend, textureId, vertexCount,
                            (dst, byteOffset) -> expandInto(mesh, dst, byteOffset, STRIP_VERTEX_BYTES));
                } else {
                    encodeChunkedStrip(encoder, pipeline, blend, textureId, mesh, vertexCount, maxVertsPerChunk);
                }
            }
            return pool.sealToPool(encoder);
        } catch (RuntimeException | Error failure) {
            if (!encoder.isSealed()) {
                pool.releaseUnused(encoder);
            }
            throw failure;
        }
    }

    private static void encodeChunkedQuads(final CommandEncoder encoder,
                                           final RenderPipeline pipeline,
                                           final BlendMode blend,
                                           final int textureId,
                                           final CampaignArrayMesh mesh,
                                           final int totalQuads,
                                           final int maxQuadsPerChunk) {
        final int totalBytes = Math.multiplyExact(totalQuads, QUAD_BYTES);
        final ByteBuffer scratch = acquireScratch(totalBytes);
        expandInto(mesh, scratch, 0, QUAD_VERTEX_BYTES);
        int startQuad = 0;
        while (startQuad < totalQuads) {
            final int chunkQuads = Math.min(totalQuads - startQuad, maxQuadsPerChunk);
            final int srcOffset = startQuad * QUAD_BYTES;
            final int chunkBytes = chunkQuads * QUAD_BYTES;
            encoder.drawQuads(pipeline, blend, textureId, chunkQuads,
                    (dst, dstOffset) -> dst.put(dstOffset, scratch, srcOffset, chunkBytes));
            startQuad += chunkQuads;
        }
    }

    private static void encodeChunkedStrip(final CommandEncoder encoder,
                                           final RenderPipeline pipeline,
                                           final BlendMode blend,
                                           final int textureId,
                                           final CampaignArrayMesh mesh,
                                           final int vertexCount,
                                           final int maxVertsPerChunk) {
        final int totalBytes = Math.multiplyExact(vertexCount, STRIP_VERTEX_BYTES);
        final ByteBuffer scratch = acquireScratch(totalBytes);
        expandInto(mesh, scratch, 0, STRIP_VERTEX_BYTES);
        int start = 0;
        while (start < vertexCount) {
            final int chunk = Math.min(vertexCount - start, maxVertsPerChunk);
            if (chunk < 3) {
                break;
            }
            final int srcOffset = start * STRIP_VERTEX_BYTES;
            final int chunkBytes = chunk * STRIP_VERTEX_BYTES;
            encoder.drawArrays(pipeline, blend, textureId, chunk,
                    (dst, dstOffset) -> dst.put(dstOffset, scratch, srcOffset, chunkBytes));
            if (start + chunk >= vertexCount) {
                break;
            }
            // 相邻条带分块重叠最后一对顶点，保证跨块处连续。
            start += chunk - 2;
        }
    }

    private static ByteBuffer acquireScratch(final int requiredBytes) {
        if (requiredBytes > MAX_POOLED_SCRATCH_BYTES) {
            return ByteBuffer.allocate(requiredBytes).order(ByteOrder.nativeOrder());
        }
        ByteBuffer buf = CHUNK_SCRATCH.get();
        if (buf == null || buf.capacity() < requiredBytes) {
            int nextCap = buf == null ? 65_536 : buf.capacity();
            while (nextCap < requiredBytes) {
                nextCap = Math.min(MAX_POOLED_SCRATCH_BYTES, nextCap << 1);
            }
            buf = ByteBuffer.allocate(nextCap).order(ByteOrder.nativeOrder());
            CHUNK_SCRATCH.set(buf);
        }
        buf.clear();
        return buf;
    }

    private static void expandInto(final CampaignArrayMesh mesh,
                                   final ByteBuffer dst,
                                   final int byteOffset,
                                   final int vertexStride) {
        final InterleavedVertexWriter sink = VERTEX_WRITER.get();
        sink.reset(dst, byteOffset, vertexStride);
        try {
            mesh.expand(sink);
        } finally {
            sink.clear();
        }
    }

    private static final class InterleavedVertexWriter implements CampaignArrayMesh.Vertex {
        private ByteBuffer dst;
        private int cursor;
        private int vertexStride;
        private boolean littleEndian;

        void reset(final ByteBuffer dst, final int byteOffset, final int vertexStride) {
            this.dst = dst;
            this.cursor = byteOffset;
            this.vertexStride = vertexStride;
            this.littleEndian = dst.order() == ByteOrder.LITTLE_ENDIAN;
        }

        void clear() {
            this.dst = null;
        }

        @Override
        public void put(final float x, final float y, final float u, final float v, final int rgba) {
            final int p = cursor;
            dst.putFloat(p, x);
            dst.putFloat(p + 4, y);
            dst.putFloat(p + 8, u);
            dst.putFloat(p + 12, v);
            dst.putInt(p + 16, littleEndian ? Integer.reverseBytes(rgba) : rgba);
            if (vertexStride == QUAD_VERTEX_BYTES) {
                dst.putFloat(p + 20, 0.0f);
            }
            cursor = p + vertexStride;
        }
    }
}
