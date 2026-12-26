package github.kasuminova.ssoptimizer.bridge.draw;

import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlStateTracker;
import github.kasuminova.flare2d.state.StencilMode;
import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.state.GlDispatch;
import github.kasuminova.ssoptimizer.bridge.state.RenderExecutionState;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CollectedBatch;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CoreGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CoreInstance;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.EngineGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.GlowGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.GlowInstance;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.StripGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.StripInstance;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.ARBDrawElementsBaseVertex;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GLContext;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.ObjIntConsumer;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL15.*;

public final class EngineNativeExecutor {
    public static final EngineNativeExecutor INSTANCE = new EngineNativeExecutor();

    private static final Logger LOGGER = Logger.getLogger(EngineNativeExecutor.class);
    private static final BlendMode ENGINE_BLEND = BlendMode.ofInheritingEquation(GL_SRC_ALPHA, GL_ONE);

    static final int MAX_STRIP_INSTANCES_PER_CHUNK = 65535 / EngineInstanceCollector.STRIP_VERTICES;
    static final int MAX_CORE_INSTANCES_PER_CHUNK = 65535 / EngineInstanceCollector.CORE_VERTICES;
    static final int MAX_GLOW_INSTANCES_PER_CHUNK = 65535 / EngineInstanceCollector.GLOW_VERTICES;

    private static final int RING_SEGMENTS = 3;
    // 单段按 20 字节顶点步长向下对齐到 2 MiB 以内，保证持久环形缓冲段边界与顶点索引精确对齐。
    static final int RING_SEGMENT_BYTES =
            (2 * 1024 * 1024 / EngineInstanceCollector.VERTEX_BYTES) * EngineInstanceCollector.VERTEX_BYTES;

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
            .attribute(2, 4, GL_UNSIGNED_BYTE, true, 16, 0)
            .build();

    private FlareDevice device;
    private StreamingRingBuffer vertexRingBuffer;
    private RenderPipeline enginePipeline;

    private Object contextToken;
    private int contextEpoch;
    private boolean resourcesInitialized;
    private boolean modernPipelineAvailable;
    private boolean useCoreBaseVertex;
    private boolean useArbBaseVertex;

    private int stripEbo;
    private int coreEbo;
    private int glowEbo;
    private int pipelineBoundEbo;
    private int fixedBoundTex;
    private int fixedBoundEbo;

    private final int[] singleTexScratch = new int[1];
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
    }

    public void execute(final CollectedBatch batch) {
        final FlareDevice flareDevice = ensureDevice();
        final Object currentContext = BridgeSupport.mainGlContextToken();
        final int currentEpoch = flareDevice.contextEpoch();
        if (contextToken != currentContext || contextEpoch != currentEpoch) {
            resetForContextRecreated();
            contextToken = currentContext;
            contextEpoch = currentEpoch;
        }
        final GlStateTracker tracker = flareDevice.stateTracker();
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
        calibrateLegacyTexture0IfUnknown(execState, tracker);
        ensureResourcesInitialized(flareDevice, tracker);

        if (canUseModernPipeline(
                modernPipelineAvailable,
                execState.isProgramBlocking(),
                execState.programPipeline(),
                execState.isAlphaTestEnabled(),
                execState.isFogEnabled(),
                execState.isTexEnvDefault(),
                execState.isTextureMatrixIdentity())) {
            executeModern(batch, totalVertices, flareDevice, tracker);
        } else {
            executeFixedFunction(batch, totalVertices, flareDevice, tracker);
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

    private FlareDevice ensureDevice() {
        if (device == null) {
            device = BridgeSupport.flareDevice();
            vertexRingBuffer = StreamingRingBuffer.create(
                    device.backend(),
                    this::effectiveCapabilities,
                    RING_SEGMENT_BYTES * RING_SEGMENTS,
                    RING_SEGMENTS);
        }
        return device;
    }

    private GlCapabilitiesProfile effectiveCapabilities() {
        final GlCapabilitiesProfile caps = device.capabilities();
        if (!caps.bufferStorage() || !BridgeSupport.driverProfile().avoidPersistentBufferMapping()) {
            return caps;
        }
        return new GlCapabilitiesProfile(
                caps.gl33(),
                caps.baseInstance(),
                false,
                caps.directStateAccess(),
                caps.bindlessTexture(),
                caps.maxTextureImageUnits(),
                caps.maxCombinedTextureImageUnits(),
                caps.maxAttribStackDepth(),
                caps.maxTextureStackDepth(),
                caps.vendor(),
                caps.renderer());
    }

    private void resetForContextRecreated() {
        stripEbo = 0;
        coreEbo = 0;
        glowEbo = 0;
        pipelineBoundEbo = 0;
        resourcesInitialized = false;
        modernPipelineAvailable = false;
        useCoreBaseVertex = false;
        useArbBaseVertex = false;
        if (vertexRingBuffer != null) {
            vertexRingBuffer.onContextRecreated();
        }
        if (enginePipeline != null) {
            enginePipeline.onContextRecreated();
        }
    }

    private void ensureResourcesInitialized(final FlareDevice flareDevice, final GlStateTracker tracker) {
        if (resourcesInitialized) {
            return;
        }
        final GlCapabilitiesProfile caps = flareDevice.capabilities();
        final ContextCapabilities glCaps = GLContext.getCapabilities();
        useCoreBaseVertex = glCaps != null && glCaps.OpenGL32;
        useArbBaseVertex = !useCoreBaseVertex && glCaps != null && glCaps.GL_ARB_draw_elements_base_vertex;

        final GlBackend backend = flareDevice.backend();
        try {
            tracker.setModernVao(0);
            stripEbo = createStaticEbo(backend, tracker, buildStripIndexBuffer(MAX_STRIP_INSTANCES_PER_CHUNK));
            coreEbo = createStaticEbo(backend, tracker, buildCoreIndexBuffer(MAX_CORE_INSTANCES_PER_CHUNK));
            glowEbo = createStaticEbo(backend, tracker, buildGlowIndexBuffer(MAX_GLOW_INSTANCES_PER_CHUNK));

            final int vboId = vertexRingBuffer.ensureInitialized();
            if (vertexRingBuffer.lastUploadBoundArrayBuffer()) {
                tracker.onModernArrayBufferBound(vboId);
            }

            if (caps.gl33() && !BridgeSupport.driverProfile().isWindowsIntel()) {
                initModernPipeline(flareDevice, tracker, vboId);
            }
            resourcesInitialized = true;
        } catch (RuntimeException | Error e) {
            deleteBufferQuietly(backend, stripEbo);
            deleteBufferQuietly(backend, coreEbo);
            deleteBufferQuietly(backend, glowEbo);
            stripEbo = 0;
            coreEbo = 0;
            glowEbo = 0;
            throw e;
        } finally {
            tracker.ensureLegacy();
        }
    }

    private void initModernPipeline(final FlareDevice flareDevice,
                                    final GlStateTracker tracker,
                                    final int vboId) {
        if (enginePipeline == null) {
            enginePipeline = flareDevice.registerPipeline(buildEnginePipelineDescriptor());
        }
        final int epoch = flareDevice.contextEpoch();
        try {
            enginePipeline.prepare(vboId, 0L, epoch);
            tracker.onModernProgramBound(enginePipeline.programId());
            tracker.onModernVaoBound(enginePipeline.vaoId());
            tracker.onModernArrayBufferBound(vboId);
            pipelineBoundEbo = 0;
            modernPipelineAvailable = true;
        } catch (RuntimeException e) {
            tracker.invalidateModernBindings();
            modernPipelineAvailable = false;
            LOGGER.warn("[SSOptimizer] 引擎现代着色器初始化失败，回退至固定管线路径", e);
        } catch (Error e) {
            tracker.invalidateModernBindings();
            modernPipelineAvailable = false;
            throw e;
        }
    }

    private static RenderPipelineDescriptor buildEnginePipelineDescriptor() {
        return RenderPipelineDescriptor.builder("engine_batch")
                .shader(new ShaderSource("engine_batch", VERTEX_SHADER_SOURCE, FRAGMENT_SHADER_SOURCE, List.of("uTex")))
                .vertexLayout(ENGINE_VERTEX_LAYOUT)
                .primitiveMode(GL_TRIANGLES)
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
        backend.bindBuffer(GL_ELEMENT_ARRAY_BUFFER, ebo);
        tracker.onModernVao0ElementArrayBufferBound(ebo);
        backend.bufferData(GL_ELEMENT_ARRAY_BUFFER, indices.remaining(), GL_STATIC_DRAW);
        backend.bufferSubData(GL_ELEMENT_ARRAY_BUFFER, 0L, indices);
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

    private void executeModern(final CollectedBatch batch,
                               final int totalVertices,
                               final FlareDevice flareDevice,
                               final GlStateTracker tracker) {
        final GlBackend backend = flareDevice.backend();
        final int epoch = flareDevice.contextEpoch();
        final int totalBytes = totalVertices * EngineInstanceCollector.VERTEX_BYTES;
        final boolean baseVertex = useCoreBaseVertex || useArbBaseVertex;
        try {
            if (totalBytes <= RING_SEGMENT_BYTES) {
                final RingSlice slice = writeBatchSlice(batch, totalBytes, tracker);
                if (baseVertex) {
                    prepareModernPipeline(tracker, slice.bufferId(), 0L, epoch);
                }
                int vertexCursor = 0;
                vertexCursor = drawModernStageGroups(batch.strips, stripEbo,
                        EngineInstanceCollector.STRIP_VERTICES, EngineInstanceCollector.STRIP_INDICES,
                        MAX_STRIP_INSTANCES_PER_CHUNK, slice, vertexCursor, baseVertex, epoch, backend, tracker);
                vertexCursor = drawModernStageGroups(batch.cores, coreEbo,
                        EngineInstanceCollector.CORE_VERTICES, EngineInstanceCollector.CORE_INDICES,
                        MAX_CORE_INSTANCES_PER_CHUNK, slice, vertexCursor, baseVertex, epoch, backend, tracker);
                drawModernStageGroups(batch.glows, glowEbo,
                        EngineInstanceCollector.GLOW_VERTICES, EngineInstanceCollector.GLOW_INDICES,
                        MAX_GLOW_INSTANCES_PER_CHUNK, slice, vertexCursor, baseVertex, epoch, backend, tracker);
            } else {
                drawModernOversized(batch, baseVertex, epoch, backend, tracker);
            }
        } finally {
            try {
                tracker.ensureLegacy();
            } finally {
                GlDispatch.onExternalGlStateChange();
            }
        }
    }

    private int drawModernStageGroups(final List<? extends EngineGroup> groups,
                                      final int stageEbo,
                                      final int vertsPerInstance,
                                      final int indicesPerInstance,
                                      final int maxPerChunk,
                                      final RingSlice slice,
                                      int vertexCursor,
                                      final boolean baseVertex,
                                      final int epoch,
                                      final GlBackend backend,
                                      final GlStateTracker tracker) {
        for (int g = 0; g < groups.size(); g++) {
            final EngineGroup group = groups.get(g);
            final int count = group.instanceCount();
            if (count <= 0) {
                continue;
            }
            singleTexScratch[0] = group.textureId();
            if (baseVertex) {
                tracker.enterModern(
                        enginePipeline.programId(),
                        enginePipeline.vaoId(),
                        ENGINE_BLEND,
                        StencilMode.INHERIT,
                        AlphaTestMode.INHERIT,
                        singleTexScratch,
                        1);
                bindModernPipelineEbo(backend, stageEbo);
                int done = 0;
                while (done < count) {
                    final int chunk = Math.min(count - done, maxPerChunk);
                    final int chunkBaseVertex = slice.baseElement() + vertexCursor + done * vertsPerInstance;
                    drawElementsBaseVertex(chunk * indicesPerInstance, chunkBaseVertex);
                    done += chunk;
                }
            } else {
                int done = 0;
                while (done < count) {
                    final int chunk = Math.min(count - done, maxPerChunk);
                    final long byteOffset = slice.byteOffset()
                            + (long) (vertexCursor + done * vertsPerInstance) * EngineInstanceCollector.VERTEX_BYTES;
                    prepareModernPipeline(tracker, slice.bufferId(), byteOffset, epoch);
                    tracker.enterModern(
                            enginePipeline.programId(),
                            enginePipeline.vaoId(),
                            ENGINE_BLEND,
                            StencilMode.INHERIT,
                            AlphaTestMode.INHERIT,
                            singleTexScratch,
                            1);
                    bindModernPipelineEbo(backend, stageEbo);
                    backend.drawElements(GL_TRIANGLES, chunk * indicesPerInstance, GL_UNSIGNED_SHORT, 0L);
                    done += chunk;
                }
            }
            vertexCursor += count * vertsPerInstance;
        }
        return vertexCursor;
    }

    private void drawModernOversized(final CollectedBatch batch,
                                     final boolean baseVertex,
                                     final int epoch,
                                     final GlBackend backend,
                                     final GlStateTracker tracker) {
        for (int g = 0; g < batch.strips.size(); g++) {
            final StripGroup group = batch.strips.get(g);
            final List<StripInstance> instances = group.instances();
            final int count = instances.size();
            int done = 0;
            while (done < count) {
                final int chunk = Math.min(count - done, MAX_STRIP_INSTANCES_PER_CHUNK);
                final RingSlice slice = writeStripChunkSlice(instances, done, chunk, tracker);
                drawModernSingleChunk(group.textureId(), stripEbo,
                        chunk * EngineInstanceCollector.STRIP_INDICES, slice, baseVertex, epoch, backend, tracker);
                done += chunk;
            }
        }
        for (int g = 0; g < batch.cores.size(); g++) {
            final CoreGroup group = batch.cores.get(g);
            final List<CoreInstance> instances = group.instances();
            final int count = instances.size();
            int done = 0;
            while (done < count) {
                final int chunk = Math.min(count - done, MAX_CORE_INSTANCES_PER_CHUNK);
                final RingSlice slice = writeCoreChunkSlice(instances, done, chunk, tracker);
                drawModernSingleChunk(group.textureId(), coreEbo,
                        chunk * EngineInstanceCollector.CORE_INDICES, slice, baseVertex, epoch, backend, tracker);
                done += chunk;
            }
        }
        for (int g = 0; g < batch.glows.size(); g++) {
            final GlowGroup group = batch.glows.get(g);
            final List<GlowInstance> instances = group.instances();
            final int count = instances.size();
            int done = 0;
            while (done < count) {
                final int chunk = Math.min(count - done, MAX_GLOW_INSTANCES_PER_CHUNK);
                final RingSlice slice = writeGlowChunkSlice(instances, done, chunk, tracker);
                drawModernSingleChunk(group.textureId(), glowEbo,
                        chunk * EngineInstanceCollector.GLOW_INDICES, slice, baseVertex, epoch, backend, tracker);
                done += chunk;
            }
        }
    }

    private void drawModernSingleChunk(final int textureId,
                                       final int stageEbo,
                                       final int indexCount,
                                       final RingSlice slice,
                                       final boolean baseVertex,
                                       final int epoch,
                                       final GlBackend backend,
                                       final GlStateTracker tracker) {
        final long vaoBaseOffset = baseVertex ? 0L : slice.byteOffset();
        prepareModernPipeline(tracker, slice.bufferId(), vaoBaseOffset, epoch);
        singleTexScratch[0] = textureId;
        tracker.enterModern(
                enginePipeline.programId(),
                enginePipeline.vaoId(),
                ENGINE_BLEND,
                StencilMode.INHERIT,
                AlphaTestMode.INHERIT,
                singleTexScratch,
                1);
        bindModernPipelineEbo(backend, stageEbo);
        if (baseVertex) {
            drawElementsBaseVertex(indexCount, slice.baseElement());
        } else {
            backend.drawElements(GL_TRIANGLES, indexCount, GL_UNSIGNED_SHORT, 0L);
        }
    }

    private void prepareModernPipeline(final GlStateTracker tracker,
                                       final int bufferId,
                                       final long baseByteOffset,
                                       final int epoch) {
        final boolean willCompile = !enginePipeline.isReady() || enginePipeline.preparedContextEpoch() != epoch;
        final boolean touched;
        try {
            touched = enginePipeline.prepare(bufferId, baseByteOffset, epoch);
        } catch (RuntimeException | Error e) {
            tracker.invalidateModernBindings();
            throw e;
        }
        if (willCompile) {
            tracker.onModernProgramBound(enginePipeline.programId());
            pipelineBoundEbo = 0;
        }
        if (touched) {
            tracker.onModernVaoBound(enginePipeline.vaoId());
            tracker.onModernArrayBufferBound(bufferId);
        }
    }

    private void bindModernPipelineEbo(final GlBackend backend, final int stageEbo) {
        if (pipelineBoundEbo != stageEbo) {
            backend.bindBuffer(GL_ELEMENT_ARRAY_BUFFER, stageEbo);
            pipelineBoundEbo = stageEbo;
        }
    }

    private void drawElementsBaseVertex(final int indexCount, final int baseVertex) {
        if (useCoreBaseVertex) {
            GL32.glDrawElementsBaseVertex(GL_TRIANGLES, indexCount, GL_UNSIGNED_SHORT, 0L, baseVertex);
        } else {
            ARBDrawElementsBaseVertex.glDrawElementsBaseVertex(
                    GL_TRIANGLES, indexCount, GL_UNSIGNED_SHORT, 0L, baseVertex);
        }
    }

    private void executeFixedFunction(final CollectedBatch batch,
                                      final int totalVertices,
                                      final FlareDevice flareDevice,
                                      final GlStateTracker tracker) {
        final GlBackend backend = flareDevice.backend();
        final int totalBytes = totalVertices * EngineInstanceCollector.VERTEX_BYTES;
        try {
            tracker.setModernVao(0);
            tracker.setModernActiveTextureUnit(GL13.GL_TEXTURE0);
            tracker.setModernTexture2dEnabled(0, true);
            tracker.setModernBlend(ENGINE_BLEND);

            // 使用单向服务端命令保存 GL_CURRENT_COLOR，避免 glGetFloat(GL_CURRENT_COLOR) 触发驱动同步回读。
            glPushAttrib(GL_CURRENT_BIT);
            try {
                glPushClientAttrib(GL_CLIENT_VERTEX_ARRAY_BIT);
                try {
                    GL13.glClientActiveTexture(GL13.GL_TEXTURE0);
                    glEnableClientState(GL_VERTEX_ARRAY);
                    glEnableClientState(GL_TEXTURE_COORD_ARRAY);
                    glEnableClientState(GL_COLOR_ARRAY);

                    if (totalBytes <= RING_SEGMENT_BYTES) {
                        final RingSlice slice = writeBatchSlice(batch, totalBytes, tracker);
                        if (!vertexRingBuffer.lastUploadBoundArrayBuffer()) {
                            backend.bindBuffer(GL_ARRAY_BUFFER, slice.bufferId());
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
                        drawFixedStageGroups(batch.glows, glowEbo,
                                EngineInstanceCollector.GLOW_VERTICES, EngineInstanceCollector.GLOW_INDICES,
                                MAX_GLOW_INSTANCES_PER_CHUNK, slice, vertexCursor, backend, tracker);
                    } else {
                        drawFixedOversized(batch, backend, tracker);
                    }
                } finally {
                    glPopClientAttrib();
                }
            } finally {
                glPopAttrib();
            }
        } finally {
            try {
                tracker.ensureLegacy();
            } finally {
                GlDispatch.onExternalGlStateChange();
            }
        }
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
                backend.bindTexture2d(textureId);
                tracker.onModernTexture2dBound(0, textureId);
                fixedBoundTex = textureId;
            }
            if (fixedBoundEbo != stageEbo) {
                backend.bindBuffer(GL_ELEMENT_ARRAY_BUFFER, stageEbo);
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
                                    final GlBackend backend,
                                    final GlStateTracker tracker) {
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
                backend.bindTexture2d(group.textureId());
                tracker.onModernTexture2dBound(0, group.textureId());
                boundTex = group.textureId();
            }
            if (boundEbo != stripEbo) {
                backend.bindBuffer(GL_ELEMENT_ARRAY_BUFFER, stripEbo);
                tracker.onModernVao0ElementArrayBufferBound(stripEbo);
                boundEbo = stripEbo;
            }
            int done = 0;
            while (done < count) {
                final int chunk = Math.min(count - done, MAX_STRIP_INSTANCES_PER_CHUNK);
                final RingSlice slice = writeStripChunkSlice(instances, done, chunk, tracker);
                boundVbo = ensureFixedArrayBufferBound(backend, tracker, slice.bufferId(), boundVbo);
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
                backend.bindTexture2d(group.textureId());
                tracker.onModernTexture2dBound(0, group.textureId());
                boundTex = group.textureId();
            }
            if (boundEbo != coreEbo) {
                backend.bindBuffer(GL_ELEMENT_ARRAY_BUFFER, coreEbo);
                tracker.onModernVao0ElementArrayBufferBound(coreEbo);
                boundEbo = coreEbo;
            }
            int done = 0;
            while (done < count) {
                final int chunk = Math.min(count - done, MAX_CORE_INSTANCES_PER_CHUNK);
                final RingSlice slice = writeCoreChunkSlice(instances, done, chunk, tracker);
                boundVbo = ensureFixedArrayBufferBound(backend, tracker, slice.bufferId(), boundVbo);
                drawFixedChunk(backend, slice.byteOffset(), chunk * EngineInstanceCollector.CORE_INDICES);
                done += chunk;
            }
        }
        for (int g = 0; g < batch.glows.size(); g++) {
            final GlowGroup group = batch.glows.get(g);
            final List<GlowInstance> instances = group.instances();
            final int count = instances.size();
            if (count <= 0) {
                continue;
            }
            if (boundTex != group.textureId()) {
                backend.bindTexture2d(group.textureId());
                tracker.onModernTexture2dBound(0, group.textureId());
                boundTex = group.textureId();
            }
            if (boundEbo != glowEbo) {
                backend.bindBuffer(GL_ELEMENT_ARRAY_BUFFER, glowEbo);
                tracker.onModernVao0ElementArrayBufferBound(glowEbo);
                boundEbo = glowEbo;
            }
            int done = 0;
            while (done < count) {
                final int chunk = Math.min(count - done, MAX_GLOW_INSTANCES_PER_CHUNK);
                final RingSlice slice = writeGlowChunkSlice(instances, done, chunk, tracker);
                boundVbo = ensureFixedArrayBufferBound(backend, tracker, slice.bufferId(), boundVbo);
                drawFixedChunk(backend, slice.byteOffset(), chunk * EngineInstanceCollector.GLOW_INDICES);
                done += chunk;
            }
        }
    }

    private int ensureFixedArrayBufferBound(final GlBackend backend,
                                            final GlStateTracker tracker,
                                            final int bufferId,
                                            final int currentBoundVbo) {
        if (vertexRingBuffer.lastUploadBoundArrayBuffer()) {
            return bufferId;
        }
        if (currentBoundVbo != bufferId) {
            backend.bindBuffer(GL_ARRAY_BUFFER, bufferId);
            tracker.onModernArrayBufferBound(bufferId);
        }
        return bufferId;
    }

    private static void drawFixedChunk(final GlBackend backend, final long byteOffset, final int indexCount) {
        glVertexPointer(2, GL_FLOAT, EngineInstanceCollector.VERTEX_BYTES, byteOffset);
        glTexCoordPointer(2, GL_FLOAT, EngineInstanceCollector.VERTEX_BYTES, byteOffset + 8L);
        glColorPointer(4, GL_UNSIGNED_BYTE, EngineInstanceCollector.VERTEX_BYTES, byteOffset + 16L);
        backend.drawElements(GL_TRIANGLES, indexCount, GL_UNSIGNED_SHORT, 0L);
    }

    private RingSlice writeBatchSlice(final CollectedBatch batch,
                                      final int totalBytes,
                                      final GlStateTracker tracker) {
        pendingBatch = batch;
        try {
            final RingSlice slice = vertexRingBuffer.write(
                    totalBytes, EngineInstanceCollector.VERTEX_BYTES, batchVertexWriter);
            if (vertexRingBuffer.lastUploadBoundArrayBuffer()) {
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
                                           final GlStateTracker tracker) {
        pendingStripList = instances;
        pendingChunkStart = start;
        pendingChunkCount = count;
        try {
            final int bytes = count * EngineInstanceCollector.STRIP_VERTICES * EngineInstanceCollector.VERTEX_BYTES;
            final RingSlice slice = vertexRingBuffer.write(
                    bytes, EngineInstanceCollector.VERTEX_BYTES, stripChunkWriter);
            if (vertexRingBuffer.lastUploadBoundArrayBuffer()) {
                tracker.onModernArrayBufferBound(slice.bufferId());
            }
            return slice;
        } finally {
            pendingStripList = null;
        }
    }

    private void writePendingStripChunk(final ByteBuffer dst, final int dstOffset) {
        int pos = dstOffset;
        final int end = pendingChunkStart + pendingChunkCount;
        for (int i = pendingChunkStart; i < end; i++) {
            pos = EngineInstanceCollector.writeStripVertices(pendingStripList.get(i), dst, pos);
        }
    }

    private RingSlice writeCoreChunkSlice(final List<CoreInstance> instances,
                                          final int start,
                                          final int count,
                                          final GlStateTracker tracker) {
        pendingCoreList = instances;
        pendingChunkStart = start;
        pendingChunkCount = count;
        try {
            final int bytes = count * EngineInstanceCollector.CORE_VERTICES * EngineInstanceCollector.VERTEX_BYTES;
            final RingSlice slice = vertexRingBuffer.write(
                    bytes, EngineInstanceCollector.VERTEX_BYTES, coreChunkWriter);
            if (vertexRingBuffer.lastUploadBoundArrayBuffer()) {
                tracker.onModernArrayBufferBound(slice.bufferId());
            }
            return slice;
        } finally {
            pendingCoreList = null;
        }
    }

    private void writePendingCoreChunk(final ByteBuffer dst, final int dstOffset) {
        int pos = dstOffset;
        final int end = pendingChunkStart + pendingChunkCount;
        for (int i = pendingChunkStart; i < end; i++) {
            pos = EngineInstanceCollector.writeCoreVertices(pendingCoreList.get(i), dst, pos);
        }
    }

    private RingSlice writeGlowChunkSlice(final List<GlowInstance> instances,
                                          final int start,
                                          final int count,
                                          final GlStateTracker tracker) {
        pendingGlowList = instances;
        pendingChunkStart = start;
        pendingChunkCount = count;
        try {
            final int bytes = count * EngineInstanceCollector.GLOW_VERTICES * EngineInstanceCollector.VERTEX_BYTES;
            final RingSlice slice = vertexRingBuffer.write(
                    bytes, EngineInstanceCollector.VERTEX_BYTES, glowChunkWriter);
            if (vertexRingBuffer.lastUploadBoundArrayBuffer()) {
                tracker.onModernArrayBufferBound(slice.bufferId());
            }
            return slice;
        } finally {
            pendingGlowList = null;
        }
    }

    private void writePendingGlowChunk(final ByteBuffer dst, final int dstOffset) {
        int pos = dstOffset;
        final int end = pendingChunkStart + pendingChunkCount;
        for (int i = pendingChunkStart; i < end; i++) {
            pos = EngineInstanceCollector.writeGlowVertices(pendingGlowList.get(i), dst, pos);
        }
    }

    private static void calibrateLegacyTexture0IfUnknown(final RenderExecutionState execState,
                                                         final GlStateTracker tracker) {
        final boolean enableKnown = tracker.isLegacyTexture2dEnableKnown(0);
        final boolean bindingKnown = tracker.isLegacyTexture2dKnown(0);
        if (enableKnown && bindingKnown) {
            return;
        }
        final boolean needSwitchUnit = execState.isActiveTextureUnitBlocking();
        int savedActiveUnit = GL13.GL_TEXTURE0;
        if (needSwitchUnit) {
            savedActiveUnit = glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            execState.onActiveTexture(savedActiveUnit);
            if (savedActiveUnit != GL13.GL_TEXTURE0) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
            }
        }
        try {
            if (!enableKnown) {
                execState.onTexture2dEnabledUnit(0, glIsEnabled(GL_TEXTURE_2D));
            }
            if (!bindingKnown) {
                execState.onTexture2dBoundUnit(0, glGetInteger(GL_TEXTURE_BINDING_2D));
            }
        } finally {
            if (needSwitchUnit && savedActiveUnit != GL13.GL_TEXTURE0) {
                GL13.glActiveTexture(savedActiveUnit);
            }
        }
    }

    private static void compileDraw(final CollectedBatch batch) {
        final ByteBuffer quad = ByteBuffer.allocate(
                        EngineInstanceCollector.STRIP_VERTICES * EngineInstanceCollector.VERTEX_BYTES)
                .order(ByteOrder.nativeOrder());
        final ByteBuffer order = ByteBuffer.allocate(EngineInstanceCollector.STRIP_INDICES * Short.BYTES)
                .order(ByteOrder.nativeOrder());
        final int unit = glGetInteger(GL13.GL_CLIENT_ACTIVE_TEXTURE);
        final int attribMask = GL_ENABLE_BIT | GL_COLOR_BUFFER_BIT | GL_TEXTURE_BIT | GL_CURRENT_BIT;
        glPushAttrib(attribMask);
        BridgeSupport.onExecutedPushAttrib(attribMask);
        try {
            glEnable(GL_TEXTURE_2D);
            BridgeSupport.onExecutedEnable(GL_TEXTURE_2D);
            glEnable(GL_BLEND);
            BridgeSupport.onExecutedEnable(GL_BLEND);
            glBlendFunc(GL_SRC_ALPHA, GL_ONE);
            BridgeSupport.onExecutedBlendFunc(GL_SRC_ALPHA, GL_ONE);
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
                glPopAttrib();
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
        glBindTexture(GL_TEXTURE_2D, texture);
        BridgeSupport.onExecutedBindTexture(GL_TEXTURE_2D, texture);
        glBegin(GL_TRIANGLES);
        try {
            for (T instance : instances) {
                expand.accept(instance, quad.clear());
                for (int i = 0; i < order.limit(); i += Short.BYTES) {
                    final int p = order.getShort(i) * EngineInstanceCollector.VERTEX_BYTES;
                    glColor4ub(quad.get(p + 16), quad.get(p + 17), quad.get(p + 18), quad.get(p + 19));
                    GL13.glMultiTexCoord2f(unit, quad.getFloat(p + 8), quad.getFloat(p + 12));
                    glVertex2f(quad.getFloat(p), quad.getFloat(p + 4));
                }
            }
        } finally {
            glEnd();
        }
    }
}
