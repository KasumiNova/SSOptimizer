package github.kasuminova.ssoptimizer.common.render.engine;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.flare2d.parallel.CommandEncoderPool;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlStateTracker;
import github.kasuminova.flare2d.state.StencilMode;
import github.kasuminova.flare2d.bridge.opengl.batch.LegacyFixedFunctionDraw;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.flare2d.bridge.opengl.state.RenderExecutionState;
import github.kasuminova.flare2d.bridge.opengl.state.SimulatedGlState;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CollectedBatch;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CoreGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CoreInstance;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.EngineGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.GlowGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.GlowInstance;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.StripGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.StripInstance;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL41;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.ObjIntConsumer;

public final class EngineNativeExecutor {
    public static final EngineNativeExecutor INSTANCE = new EngineNativeExecutor();

    private static final Logger LOGGER = Logger.getLogger(EngineNativeExecutor.class);
    private static final BlendMode ENGINE_BLEND = BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
    private static final CommandEncoderPool ENCODER_POOL = new CommandEncoderPool();

    static final int MAX_STRIP_INSTANCES_PER_CHUNK = 65535 / EngineInstanceCollector.STRIP_VERTICES;
    static final int MAX_CORE_INSTANCES_PER_CHUNK = 65535 / EngineInstanceCollector.CORE_VERTICES;
    static final int MAX_GLOW_INSTANCES_PER_CHUNK = 65535 / EngineInstanceCollector.GLOW_VERTICES;

    private static final String VERTEX_SHADER_SOURCE = """
            #version 330 compatibility
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUv;
            layout(location = 2) in vec4 aColor;

            out vec2 vUv;
            out vec4 vColor;

            void main() {
                gl_Position = gl_ModelViewProjectionMatrix * vec4(aPos, 0.0, 1.0);
                vUv = aUv;
                vColor = aColor;
            }
            """;

    private static final String FRAGMENT_SHADER_SOURCE = """
            #version 330 compatibility
            uniform sampler2D uTex;

            in vec2 vUv;
            in vec4 vColor;

            out vec4 fragColor;

            void main() {
                fragColor = texture(uTex, vUv) * vColor;
            }
            """;

    private static final VertexLayout ENGINE_VERTEX_LAYOUT = VertexLayout.builder(EngineInstanceCollector.VERTEX_BYTES)
            .floatAttribute(0, 2, 0, 0)
            .floatAttribute(1, 2, 8, 0)
            .attribute(2, 4, GL11.GL_UNSIGNED_BYTE, true, 16, 0)
            .build();

    private record ModernResources(
            Object contextToken,
            int contextEpoch,
            RenderPipeline pipeline,
            int stripEbo,
            int coreEbo
    ) {
    }

    private FlareGlHost host;
    private RenderPipeline enginePipeline;

    private Object contextToken;
    private int contextEpoch;
    private boolean resourcesInitialized;
    private boolean modernPipelineAvailable;

    private int stripEbo;
    private int coreEbo;
    private int fixedBoundTex;
    private int fixedBoundEbo;

    private volatile ModernResources readyResources;

    private final StreamingRingBuffer.BufferWriter batchVertexWriter = this::writePendingBatchVertices;
    private final StreamingRingBuffer.BufferWriter stripChunkWriter = this::writePendingStripChunk;
    private final StreamingRingBuffer.BufferWriter coreChunkWriter = this::writePendingCoreChunk;
    private final StreamingRingBuffer.BufferWriter glowChunkWriter = this::writePendingGlowChunk;

    private CollectedBatch pendingBatch;
    private List<StripInstance> pendingStripList;
    private List<CoreInstance> pendingCoreList;
    private List<GlowInstance> pendingGlowList;
    private int pendingChunkStart;
    private int pendingChunkCount;

    private EngineNativeExecutor() {
        BridgeSupport.registerContextRecreatedListener(this::onContextRecreated);
    }

    private void onContextRecreated() {
        readyResources = null;
    }

    /**
     * 渲染线程完成现代管线初始化且当前录制状态兼容时，在调用线程原地编码为 {@link CommandSegment} 并提交。
     * 未就绪或存在外部着色器等不兼容状态时返回 {@code false}，由调用方改走渲染线程回退命令。
     */
    boolean trySubmitModernSegment(final CollectedBatch batch) {
        if (batch == null || batch.isEmpty() || BridgeSupport.isCompilingDisplayList()) {
            return false;
        }
        final ModernResources res = readyResources;
        final FlareGlHost flareHost = BridgeSupport.flareHost();
        if (res == null
                || res.contextToken() != BridgeSupport.mainGlContextToken()
                || res.contextEpoch() != flareHost.contextEpoch()) {
            return false;
        }
        if (!canRecordModernSegment()) {
            return false;
        }
        final int ringSegmentBytes = flareHost.streamingBuffer().segmentSizeBytes();
        final CommandSegment segment = encodeBatchToSegment(
                batch, res.pipeline(), res.stripEbo(), res.coreEbo(), ringSegmentBytes);
        if (segment == null) {
            return true;
        }
        try {
            BridgeSupport.submitCommandSegment(segment);
        } catch (RuntimeException | Error e) {
            segment.release();
            throw e;
        }
        return true;
    }

    private static boolean canRecordModernSegment() {
        final SimulatedGlState sim = BridgeSupport.simulatedState();
        final Integer program = sim.getInteger(GL20.GL_CURRENT_PROGRAM);
        if (program == null || program != 0) {
            return false;
        }
        final Integer programPipeline = sim.getInteger(GL41.GL_PROGRAM_PIPELINE_BINDING);
        if (BridgeSupport.isRecordingSecondarySlice()) {
            if (programPipeline != null && programPipeline != 0) {
                return false;
            }
            if (Boolean.TRUE.equals(sim.getBoolean(GL11.GL_ALPHA_TEST))) {
                return false;
            }
            return !Boolean.TRUE.equals(sim.getBoolean(GL11.GL_FOG));
        }
        if (programPipeline == null || programPipeline != 0) {
            return false;
        }
        if (!Boolean.FALSE.equals(sim.getBoolean(GL11.GL_ALPHA_TEST))) {
            return false;
        }
        return Boolean.FALSE.equals(sim.getBoolean(GL11.GL_FOG));
    }

    public void execute(final CollectedBatch batch) {
        final FlareGlHost flareHost = ensureHost();
        final Object currentContext = BridgeSupport.mainGlContextToken();
        final int currentEpoch = flareHost.contextEpoch();
        if (contextToken != currentContext || contextEpoch != currentEpoch) {
            resetForContextRecreated();
            contextToken = currentContext;
            contextEpoch = currentEpoch;
        }
        final GlStateTracker tracker = flareHost.stateTracker();
        tracker.ensureLegacy();
        if (BridgeSupport.isCompilingDisplayList()) {
            compileDraw(batch);
            return;
        }
        final int totalVertices = EngineInstanceCollector.totalVertexCount(batch);
        if (totalVertices <= 0) {
            return;
        }

        final RenderExecutionState execState = BridgeSupport.executionState();
        ensureResourcesInitialized(flareHost, tracker);

        if (canUseModernPipeline(
                modernPipelineAvailable,
                execState.isProgramBlocking(),
                execState.programPipeline(),
                execState.isAlphaTestEnabled(),
                execState.isFogEnabled(),
                execState.isTexEnvDefault(),
                execState.isTextureMatrixIdentity())) {
            executeModern(batch, flareHost);
        } else {
            executeFixedFunction(batch, totalVertices, flareHost, tracker);
        }
    }

    private static boolean canUseModernPipeline(final boolean modernPipelineAvailable,
                                                final boolean programBlocking,
                                                final int programPipeline,
                                                final boolean alphaTestEnabled,
                                                final boolean fogEnabled,
                                                final boolean texEnvDefault,
                                                final boolean textureMatrixIdentity) {
        return modernPipelineAvailable
                && !programBlocking
                && programPipeline == 0
                && !alphaTestEnabled
                && !fogEnabled
                && texEnvDefault
                && textureMatrixIdentity;
    }

    private FlareGlHost ensureHost() {
        if (host == null) {
            host = BridgeSupport.flareHost();
        }
        return host;
    }

    private void resetForContextRecreated() {
        readyResources = null;
        stripEbo = 0;
        coreEbo = 0;
        resourcesInitialized = false;
        modernPipelineAvailable = false;
        if (enginePipeline != null) {
            enginePipeline.onContextRecreated();
        }
    }

    private void ensureResourcesInitialized(final FlareGlHost flareHost, final GlStateTracker tracker) {
        if (resourcesInitialized) {
            return;
        }
        final GlCapabilitiesProfile caps = flareHost.capabilities();
        final GlBackend backend = flareHost.backend();
        final StreamingRingBuffer sharedRing = flareHost.streamingBuffer();
        try {
            tracker.setModernVao(0);
            stripEbo = createStaticEbo(backend, tracker, buildStripIndexBuffer(MAX_STRIP_INSTANCES_PER_CHUNK));
            coreEbo = createStaticEbo(backend, tracker, buildCoreIndexBuffer(MAX_CORE_INSTANCES_PER_CHUNK));

            tracker.captureLegacyArrayBufferIfUnknown();
            final int vboId = sharedRing.ensureInitialized();
            if (sharedRing.lastUploadBoundArrayBuffer()) {
                tracker.onModernArrayBufferBound(vboId);
            }

            if (caps.gl33() && !BridgeSupport.driverProfile().isWindowsIntel()) {
                initModernPipeline(flareHost, vboId);
            }
            if (modernPipelineAvailable) {
                readyResources = new ModernResources(contextToken, contextEpoch, enginePipeline, stripEbo, coreEbo);
            }
            resourcesInitialized = true;
        } catch (RuntimeException | Error e) {
            readyResources = null;
            deleteBufferQuietly(backend, stripEbo);
            deleteBufferQuietly(backend, coreEbo);
            stripEbo = 0;
            coreEbo = 0;
            throw e;
        } finally {
            tracker.ensureLegacy();
        }
    }

    private void initModernPipeline(final FlareGlHost flareHost, final int vboId) {
        if (enginePipeline == null) {
            enginePipeline = flareHost.registerPipeline(buildEnginePipelineDescriptor());
        }
        try {
            flareHost.replaySession().preparePipeline(enginePipeline, vboId, 0L);
            modernPipelineAvailable = true;
        } catch (RuntimeException e) {
            modernPipelineAvailable = false;
            LOGGER.warn("[SSOptimizer] 引擎现代着色器初始化失败，回退至固定管线路径", e);
        } catch (Error e) {
            modernPipelineAvailable = false;
            throw e;
        }
    }

    private static RenderPipelineDescriptor buildEnginePipelineDescriptor() {
        return RenderPipelineDescriptor.builder("engine_batch")
                .shader(new ShaderSource("engine_batch", VERTEX_SHADER_SOURCE, FRAGMENT_SHADER_SOURCE, List.of("uTex")))
                .vertexLayout(ENGINE_VERTEX_LAYOUT)
                .primitiveMode(GL11.GL_TRIANGLES)
                .verticesPerInstance(1)
                .blendMode(ENGINE_BLEND)
                .stencilMode(StencilMode.INHERIT)
                .alphaTestMode(AlphaTestMode.INHERIT)
                .textureSlotCount(1)
                .build();
    }

    private static int createStaticEbo(final GlBackend backend,
                                       final GlStateTracker tracker,
                                       final ByteBuffer indices) {
        final int ebo = backend.createBuffer();
        tracker.captureLegacyVao0ElementArrayBufferIfUnknown();
        backend.bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ebo);
        tracker.onModernVao0ElementArrayBufferBound(ebo);
        backend.bufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, indices.remaining(), GL15.GL_STATIC_DRAW);
        backend.bufferSubData(GL15.GL_ELEMENT_ARRAY_BUFFER, 0L, indices);
        return ebo;
    }

    private static void deleteBufferQuietly(final GlBackend backend, final int buffer) {
        if (buffer != 0) {
            backend.deleteBuffer(buffer);
        }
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

    private static CommandSegment encodeBatchToSegment(final CollectedBatch batch,
                                                       final RenderPipeline pipeline,
                                                       final int stripEboId,
                                                       final int coreEboId,
                                                       final int ringSegmentBytes) {
        final int maxStripChunk = Math.min(MAX_STRIP_INSTANCES_PER_CHUNK,
                maxInstancesForRingSegment(ringSegmentBytes, EngineInstanceCollector.STRIP_VERTICES));
        final int maxCoreChunk = Math.min(MAX_CORE_INSTANCES_PER_CHUNK,
                maxInstancesForRingSegment(ringSegmentBytes, EngineInstanceCollector.CORE_VERTICES));
        final CommandEncoder encoder = ENCODER_POOL.acquire();
        try {
            for (int g = 0; g < batch.strips.size(); g++) {
                final StripGroup group = batch.strips.get(g);
                final List<StripInstance> instances = group.instances();
                final int count = instances.size();
                for (int start = 0; start < count; start += maxStripChunk) {
                    final int chunk = Math.min(count - start, maxStripChunk);
                    final int chunkStart = start;
                    encoder.drawIndexed(
                            pipeline,
                            ENGINE_BLEND,
                            group.textureId(),
                            stripEboId,
                            chunk * EngineInstanceCollector.STRIP_INDICES,
                            GL11.GL_UNSIGNED_SHORT,
                            0L,
                            chunk * EngineInstanceCollector.STRIP_VERTICES,
                            (dst, dstOffset) -> writeStripRange(instances, chunkStart, chunk, dst, dstOffset)
                    );
                }
            }
            for (int g = 0; g < batch.cores.size(); g++) {
                final CoreGroup group = batch.cores.get(g);
                final List<CoreInstance> instances = group.instances();
                final int count = instances.size();
                for (int start = 0; start < count; start += maxCoreChunk) {
                    final int chunk = Math.min(count - start, maxCoreChunk);
                    final int chunkStart = start;
                    encoder.drawIndexed(
                            pipeline,
                            ENGINE_BLEND,
                            group.textureId(),
                            coreEboId,
                            chunk * EngineInstanceCollector.CORE_INDICES,
                            GL11.GL_UNSIGNED_SHORT,
                            0L,
                            chunk * EngineInstanceCollector.CORE_VERTICES,
                            (dst, dstOffset) -> writeCoreRange(instances, chunkStart, chunk, dst, dstOffset)
                    );
                }
            }
            for (int g = 0; g < batch.glows.size(); g++) {
                final GlowGroup group = batch.glows.get(g);
                final List<GlowInstance> instances = group.instances();
                final int count = instances.size();
                if (count <= 0) {
                    continue;
                }
                encoder.drawQuads(
                        pipeline,
                        ENGINE_BLEND,
                        group.textureId(),
                        count,
                        (dst, dstOffset) -> writeGlowRange(instances, 0, count, dst, dstOffset)
                );
            }
            if (encoder.isEmpty()) {
                ENCODER_POOL.releaseUnused(encoder);
                return null;
            }
            return ENCODER_POOL.sealToPool(encoder);
        } catch (RuntimeException | Error e) {
            if (!encoder.isSealed()) {
                ENCODER_POOL.releaseUnused(encoder);
            }
            throw e;
        }
    }

    private static int maxInstancesForRingSegment(final int ringSegmentBytes, final int verticesPerInstance) {
        final int instanceBytes = verticesPerInstance * EngineInstanceCollector.VERTEX_BYTES;
        final int usableBytes = Math.max(instanceBytes, ringSegmentBytes - EngineInstanceCollector.VERTEX_BYTES);
        return Math.max(1, usableBytes / instanceBytes);
    }

    private static void writeStripRange(final List<StripInstance> instances,
                                        final int start,
                                        final int count,
                                        final ByteBuffer dst,
                                        final int dstOffset) {
        int pos = dstOffset;
        final int end = start + count;
        for (int i = start; i < end; i++) {
            pos = EngineInstanceCollector.writeStripVertices(instances.get(i), dst, pos);
        }
    }

    private static void writeCoreRange(final List<CoreInstance> instances,
                                       final int start,
                                       final int count,
                                       final ByteBuffer dst,
                                       final int dstOffset) {
        int pos = dstOffset;
        final int end = start + count;
        for (int i = start; i < end; i++) {
            pos = EngineInstanceCollector.writeCoreVertices(instances.get(i), dst, pos);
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

    private void executeModern(final CollectedBatch batch, final FlareGlHost flareHost) {
        final int ringSegmentBytes = flareHost.streamingBuffer().segmentSizeBytes();
        final CommandSegment segment = encodeBatchToSegment(
                batch, enginePipeline, stripEbo, coreEbo, ringSegmentBytes);
        if (segment == null) {
            return;
        }
        try {
            flareHost.execute(segment);
        } finally {
            GlDispatch.onExternalGlStateChange();
        }
    }

    private void executeFixedFunction(final CollectedBatch batch,
                                      final int totalVertices,
                                      final FlareGlHost flareHost,
                                      final GlStateTracker tracker) {
        final GlBackend backend = flareHost.backend();
        final StreamingRingBuffer sharedRing = flareHost.streamingBuffer();
        final int totalBytes = totalVertices * EngineInstanceCollector.VERTEX_BYTES;
        final int maxSingleWriteBytes = sharedRing.segmentSizeBytes() - EngineInstanceCollector.VERTEX_BYTES;
        try {
            final int sharedGlowEbo = resolveSharedGlowEbo(flareHost, batch);

            tracker.setModernVao(0);
            tracker.setModernActiveTextureUnit(GL13.GL_TEXTURE0);
            tracker.setModernTexture2dEnabled(0, true);
            tracker.setModernBlend(ENGINE_BLEND);

            LegacyFixedFunctionDraw.pushAttrib(GL11.GL_CURRENT_BIT);
            try {
                LegacyFixedFunctionDraw.pushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
                try {
                    LegacyFixedFunctionDraw.clientActiveTexture(GL13.GL_TEXTURE0);
                    LegacyFixedFunctionDraw.enableTexturedColorVertexArrays();

                    if (totalBytes <= maxSingleWriteBytes) {
                        final RingSlice slice = writeBatchSlice(batch, totalBytes, sharedRing, tracker);
                        if (!sharedRing.lastUploadBoundArrayBuffer()) {
                            backend.bindBuffer(GL15.GL_ARRAY_BUFFER, slice.bufferId());
                            tracker.onModernArrayBufferBound(slice.bufferId());
                        }
                        fixedBoundTex = -1;
                        fixedBoundEbo = 0;
                        int vertexCursor = 0;
                        vertexCursor = drawFixedStageGroups(batch.strips, stripEbo,
                                EngineInstanceCollector.STRIP_VERTICES, EngineInstanceCollector.STRIP_INDICES,
                                MAX_STRIP_INSTANCES_PER_CHUNK, slice, vertexCursor, backend, tracker);
                        vertexCursor = drawFixedStageGroups(batch.cores, coreEbo,
                                EngineInstanceCollector.CORE_VERTICES, EngineInstanceCollector.CORE_INDICES,
                                MAX_CORE_INSTANCES_PER_CHUNK, slice, vertexCursor, backend, tracker);
                        if (sharedGlowEbo != 0) {
                            drawFixedStageGroups(batch.glows, sharedGlowEbo,
                                    EngineInstanceCollector.GLOW_VERTICES, EngineInstanceCollector.GLOW_INDICES,
                                    MAX_GLOW_INSTANCES_PER_CHUNK, slice, vertexCursor, backend, tracker);
                        }
                    } else {
                        drawFixedOversized(batch, sharedRing, sharedGlowEbo, backend, tracker);
                    }
                } finally {
                    LegacyFixedFunctionDraw.popClientAttrib();
                }
            } finally {
                LegacyFixedFunctionDraw.popAttrib();
            }
        } finally {
            try {
                tracker.ensureLegacy();
            } finally {
                GlDispatch.onExternalGlStateChange();
            }
        }
    }

    private static int resolveSharedGlowEbo(final FlareGlHost flareHost, final CollectedBatch batch) {
        int maxGlows = 0;
        for (int i = 0; i < batch.glows.size(); i++) {
            final int count = batch.glows.get(i).instanceCount();
            if (count > maxGlows) {
                maxGlows = count;
            }
        }
        if (maxGlows <= 0) {
            return 0;
        }
        return flareHost.sharedQuadEbo(Math.min(maxGlows, MAX_GLOW_INSTANCES_PER_CHUNK));
    }

    private int drawFixedStageGroups(final List<? extends EngineGroup> groups,
                                     final int stageEbo,
                                     final int vertsPerInstance,
                                     final int indicesPerInstance,
                                     final int maxPerChunk,
                                     final RingSlice slice,
                                     int vertexCursor,
                                     final GlBackend backend,
                                     final GlStateTracker tracker) {
        for (int g = 0; g < groups.size(); g++) {
            final EngineGroup group = groups.get(g);
            final int count = group.instanceCount();
            if (count <= 0) {
                continue;
            }
            final int textureId = group.textureId();
            if (fixedBoundTex != textureId) {
                tracker.captureLegacyTexture2dIfUnknown(0);
                backend.bindTexture2d(textureId);
                tracker.onModernTexture2dBound(0, textureId);
                fixedBoundTex = textureId;
            }
            if (fixedBoundEbo != stageEbo) {
                tracker.captureLegacyVao0ElementArrayBufferIfUnknown();
                backend.bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, stageEbo);
                tracker.onModernVao0ElementArrayBufferBound(stageEbo);
                fixedBoundEbo = stageEbo;
            }
            int done = 0;
            while (done < count) {
                final int chunk = Math.min(count - done, maxPerChunk);
                final long byteOffset = slice.byteOffset()
                        + (long) (vertexCursor + done * vertsPerInstance) * EngineInstanceCollector.VERTEX_BYTES;
                drawFixedChunk(backend, byteOffset, chunk * indicesPerInstance);
                done += chunk;
            }
            vertexCursor += count * vertsPerInstance;
        }
        return vertexCursor;
    }

    private void drawFixedOversized(final CollectedBatch batch,
                                    final StreamingRingBuffer sharedRing,
                                    final int sharedGlowEbo,
                                    final GlBackend backend,
                                    final GlStateTracker tracker) {
        final int ringSegmentBytes = sharedRing.segmentSizeBytes();
        final int maxStripChunk = Math.min(MAX_STRIP_INSTANCES_PER_CHUNK,
                maxInstancesForRingSegment(ringSegmentBytes, EngineInstanceCollector.STRIP_VERTICES));
        final int maxCoreChunk = Math.min(MAX_CORE_INSTANCES_PER_CHUNK,
                maxInstancesForRingSegment(ringSegmentBytes, EngineInstanceCollector.CORE_VERTICES));
        final int maxGlowChunk = Math.min(MAX_GLOW_INSTANCES_PER_CHUNK,
                maxInstancesForRingSegment(ringSegmentBytes, EngineInstanceCollector.GLOW_VERTICES));

        int boundTex = -1;
        int boundEbo = 0;
        int boundVbo = 0;

        for (int g = 0; g < batch.strips.size(); g++) {
            final StripGroup group = batch.strips.get(g);
            final List<StripInstance> instances = group.instances();
            final int count = instances.size();
            if (count <= 0) {
                continue;
            }
            if (boundTex != group.textureId()) {
                tracker.captureLegacyTexture2dIfUnknown(0);
                backend.bindTexture2d(group.textureId());
                tracker.onModernTexture2dBound(0, group.textureId());
                boundTex = group.textureId();
            }
            if (boundEbo != stripEbo) {
                tracker.captureLegacyVao0ElementArrayBufferIfUnknown();
                backend.bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, stripEbo);
                tracker.onModernVao0ElementArrayBufferBound(stripEbo);
                boundEbo = stripEbo;
            }
            int done = 0;
            while (done < count) {
                final int chunk = Math.min(count - done, maxStripChunk);
                final RingSlice slice = writeStripChunkSlice(instances, done, chunk, sharedRing, tracker);
                boundVbo = ensureFixedArrayBufferBound(sharedRing, backend, tracker, slice.bufferId(), boundVbo);
                drawFixedChunk(backend, slice.byteOffset(), chunk * EngineInstanceCollector.STRIP_INDICES);
                done += chunk;
            }
        }
        for (int g = 0; g < batch.cores.size(); g++) {
            final CoreGroup group = batch.cores.get(g);
            final List<CoreInstance> instances = group.instances();
            final int count = instances.size();
            if (count <= 0) {
                continue;
            }
            if (boundTex != group.textureId()) {
                tracker.captureLegacyTexture2dIfUnknown(0);
                backend.bindTexture2d(group.textureId());
                tracker.onModernTexture2dBound(0, group.textureId());
                boundTex = group.textureId();
            }
            if (boundEbo != coreEbo) {
                tracker.captureLegacyVao0ElementArrayBufferIfUnknown();
                backend.bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, coreEbo);
                tracker.onModernVao0ElementArrayBufferBound(coreEbo);
                boundEbo = coreEbo;
            }
            int done = 0;
            while (done < count) {
                final int chunk = Math.min(count - done, maxCoreChunk);
                final RingSlice slice = writeCoreChunkSlice(instances, done, chunk, sharedRing, tracker);
                boundVbo = ensureFixedArrayBufferBound(sharedRing, backend, tracker, slice.bufferId(), boundVbo);
                drawFixedChunk(backend, slice.byteOffset(), chunk * EngineInstanceCollector.CORE_INDICES);
                done += chunk;
            }
        }
        if (sharedGlowEbo == 0) {
            return;
        }
        for (int g = 0; g < batch.glows.size(); g++) {
            final GlowGroup group = batch.glows.get(g);
            final List<GlowInstance> instances = group.instances();
            final int count = instances.size();
            if (count <= 0) {
                continue;
            }
            if (boundTex != group.textureId()) {
                tracker.captureLegacyTexture2dIfUnknown(0);
                backend.bindTexture2d(group.textureId());
                tracker.onModernTexture2dBound(0, group.textureId());
                boundTex = group.textureId();
            }
            if (boundEbo != sharedGlowEbo) {
                tracker.captureLegacyVao0ElementArrayBufferIfUnknown();
                backend.bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, sharedGlowEbo);
                tracker.onModernVao0ElementArrayBufferBound(sharedGlowEbo);
                boundEbo = sharedGlowEbo;
            }
            int done = 0;
            while (done < count) {
                final int chunk = Math.min(count - done, maxGlowChunk);
                final RingSlice slice = writeGlowChunkSlice(instances, done, chunk, sharedRing, tracker);
                boundVbo = ensureFixedArrayBufferBound(sharedRing, backend, tracker, slice.bufferId(), boundVbo);
                drawFixedChunk(backend, slice.byteOffset(), chunk * EngineInstanceCollector.GLOW_INDICES);
                done += chunk;
            }
        }
    }

    private static int ensureFixedArrayBufferBound(final StreamingRingBuffer sharedRing,
                                                   final GlBackend backend,
                                                   final GlStateTracker tracker,
                                                   final int bufferId,
                                                   final int currentBoundVbo) {
        if (sharedRing.lastUploadBoundArrayBuffer()) {
            return bufferId;
        }
        if (currentBoundVbo != bufferId) {
            backend.bindBuffer(GL15.GL_ARRAY_BUFFER, bufferId);
            tracker.onModernArrayBufferBound(bufferId);
        }
        return bufferId;
    }

    private static void drawFixedChunk(final GlBackend backend, final long byteOffset, final int indexCount) {
        LegacyFixedFunctionDraw.setInterleavedPos2Uv2Color4Pointers(EngineInstanceCollector.VERTEX_BYTES, byteOffset);
        backend.drawElements(GL11.GL_TRIANGLES, indexCount, GL11.GL_UNSIGNED_SHORT, 0L);
    }

    private RingSlice writeBatchSlice(final CollectedBatch batch,
                                      final int totalBytes,
                                      final StreamingRingBuffer sharedRing,
                                      final GlStateTracker tracker) {
        pendingBatch = batch;
        try {
            tracker.captureLegacyArrayBufferIfUnknown();
            final RingSlice slice = sharedRing.write(
                    totalBytes, EngineInstanceCollector.VERTEX_BYTES, batchVertexWriter);
            if (sharedRing.lastUploadBoundArrayBuffer()) {
                tracker.onModernArrayBufferBound(slice.bufferId());
            }
            return slice;
        } finally {
            pendingBatch = null;
        }
    }

    private void writePendingBatchVertices(final ByteBuffer dst, final int dstOffset) {
        EngineInstanceCollector.writeBatchVertices(pendingBatch, dst, dstOffset);
    }

    private RingSlice writeStripChunkSlice(final List<StripInstance> instances,
                                           final int start,
                                           final int count,
                                           final StreamingRingBuffer sharedRing,
                                           final GlStateTracker tracker) {
        pendingStripList = instances;
        pendingChunkStart = start;
        pendingChunkCount = count;
        try {
            tracker.captureLegacyArrayBufferIfUnknown();
            final int bytes = count * EngineInstanceCollector.STRIP_VERTICES * EngineInstanceCollector.VERTEX_BYTES;
            final RingSlice slice = sharedRing.write(
                    bytes, EngineInstanceCollector.VERTEX_BYTES, stripChunkWriter);
            if (sharedRing.lastUploadBoundArrayBuffer()) {
                tracker.onModernArrayBufferBound(slice.bufferId());
            }
            return slice;
        } finally {
            pendingStripList = null;
        }
    }

    private void writePendingStripChunk(final ByteBuffer dst, final int dstOffset) {
        writeStripRange(pendingStripList, pendingChunkStart, pendingChunkCount, dst, dstOffset);
    }

    private RingSlice writeCoreChunkSlice(final List<CoreInstance> instances,
                                          final int start,
                                          final int count,
                                          final StreamingRingBuffer sharedRing,
                                          final GlStateTracker tracker) {
        pendingCoreList = instances;
        pendingChunkStart = start;
        pendingChunkCount = count;
        try {
            tracker.captureLegacyArrayBufferIfUnknown();
            final int bytes = count * EngineInstanceCollector.CORE_VERTICES * EngineInstanceCollector.VERTEX_BYTES;
            final RingSlice slice = sharedRing.write(
                    bytes, EngineInstanceCollector.VERTEX_BYTES, coreChunkWriter);
            if (sharedRing.lastUploadBoundArrayBuffer()) {
                tracker.onModernArrayBufferBound(slice.bufferId());
            }
            return slice;
        } finally {
            pendingCoreList = null;
        }
    }

    private void writePendingCoreChunk(final ByteBuffer dst, final int dstOffset) {
        writeCoreRange(pendingCoreList, pendingChunkStart, pendingChunkCount, dst, dstOffset);
    }

    private RingSlice writeGlowChunkSlice(final List<GlowInstance> instances,
                                          final int start,
                                          final int count,
                                          final StreamingRingBuffer sharedRing,
                                          final GlStateTracker tracker) {
        pendingGlowList = instances;
        pendingChunkStart = start;
        pendingChunkCount = count;
        try {
            tracker.captureLegacyArrayBufferIfUnknown();
            final int bytes = count * EngineInstanceCollector.GLOW_VERTICES * EngineInstanceCollector.VERTEX_BYTES;
            final RingSlice slice = sharedRing.write(
                    bytes, EngineInstanceCollector.VERTEX_BYTES, glowChunkWriter);
            if (sharedRing.lastUploadBoundArrayBuffer()) {
                tracker.onModernArrayBufferBound(slice.bufferId());
            }
            return slice;
        } finally {
            pendingGlowList = null;
        }
    }

    private void writePendingGlowChunk(final ByteBuffer dst, final int dstOffset) {
        writeGlowRange(pendingGlowList, pendingChunkStart, pendingChunkCount, dst, dstOffset);
    }

    private static void compileDraw(final CollectedBatch batch) {
        final ByteBuffer quad = ByteBuffer.allocate(
                        EngineInstanceCollector.STRIP_VERTICES * EngineInstanceCollector.VERTEX_BYTES)
                .order(ByteOrder.nativeOrder());
        final ByteBuffer order = ByteBuffer.allocate(EngineInstanceCollector.STRIP_INDICES * Short.BYTES)
                .order(ByteOrder.nativeOrder());
        final int unit = LegacyFixedFunctionDraw.getClientActiveTexture();
        final int attribMask = GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_TEXTURE_BIT | GL11.GL_CURRENT_BIT;
        LegacyFixedFunctionDraw.pushAttrib(attribMask);
        BridgeSupport.onExecutedPushAttrib(attribMask);
        try {
            LegacyFixedFunctionDraw.enable(GL11.GL_TEXTURE_2D);
            BridgeSupport.onExecutedEnable(GL11.GL_TEXTURE_2D);
            LegacyFixedFunctionDraw.enable(GL11.GL_BLEND);
            BridgeSupport.onExecutedEnable(GL11.GL_BLEND);
            LegacyFixedFunctionDraw.blendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
            BridgeSupport.onExecutedBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
            for (var group : batch.strips) {
                compileGroup(group.textureId(), group.instances(), EngineInstanceCollector::expandStripVertices,
                        EngineInstanceCollector::appendStripIndices, quad, order, unit);
            }
            for (var group : batch.cores) {
                compileGroup(group.textureId(), group.instances(), EngineInstanceCollector::expandCoreVertices,
                        EngineInstanceCollector::appendCoreIndices, quad, order, unit);
            }
            for (var group : batch.glows) {
                compileGroup(group.textureId(), group.instances(), EngineInstanceCollector::expandGlowVertices,
                        EngineInstanceCollector::appendGlowIndices, quad, order, unit);
            }
        } finally {
            try {
                LegacyFixedFunctionDraw.popAttrib();
                BridgeSupport.onExecutedPopAttrib();
            } finally {
                GlDispatch.onExternalGlStateChange();
            }
        }
    }

    private static <T> void compileGroup(final int texture, final List<T> instances,
                                         final BiConsumer<T, ByteBuffer> expand,
                                         final ObjIntConsumer<ByteBuffer> writeOrder,
                                         final ByteBuffer quad, final ByteBuffer order, final int unit) {
        writeOrder.accept(order.clear(), 0);
        order.flip();
        LegacyFixedFunctionDraw.bindTexture2d(texture);
        BridgeSupport.onExecutedBindTexture(GL11.GL_TEXTURE_2D, texture);
        LegacyFixedFunctionDraw.beginTriangles();
        try {
            for (T instance : instances) {
                expand.accept(instance, quad.clear());
                LegacyFixedFunctionDraw.emitIndexedPos2Uv2Color4(
                        quad, order, EngineInstanceCollector.VERTEX_BYTES, unit);
            }
        } finally {
            LegacyFixedFunctionDraw.endPrimitive();
        }
    }
}
