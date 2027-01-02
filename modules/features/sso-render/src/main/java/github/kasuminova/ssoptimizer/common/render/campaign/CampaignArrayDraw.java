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
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class CampaignArrayDraw {

    private static final Logger LOGGER = Logger.getLogger(CampaignArrayDraw.class);

    private static final int VERTEX_BYTES = Standard2DPipelines.POS_UV_COLOR_SLOT_VERTEX_BYTES;
    private static final int QUAD_BYTES   = VERTEX_BYTES * 4;
    private static final int TRI_BYTES    = VERTEX_BYTES * 3;

    private static final int MAX_SHARED_SHORT_QUADS   = 16_383;
    private static final int MAX_POOLED_SCRATCH_BYTES = 2 * 1024 * 1024;

    private static final ThreadLocal<InterleavedVertexWriter> VERTEX_WRITER = ThreadLocal.withInitial(InterleavedVertexWriter::new);
    private static final ThreadLocal<StripToTrianglesWriter>  STRIP_WRITER  = ThreadLocal.withInitial(StripToTrianglesWriter::new);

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

    public static boolean submit(final @Nullable CampaignArrayMesh mesh) {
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

    private static @Nullable CommandSegment encodeSegment(final CampaignArrayMesh mesh,
                                                          final BlendMode blend,
                                                          final int textureId) {
        final CampaignArrayMesh.MeshKind kind = mesh.kind();
        final int vertexCount = mesh.vertexCount();
        final int maxBytes = Math.max(VERTEX_BYTES * 4, Standard2DPipelines.maxDrawBytes() - VERTEX_BYTES);
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();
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
                final int maxQuadsPerChunk = Math.max(1, Math.min(MAX_SHARED_SHORT_QUADS, maxBytes / QUAD_BYTES));
                if (quads <= maxQuadsPerChunk) {
                    encoder.drawQuads(pipeline, blend, textureId, quads,
                            (dst, byteOffset) -> expandQuadsInto(mesh, dst, byteOffset));
                } else {
                    encodeChunkedQuads(encoder, pipeline, blend, textureId, mesh, quads, maxQuadsPerChunk);
                }
            } else {
                if (vertexCount < 3) {
                    pool.releaseUnused(encoder);
                    return null;
                }
                final int maxTris = vertexCount - 2;
                final ByteBuffer scratch = acquireScratch(Math.multiplyExact(maxTris, TRI_BYTES));
                final int triCount = expandStripToTriangles(mesh, scratch);
                if (triCount <= 0) {
                    pool.releaseUnused(encoder);
                    return null;
                }
                final int maxTrisPerChunk = Math.max(1, maxBytes / TRI_BYTES);
                encodeExpandedTriangles(encoder, pipeline, blend, textureId, scratch, triCount, maxTrisPerChunk);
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
        expandQuadsInto(mesh, scratch, 0);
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

    private static void encodeExpandedTriangles(final CommandEncoder encoder,
                                                final RenderPipeline pipeline,
                                                final BlendMode blend,
                                                final int textureId,
                                                final ByteBuffer scratch,
                                                final int totalTris,
                                                final int maxTrisPerChunk) {
        int startTri = 0;
        while (startTri < totalTris) {
            final int chunkTris = Math.min(totalTris - startTri, maxTrisPerChunk);
            final int srcOffset = startTri * TRI_BYTES;
            final int chunkBytes = chunkTris * TRI_BYTES;
            encoder.drawArrays(pipeline, blend, textureId, chunkTris * 3,
                    (dst, dstOffset) -> dst.put(dstOffset, scratch, srcOffset, chunkBytes));
            startTri += chunkTris;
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

    private static void expandQuadsInto(final CampaignArrayMesh mesh,
                                        final ByteBuffer dst,
                                        final int byteOffset) {
        final InterleavedVertexWriter sink = VERTEX_WRITER.get();
        sink.reset(dst, byteOffset);
        try {
            mesh.expand(sink);
        } finally {
            sink.clear();
        }
    }

    static int expandStripToTriangles(final CampaignArrayMesh mesh, final ByteBuffer dst) {
        final StripToTrianglesWriter sink = STRIP_WRITER.get();
        sink.reset(dst, 0);
        try {
            mesh.expand(sink);
            return sink.triangleCount;
        } finally {
            sink.clear();
        }
    }

    private static final class InterleavedVertexWriter implements CampaignArrayMesh.Vertex {

        private @Nullable ByteBuffer dst;

        private int     cursor;
        private boolean littleEndian;

        void reset(final ByteBuffer dst, final int byteOffset) {
            this.dst = dst;
            this.cursor = byteOffset;
            this.littleEndian = dst.order() == ByteOrder.LITTLE_ENDIAN;
        }

        void clear() {
            this.dst = null;
        }

        @Override
        public void put(final float x, final float y, final float u, final float v, final int rgba) {
            final ByteBuffer buf = this.dst;
            if (buf == null) {
                throw new IllegalStateException("InterleavedVertexWriter used without active destination buffer");
            }
            final int p = cursor;
            buf.putFloat(p, x);
            buf.putFloat(p + 4, y);
            buf.putFloat(p + 8, u);
            buf.putFloat(p + 12, v);
            buf.putInt(p + 16, littleEndian ? Integer.reverseBytes(rgba) : rgba);
            buf.putFloat(p + 20, 0.0f);
            cursor = p + VERTEX_BYTES;
        }

    }

    private static final class StripToTrianglesWriter implements CampaignArrayMesh.Vertex {

        private @Nullable ByteBuffer dst;

        private int     cursor;
        private boolean littleEndian;
        private int     stripIndex;
        private int     triangleCount;

        private float x0;
        private float y0;
        private float u0;
        private float v0;
        private int   c0;
        private float x1;
        private float y1;
        private float u1;
        private float v1;
        private int   c1;

        void reset(final ByteBuffer dst, final int byteOffset) {
            this.dst = dst;
            this.cursor = byteOffset;
            this.littleEndian = dst.order() == ByteOrder.LITTLE_ENDIAN;
            this.stripIndex = 0;
            this.triangleCount = 0;
        }

        void clear() {
            this.dst = null;
        }

        @Override
        public void put(final float x, final float y, final float u, final float v, final int rgba) {
            final int packed = littleEndian ? Integer.reverseBytes(rgba) : rgba;
            final int idx = stripIndex++;
            if (idx == 0) {
                x0 = x;
                y0 = y;
                u0 = u;
                v0 = v;
                c0 = packed;
                return;
            }
            if (idx == 1) {
                x1 = x;
                y1 = y;
                u1 = u;
                v1 = v;
                c1 = packed;
                return;
            }
            if (!((x0 == x1 && y0 == y1)
                    || (x1 == x && y1 == y)
                    || (x0 == x && y0 == y))) {
                int p = cursor;
                if ((idx & 1) == 0) {
                    putVertex(p, x0, y0, u0, v0, c0);
                    putVertex(p + VERTEX_BYTES, x1, y1, u1, v1, c1);
                } else {
                    putVertex(p, x1, y1, u1, v1, c1);
                    putVertex(p + VERTEX_BYTES, x0, y0, u0, v0, c0);
                }
                putVertex(p + VERTEX_BYTES * 2, x, y, u, v, packed);
                cursor = p + TRI_BYTES;
                triangleCount++;
            }
            x0 = x1;
            y0 = y1;
            u0 = u1;
            v0 = v1;
            c0 = c1;
            x1 = x;
            y1 = y;
            u1 = u;
            v1 = v;
            c1 = packed;
        }

        private void putVertex(final int offset, final float x, final float y,
                               final float u, final float v, final int packedColor) {
            final ByteBuffer buf = this.dst;
            if (buf == null) {
                throw new IllegalStateException("StripToTrianglesWriter used without active destination buffer");
            }
            buf.putFloat(offset, x);
            buf.putFloat(offset + 4, y);
            buf.putFloat(offset + 8, u);
            buf.putFloat(offset + 12, v);
            buf.putInt(offset + 16, packedColor);
            buf.putFloat(offset + 20, 0.0f);
        }

    }

}
