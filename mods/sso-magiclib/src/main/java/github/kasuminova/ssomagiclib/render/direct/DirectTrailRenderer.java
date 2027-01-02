package github.kasuminova.ssomagiclib.render.direct;

import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.host.ReplaySession;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlStateTracker;
import github.kasuminova.flare2d.state.StencilMode;
import github.kasuminova.ssomagiclib.pipeline.TrailFrameData;
import github.kasuminova.ssomagiclib.render.TrailShaderSources;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * 位于 transformerExclusions 内的 OpenGL 3.3+ 拖尾批量渲染器，复用 {@link FlareGlHost} 的共享流式缓冲与静态 Quad EBO，
 * 通过 {@link CommandEncoder} 与 {@link ReplaySession} 提交每帧拖尾批次。
 * 所有含 OpenGL 调用的方法必须仅由 RenderThreadExecutor 调度到持有有效 GL 上下文的线程执行。
 */
public final class DirectTrailRenderer {

    private static final Logger LOGGER = Logger.getLogger(DirectTrailRenderer.class);

    // 与 FlareGlHost 共享静态 Quad EBO 的 16 位无符号索引上限一致（16383 * 4 = 65532 <= 65535）。
    private static final int MAX_QUADS_PER_DRAW = 16383;
    private static final int QUAD_BYTES         = TrailFrameData.QUAD_VERTICES * TrailFrameData.VERTEX_STRIDE_BYTES;

    private static final List<String> TRAIL_FRAG_OUTPUTS = List.of("oColor");

    private static final VertexLayout TRAIL_VERTEX_LAYOUT = VertexLayout.builder(TrailFrameData.VERTEX_STRIDE_BYTES)
            .floatAttribute(0, 2, 0, 0)
            .floatAttribute(1, 2, 8, 0)
            .attribute(2, 4, GL11.GL_UNSIGNED_BYTE, true, 16, 0)
            .integerAttribute(3, 1, GL11.GL_INT, 20, 0)
            .build();

    private final TrailFrameData.Pool framePool;

    private final FlareGlHost    host;
    private final boolean        ownsHost;
    private final GlStateTracker stateTracker;
    private final ReplaySession  replaySession;
    private final CommandEncoder encoder;

    private final @Nullable Runnable onContextReinitFailed;

    private final int[] slotTexScratch = new int[GlStateTracker.MAX_TRACKED_TEX_UNITS];

    private @Nullable RenderPipeline trailPipeline;

    private int     maxTextureSlots = 1;
    private int     initializedContextEpoch;
    private boolean ready;
    private boolean loggedInitFailure;

    private int cachedBlendSrc = -1;
    private int cachedBlendDst = -1;

    private @Nullable BlendMode cachedBlendMode;

    private @Nullable TrailFrameData pendingData;

    private int pendingOrderStart;
    private int pendingOrderEnd;
    private int pendingFirstOrderSkipQuads;
    private int pendingChunkQuads;

    private final CommandEncoder.InstanceWriter chunkWriter = this::writeChunkVertices;

    public DirectTrailRenderer(TrailFrameData.Pool framePool,
                               @Nullable FlareGlHost flareHost,
                               @Nullable Runnable onContextReinitFailed) {
        this.framePool = framePool;
        this.onContextReinitFailed = onContextReinitFailed;
        if (flareHost != null) {
            this.host = flareHost;
            this.ownsHost = false;
        } else {
            this.host = FlareGlHost.createLwjgl3();
            this.ownsHost = true;
        }
        this.stateTracker = this.host.stateTracker();
        this.replaySession = this.host.replaySession();
        this.encoder = this.host.createEncoder();
    }

    public boolean initialize() {
        destroyResources();
        if (ownsHost) {
            stateTracker.invalidateLegacyUnknown();
        }
        GlCapabilitiesProfile caps = host.capabilities();
        if (!caps.gl33()) {
            logFailureOnce("[SSO-MagicLib] OpenGL 版本低于 3.3，拖尾渲染将退回 MagicLib 原版路径");
            return false;
        }

        initializedContextEpoch = host.contextEpoch();
        try {
            maxTextureSlots = Math.max(1, Math.min(GlStateTracker.MAX_TRACKED_TEX_UNITS, caps.maxTextureImageUnits()));

            StreamingRingBuffer streamingBuffer = host.streamingBuffer();
            stateTracker.captureLegacyArrayBufferIfUnknown();
            int vboId = streamingBuffer.ensureInitialized();
            if (streamingBuffer.lastUploadBoundArrayBuffer()) {
                stateTracker.onModernArrayBufferBound(vboId);
            }

            RenderPipeline pipeline = host.registerPipeline(buildTrailPipelineDescriptor(maxTextureSlots));
            trailPipeline = pipeline;
            replaySession.preparePipeline(pipeline, vboId, 0L);
            host.sharedQuadEbo(1024);

            ready = true;
            LOGGER.info("[SSO-MagicLib] 拖尾批量渲染管线已就绪（slots=" + maxTextureSlots
                    + ", persistentRing=" + streamingBuffer.isPersistent()
                    + ", sharedFlareHost=" + (!ownsHost) + "）");
            return true;
        } catch (RuntimeException | Error failure) {
            logFailureOnce("[SSO-MagicLib] 拖尾批量渲染管线初始化失败，将退回 MagicLib 原版路径", failure);
            destroyResources();
            return false;
        } finally {
            stateTracker.invalidateModernBindings();
            stateTracker.ensureLegacy();
        }
    }

    public boolean isReady() {
        return ready && trailPipeline != null && trailPipeline.isReady();
    }

    public int maxTextureSlots() {
        return maxTextureSlots;
    }

    public void renderFrameAndRecycle(@Nullable TrailFrameData data) {
        if (data == null) {
            return;
        }
        try {
            if (data.batchCount() <= 0) {
                return;
            }
            if (!ensureEpochReady()) {
                return;
            }
            renderBatches(data);
        } catch (RuntimeException | Error failure) {
            LOGGER.error("[SSO-MagicLib] 拖尾批量渲染发生异常", failure);
        } finally {
            pendingData = null;
            framePool.release(data);
        }
    }

    public void destroy() {
        boolean sameContext = initializedContextEpoch == 0 || initializedContextEpoch == host.contextEpoch();
        destroyResources();
        if (ownsHost) {
            if (sameContext) {
                boolean hadRingBuffer = host.streamingBuffer().bufferId() != 0;
                if (hadRingBuffer) {
                    stateTracker.captureLegacyArrayBufferIfUnknown();
                }
                host.close();
                if (hadRingBuffer) {
                    stateTracker.onModernArrayBufferBound(0);
                    stateTracker.ensureLegacy();
                }
            } else {
                host.onContextRecreated();
            }
        }
    }

    private void destroyResources() {
        ready = false;
        initializedContextEpoch = 0;
        encoder.reset();
        if (trailPipeline != null) {
            host.unregisterPipeline(trailPipeline);
            trailPipeline = null;
        }
        cachedBlendMode = null;
        cachedBlendSrc = -1;
        cachedBlendDst = -1;
    }

    private boolean ensureEpochReady() {
        if (!ownsHost) {
            int epoch = host.contextEpoch();
            if (ready && epoch != initializedContextEpoch) {
                ready = false;
                boolean reinitialized = initialize();
                if (!reinitialized && onContextReinitFailed != null) {
                    onContextReinitFailed.run();
                }
                return reinitialized;
            }
        }
        return isReady();
    }

    private void renderBatches(TrailFrameData data) {
        RenderPipeline pipeline = trailPipeline;
        if (pipeline == null) {
            return;
        }
        float vw = data.visibleWidth();
        float vh = data.visibleHeight();
        if (vw <= 0.0f || vh <= 0.0f) {
            return;
        }
        float orthoX = data.llx();
        float orthoY = data.lly();
        float orthoScaleX = 2.0f / vw;
        float orthoScaleY = 2.0f / vh;

        if (ownsHost) {
            stateTracker.invalidateLegacyUnknown();
        }
        int maxQuadsPerChunk = maxQuadsPerDraw();
        encoder.reset();
        boolean orthoRecorded = false;
        try {
            int[] allSlotTextures = data.batchSlotTexturesArray();
            int batchCount = data.batchCount();

            for (int b = 0; b < batchCount; b++) {
                int orderStart = data.batchOrderStart(b);
                int orderEnd = orderStart + data.batchOrderCount(b);
                int batchQuads = countWrittenQuads(data, orderStart, orderEnd);
                if (batchQuads <= 0) {
                    continue;
                }

                int slotOffset = data.batchSlotOffset(b);
                int slotCount = Math.min(data.batchSlotCount(b), maxTextureSlots);
                BlendMode blendMode = resolveBlendMode(data.batchBlendSrc(b), data.batchBlendDst(b));

                for (int s = 0; s < slotCount; s++) {
                    int tex = allSlotTextures[slotOffset + s];
                    slotTexScratch[s] = tex > 0 ? tex : 0;
                }

                if (!orthoRecorded) {
                    encoder.uniform4f(pipeline, "uOrtho", orthoX, orthoY, orthoScaleX, orthoScaleY);
                    orthoRecorded = true;
                }

                recordBatchChunked(pipeline, data, orderStart, orderEnd, blendMode, slotCount, maxQuadsPerChunk);
            }

            if (!encoder.isEmpty()) {
                CommandSegment segment = encoder.seal();
                replaySession.executeSegment(segment);
            }
        } finally {
            pendingData = null;
            encoder.reset();
            replaySession.ensureLegacy();
        }
    }

    private void recordBatchChunked(RenderPipeline pipeline, TrailFrameData data, int orderStart, int orderEnd,
                                    BlendMode blendMode, int slotCount, int maxQuadsPerChunk) {
        int curOrder = orderStart;
        int skipInCurOrder = 0;

        while (curOrder < orderEnd) {
            int remainingInCur = data.orderedWrittenQuads(curOrder) - skipInCurOrder;
            if (remainingInCur <= 0) {
                curOrder++;
                skipInCurOrder = 0;
                continue;
            }

            int chunkQuads = 0;
            int scanOrder = curOrder;
            int scanSkip = skipInCurOrder;
            while (scanOrder < orderEnd && chunkQuads < maxQuadsPerChunk) {
                int avail = data.orderedWrittenQuads(scanOrder) - scanSkip;
                if (avail <= 0) {
                    scanOrder++;
                    scanSkip = 0;
                    continue;
                }
                int take = Math.min(avail, maxQuadsPerChunk - chunkQuads);
                chunkQuads += take;
                if (take == avail) {
                    scanOrder++;
                    scanSkip = 0;
                } else {
                    scanSkip += take;
                }
            }

            if (chunkQuads <= 0) {
                break;
            }

            pendingData = data;
            pendingOrderStart = curOrder;
            pendingOrderEnd = orderEnd;
            pendingFirstOrderSkipQuads = skipInCurOrder;
            pendingChunkQuads = chunkQuads;

            try {
                encoder.drawQuads(pipeline, blendMode, slotTexScratch, slotCount, chunkQuads, chunkWriter);
            } finally {
                pendingData = null;
            }

            curOrder = scanOrder;
            skipInCurOrder = scanSkip;
        }
    }

    private int maxQuadsPerDraw() {
        int usableBytes = host.streamingBuffer().segmentSizeBytes() - TrailFrameData.VERTEX_STRIDE_BYTES;
        int ringCapQuads = Math.max(1, usableBytes / QUAD_BYTES);
        return Math.min(MAX_QUADS_PER_DRAW, ringCapQuads);
    }

    private void writeChunkVertices(ByteBuffer dst, int dstOffset) {
        TrailFrameData data = pendingData;
        if (data == null) {
            return;
        }
        int[] src = data.vertexWordsArray();
        int remainingQuads = pendingChunkQuads;
        int curOrder = pendingOrderStart;
        int skipQuads = pendingFirstOrderSkipQuads;

        IntBuffer intDst = dst.duplicate().order(ByteOrder.nativeOrder())
                .position(dstOffset)
                .limit(dstOffset + remainingQuads * TrailFrameData.QUAD_WORDS * Integer.BYTES)
                .asIntBuffer();

        while (remainingQuads > 0 && curOrder < pendingOrderEnd) {
            int availQuads = data.orderedWrittenQuads(curOrder) - skipQuads;
            if (availQuads > 0) {
                int takeQuads = Math.min(availQuads, remainingQuads);
                int srcWordOffset = (data.orderedQuadBase(curOrder) + skipQuads) * TrailFrameData.QUAD_WORDS;
                intDst.put(src, srcWordOffset, takeQuads * TrailFrameData.QUAD_WORDS);
                remainingQuads -= takeQuads;
            }
            curOrder++;
            skipQuads = 0;
        }
    }

    private static int countWrittenQuads(TrailFrameData data, int orderStart, int orderEnd) {
        int total = 0;
        for (int o = orderStart; o < orderEnd; o++) {
            total += data.orderedWrittenQuads(o);
        }
        return total;
    }

    private static RenderPipelineDescriptor buildTrailPipelineDescriptor(int slotCount) {
        List<String> samplerUniforms = new ArrayList<>(slotCount);
        for (int i = 0; i < slotCount; i++) {
            samplerUniforms.add("uTex" + i);
        }
        ShaderSource shader = new ShaderSource(
                "magic-trail-slotted-" + slotCount,
                TrailShaderSources.TRAIL_VERT,
                TrailShaderSources.buildSlottedFrag(slotCount),
                samplerUniforms,
                TRAIL_FRAG_OUTPUTS
        );
        return RenderPipelineDescriptor.builder("magic-trail-slotted-" + slotCount)
                .shader(shader)
                .vertexLayout(TRAIL_VERTEX_LAYOUT)
                .primitiveMode(GL11.GL_TRIANGLES)
                .verticesPerInstance(4)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .stencilMode(StencilMode.INHERIT)
                .alphaTestMode(AlphaTestMode.INHERIT)
                .textureSlotCount(slotCount)
                .texSlotAttributeByteOffset(-1)
                .build();
    }

    private BlendMode resolveBlendMode(int blendSrc, int blendDst) {
        if (blendSrc == GL11.GL_SRC_ALPHA && blendDst == GL11.GL_ONE_MINUS_SRC_ALPHA) {
            return BlendMode.ALPHA;
        }
        if (blendSrc == GL11.GL_SRC_ALPHA && blendDst == GL11.GL_ONE) {
            return BlendMode.ADDITIVE;
        }
        if (blendSrc == GL11.GL_ONE && blendDst == GL11.GL_ONE_MINUS_SRC_ALPHA) {
            return BlendMode.PREMULTIPLIED_ALPHA;
        }
        BlendMode cached = cachedBlendMode;
        if (cached != null && cachedBlendSrc == blendSrc && cachedBlendDst == blendDst) {
            return cached;
        }
        cachedBlendSrc = blendSrc;
        cachedBlendDst = blendDst;
        BlendMode created = BlendMode.of(blendSrc, blendDst);
        cachedBlendMode = created;
        return created;
    }

    private void logFailureOnce(String message) {
        if (!loggedInitFailure) {
            loggedInitFailure = true;
            LOGGER.warn(message);
        }
    }

    private void logFailureOnce(String message, Throwable failure) {
        if (!loggedInitFailure) {
            loggedInitFailure = true;
            LOGGER.warn(message, failure);
        }
    }

}
