package github.kasuminova.ssoptimizer.common.render.campaign;

import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.parallel.CommandEncoderPool;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlStateTracker;
import github.kasuminova.flare2d.state.StencilMode;
import github.kasuminova.flare2d.bridge.opengl.batch.PointerSnapshot;
import github.kasuminova.flare2d.bridge.opengl.draw.ClientArrayScratch;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.flare2d.bridge.opengl.state.RecordingContext;
import github.kasuminova.flare2d.bridge.opengl.state.RenderExecutionState;
import github.kasuminova.flare2d.bridge.opengl.state.SimulatedGlState;
import github.kasuminova.flare2d.bridge.opengl.queue.DiscardableGlCommand;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL41;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.List;

/** 渲染线程独占展开缓冲。调用点已按原顺序设置客户端数组开关与混合状态。 */
public final class CampaignArrayDraw {
    private static final Logger LOGGER = Logger.getLogger(CampaignArrayDraw.class);
    private static final int VERTEX_BYTES = 4 * Float.BYTES + 4;
    private static final int MAX_SHARED_SHORT_QUADS = 16383;
    private static final int QUAD_BYTES = VERTEX_BYTES * 4;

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

    private static final VertexLayout VERTEX_LAYOUT = VertexLayout.builder(VERTEX_BYTES)
            .floatAttribute(0, 2, 0, 0)
            .floatAttribute(1, 2, 8, 0)
            .attribute(2, 4, GL11.GL_UNSIGNED_BYTE, true, 16, 0)
            .build();

    private static final BlendMode BLEND_ADDITIVE_INHERIT_EQ =
            BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
    private static final BlendMode BLEND_ALPHA_INHERIT_EQ =
            BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

    private static final CampaignMeshBuffers SCRATCH = new CampaignMeshBuffers();
    private static final CommandEncoderPool ENCODER_POOL = new CommandEncoderPool();
    private static final ThreadLocal<InterleavedVertexWriter> VERTEX_WRITER =
            ThreadLocal.withInitial(InterleavedVertexWriter::new);
    private static final ThreadLocal<FloatBuffer> TEX_MATRIX_SCRATCH =
            ThreadLocal.withInitial(() -> FloatBuffer.allocate(16));

    // 仅在渲染线程首次执行时探测并初始化，避免录制线程触发 backend.probeCapabilities()。
    private static volatile RenderPipeline quadPipeline;
    private static volatile RenderPipeline stripPipeline;
    private static volatile Object probedContextToken;
    private static volatile int probedContextEpoch;
    private static volatile int maxModernDrawBytes;
    private static volatile boolean modernCapable;
    private static volatile boolean contextListenerRegistered;

    private CampaignArrayDraw() {
    }

    public static void submit(CampaignArrayMesh mesh) {
        if (mesh == null || mesh.vertexCount() <= 0) {
            return;
        }
        if (trySubmitModernOnRecordingThread(mesh)) {
            return;
        }
        GlDispatch.submit(new Batch(mesh, BridgeSupport.pointerState().retainNormal()),
                GlDispatch.STATE_IMPACT_NONE);
    }

    private record Batch(CampaignArrayMesh mesh, PointerSnapshot normal) implements DiscardableGlCommand {
        @Override
        public void execute() {
            try {
                final FlareGlHost host = BridgeSupport.flareHost();
                final boolean compiling = BridgeSupport.isCompilingDisplayList();
                final boolean supported = ensureModernPipelinesProbedOnRenderThread(host);
                if (supported && !compiling && tryExecuteModernOnRenderThread(host, mesh)) {
                    return;
                }
                SCRATCH.fill(mesh);
                draw(mesh.mode(), mesh.vertexCount(), normal);
            } finally {
                try {
                    GlDispatch.onExternalGlStateChange();
                } finally {
                    discard();
                }
            }
        }

        @Override
        public void discard() {
            if (normal != null) {
                normal.release();
            }
        }
    }

    private static boolean trySubmitModernOnRecordingThread(final CampaignArrayMesh mesh) {
        if (!modernCapable || quadPipeline == null || stripPipeline == null) {
            return false;
        }
        if (probedContextToken != BridgeSupport.mainGlContextToken()
                || probedContextEpoch != BridgeSupport.flareHost().contextEpoch()) {
            return false;
        }
        if (!supportsModernPrimitive(mesh.mode(), mesh.vertexCount(), maxModernDrawBytes)) {
            return false;
        }
        if (BridgeSupport.isCompilingDisplayList()) {
            return false;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        if (ctx.auxNative || ctx.isRecordingDisplayList() || ctx.vertexStream.hasOpenSegment()) {
            return false;
        }
        final BlendMode blend = resolveRecordingModernBlend(ctx.simulatedState);
        if (blend == null) {
            return false;
        }
        final CommandSegment segment = encodeModernSegment(mesh, blend);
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

    private static boolean tryExecuteModernOnRenderThread(final FlareGlHost host, final CampaignArrayMesh mesh) {
        if (quadPipeline == null || stripPipeline == null || host.replaySession().hasActiveRenderPass()) {
            return false;
        }
        if (!supportsModernPrimitive(mesh.mode(), mesh.vertexCount(), maxModernDrawBytes)) {
            return false;
        }
        final RenderExecutionState execState = BridgeSupport.executionState();
        final GlStateTracker tracker = host.stateTracker();
        if (!execState.canUseInstancedShader()
                || !tracker.isLegacyTexture2dEnableKnown(0)
                || !tracker.isLegacyTexture2dEnabled(0)) {
            return false;
        }
        final BlendMode blend = resolveRenderThreadBlend(tracker);
        if (blend == null) {
            return false;
        }
        final CommandSegment segment = encodeModernSegment(mesh, blend);
        boolean executed = false;
        try {
            host.execute(segment);
            executed = true;
        } finally {
            if (!executed) {
                segment.release();
            }
        }
        return true;
    }

    private static boolean supportsModernPrimitive(final int mode, final int vertexCount, final int maxBytes) {
        if (vertexCount <= 0 || maxBytes <= 0) {
            return false;
        }
        if (mode == GL11.GL_QUADS) {
            if ((vertexCount & 3) != 0) {
                return false;
            }
            final int quads = vertexCount >>> 2;
            return (long) Math.min(quads, MAX_SHARED_SHORT_QUADS) * QUAD_BYTES <= maxBytes;
        }
        if (mode == GL11.GL_QUAD_STRIP || mode == GL11.GL_TRIANGLE_STRIP || mode == GL11.GL_TRIANGLES) {
            return vertexCount >= 3 && (long) vertexCount * VERTEX_BYTES <= maxBytes;
        }
        return false;
    }

    private static CommandSegment encodeModernSegment(final CampaignArrayMesh mesh, final BlendMode blend) {
        final int mode = mesh.mode();
        final int vertexCount = mesh.vertexCount();
        final CommandEncoder encoder = ENCODER_POOL.acquire();
        try {
            final CommandEncoder.InstanceWriter writer = (dst, byteOffset) -> {
                final InterleavedVertexWriter sink = VERTEX_WRITER.get();
                sink.reset(dst, byteOffset);
                try {
                    mesh.expand(sink);
                } finally {
                    sink.clear();
                }
            };
            if (mode == GL11.GL_QUADS) {
                encoder.drawQuads(quadPipeline, blend, CommandEncoder.TEXTURE_INHERIT_LEGACY, vertexCount >>> 2, writer);
            } else if (mode == GL11.GL_QUAD_STRIP || mode == GL11.GL_TRIANGLE_STRIP) {
                encoder.drawArrays(stripPipeline, blend, CommandEncoder.TEXTURE_INHERIT_LEGACY, vertexCount, writer);
            } else {
                encoder.drawArrays(quadPipeline, blend, CommandEncoder.TEXTURE_INHERIT_LEGACY, vertexCount, writer);
            }
            return ENCODER_POOL.sealToPool(encoder);
        } catch (RuntimeException | Error failure) {
            if (!encoder.isSealed()) {
                ENCODER_POOL.releaseUnused(encoder);
            }
            throw failure;
        }
    }

    private static boolean ensureModernPipelinesProbedOnRenderThread(final FlareGlHost host) {
        final Object token = BridgeSupport.mainGlContextToken();
        final int epoch = host.contextEpoch();
        if (probedContextToken == token && probedContextEpoch == epoch) {
            return modernCapable;
        }
        if (!contextListenerRegistered) {
            contextListenerRegistered = true;
            GlDispatch.registerContextRecreatedListener(CampaignArrayDraw::onContextRecreated);
        }
        boolean supported = false;
        int usableSegmentBytes = 0;
        if (host.capabilities().gl33() && !BridgeSupport.driverProfile().isWindowsIntel()) {
            RenderPipeline quads = quadPipeline;
            if (quads == null) {
                quads = host.registerPipeline(buildPipelineDescriptor("campaign_quad", GL11.GL_TRIANGLES));
                quadPipeline = quads;
            }
            RenderPipeline strips = stripPipeline;
            if (strips == null) {
                strips = host.registerPipeline(buildPipelineDescriptor("campaign_strip", GL11.GL_TRIANGLE_STRIP));
                stripPipeline = strips;
            }
            final GlStateTracker tracker = host.stateTracker();
            try {
                tracker.captureLegacyArrayBufferIfUnknown();
                final int vboId = host.streamingBuffer().ensureInitialized();
                if (host.streamingBuffer().lastUploadBoundArrayBuffer()) {
                    tracker.onModernArrayBufferBound(vboId);
                }
                host.replaySession().preparePipeline(quads, vboId, 0L);
                host.replaySession().preparePipeline(strips, vboId, 0L);
                usableSegmentBytes = Math.max(0, host.streamingBuffer().segmentSizeBytes() - VERTEX_BYTES);
                supported = true;
            } catch (RuntimeException e) {
                LOGGER.warn("[SSOptimizer] 战役数组现代着色器初始化失败，回退至固定管线路径", e);
                supported = false;
            } finally {
                host.replaySession().ensureLegacy();
            }
        }
        maxModernDrawBytes = usableSegmentBytes;
        modernCapable = supported;
        probedContextEpoch = epoch;
        probedContextToken = token;
        return supported;
    }

    private static void onContextRecreated() {
        modernCapable = false;
        probedContextToken = null;
    }

    private static RenderPipelineDescriptor buildPipelineDescriptor(final String name, final int primitiveMode) {
        return RenderPipelineDescriptor.builder(name)
                .shader(new ShaderSource(name, VERTEX_SHADER_SOURCE, FRAGMENT_SHADER_SOURCE, List.of("uTex")))
                .vertexLayout(VERTEX_LAYOUT)
                .primitiveMode(primitiveMode)
                .verticesPerInstance(1)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .stencilMode(StencilMode.INHERIT)
                .alphaTestMode(AlphaTestMode.INHERIT)
                .textureSlotCount(1)
                .build();
    }

    private static BlendMode resolveRecordingModernBlend(final SimulatedGlState sim) {
        final Integer program = sim.getInteger(GL20.GL_CURRENT_PROGRAM);
        if (program == null || program != 0) {
            return null;
        }
        final Integer pipelineBinding = sim.getInteger(GL41.GL_PROGRAM_PIPELINE_BINDING);
        if (pipelineBinding == null || pipelineBinding != 0) {
            return null;
        }
        final Integer activeTex = sim.getInteger(GL13.GL_ACTIVE_TEXTURE);
        if (activeTex == null || activeTex != GL13.GL_TEXTURE0) {
            return null;
        }
        if (!Boolean.TRUE.equals(sim.getBoolean(GL11.GL_TEXTURE_2D))) {
            return null;
        }
        if (!Boolean.FALSE.equals(sim.getBoolean(GL11.GL_FOG))) {
            return null;
        }
        if (!Boolean.FALSE.equals(sim.getBoolean(GL11.GL_LIGHTING))) {
            return null;
        }
        final Boolean alphaTest = sim.getBoolean(GL11.GL_ALPHA_TEST);
        if (alphaTest == null) {
            return null;
        }
        if (alphaTest) {
            final Integer alphaFunc = sim.getInteger(GL11.GL_ALPHA_TEST_FUNC);
            final Float alphaRef = sim.getFloat(GL11.GL_ALPHA_TEST_REF);
            if (alphaFunc == null || alphaFunc != GL11.GL_NOTEQUAL || alphaRef == null || alphaRef != 0.0f) {
                return null;
            }
        }
        if (!isTextureMatrixIdentity(sim)) {
            return null;
        }
        final Boolean blendEnabled = sim.getBoolean(GL11.GL_BLEND);
        if (blendEnabled == null) {
            return null;
        }
        if (!blendEnabled) {
            return BlendMode.DISABLED;
        }
        final Integer srcRgb = sim.getInteger(GL14.GL_BLEND_SRC_RGB);
        final Integer dstRgb = sim.getInteger(GL14.GL_BLEND_DST_RGB);
        final Integer srcAlpha = sim.getInteger(GL14.GL_BLEND_SRC_ALPHA);
        final Integer dstAlpha = sim.getInteger(GL14.GL_BLEND_DST_ALPHA);
        if (srcRgb == null || dstRgb == null || srcAlpha == null || dstAlpha == null) {
            return null;
        }
        final Integer eqRgbObj = sim.getInteger(GL14.GL_BLEND_EQUATION);
        final Integer eqAlphaObj = sim.getInteger(GL20.GL_BLEND_EQUATION_ALPHA);
        final int eqRgb = (eqRgbObj != null && eqAlphaObj != null) ? eqRgbObj : BlendMode.INHERIT_EQUATION;
        final int eqAlpha = (eqRgbObj != null && eqAlphaObj != null) ? eqAlphaObj : BlendMode.INHERIT_EQUATION;
        return cachedBlendMode(srcRgb, dstRgb, srcAlpha, dstAlpha, eqRgb, eqAlpha);
    }

    private static BlendMode resolveRenderThreadBlend(final GlStateTracker tracker) {
        if (!tracker.isLegacyBlendEnableKnown()) {
            return null;
        }
        final BlendMode legacy = tracker.legacyBlendMode();
        if (!legacy.enabled()) {
            return BlendMode.DISABLED;
        }
        if (!tracker.isLegacyBlendFuncKnown()) {
            return null;
        }
        if (tracker.isLegacyBlendEquationKnown()) {
            return cachedBlendMode(
                    legacy.srcRgb(), legacy.dstRgb(), legacy.srcAlpha(), legacy.dstAlpha(),
                    legacy.equationRgb(), legacy.equationAlpha());
        }
        return cachedBlendMode(
                legacy.srcRgb(), legacy.dstRgb(), legacy.srcAlpha(), legacy.dstAlpha(),
                BlendMode.INHERIT_EQUATION, BlendMode.INHERIT_EQUATION);
    }

    private static BlendMode cachedBlendMode(final int srcRgb, final int dstRgb,
                                             final int srcAlpha, final int dstAlpha,
                                             final int eqRgb, final int eqAlpha) {
        if (srcRgb == srcAlpha && dstRgb == dstAlpha && eqRgb == eqAlpha) {
            if (srcRgb == GL11.GL_SRC_ALPHA) {
                if (dstRgb == GL11.GL_ONE_MINUS_SRC_ALPHA) {
                    if (eqRgb == GL14.GL_FUNC_ADD) {
                        return BlendMode.ALPHA;
                    }
                    if (eqRgb == BlendMode.INHERIT_EQUATION) {
                        return BLEND_ALPHA_INHERIT_EQ;
                    }
                } else if (dstRgb == GL11.GL_ONE) {
                    if (eqRgb == GL14.GL_FUNC_ADD) {
                        return BlendMode.ADDITIVE;
                    }
                    if (eqRgb == BlendMode.INHERIT_EQUATION) {
                        return BLEND_ADDITIVE_INHERIT_EQ;
                    }
                }
            } else if (srcRgb == GL11.GL_ONE && dstRgb == GL11.GL_ONE_MINUS_SRC_ALPHA && eqRgb == GL14.GL_FUNC_ADD) {
                return BlendMode.PREMULTIPLIED_ALPHA;
            }
        }
        return new BlendMode(true, srcRgb, dstRgb, srcAlpha, dstAlpha, eqRgb, eqAlpha);
    }

    private static boolean isTextureMatrixIdentity(final SimulatedGlState sim) {
        final FloatBuffer mat = TEX_MATRIX_SCRATCH.get();
        mat.clear();
        if (!sim.getFloat(GL11.GL_TEXTURE_MATRIX, mat)) {
            return false;
        }
        return mat.get(0) == 1.0f && mat.get(1) == 0.0f && mat.get(2) == 0.0f && mat.get(3) == 0.0f
                && mat.get(4) == 0.0f && mat.get(5) == 1.0f && mat.get(6) == 0.0f && mat.get(7) == 0.0f
                && mat.get(8) == 0.0f && mat.get(9) == 0.0f && mat.get(10) == 1.0f && mat.get(11) == 0.0f
                && mat.get(12) == 0.0f && mat.get(13) == 0.0f && mat.get(14) == 0.0f && mat.get(15) == 1.0f;
    }

    private static void draw(int mode, int count, PointerSnapshot normal) {
        ClientArrayScratch.drawSeparateArrays(
                mode,
                count,
                SCRATCH.xyBytes(),
                SCRATCH.xy(),
                SCRATCH.uvBytes(),
                SCRATCH.uv(),
                SCRATCH.colors(),
                true,
                false,
                false,
                BridgeSupport.isCompilingDisplayList(),
                normal);
    }

    private static final class InterleavedVertexWriter implements CampaignArrayMesh.Vertex {
        private ByteBuffer dst;
        private int cursor;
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
            final int p = cursor;
            dst.putFloat(p, x);
            dst.putFloat(p + 4, y);
            dst.putFloat(p + 8, u);
            dst.putFloat(p + 12, v);
            dst.putInt(p + 16, littleEndian ? Integer.reverseBytes(rgba) : rgba);
            cursor = p + VERTEX_BYTES;
        }
    }
}
