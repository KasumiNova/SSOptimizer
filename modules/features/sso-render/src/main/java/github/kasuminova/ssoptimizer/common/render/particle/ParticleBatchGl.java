package github.kasuminova.ssoptimizer.common.render.particle;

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
import github.kasuminova.flare2d.bridge.opengl.batch.LegacyFixedFunctionDraw;
import github.kasuminova.flare2d.bridge.opengl.batch.PointerSnapshot;
import github.kasuminova.flare2d.bridge.opengl.draw.ClientArrayScratch;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.CommandPool;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.flare2d.bridge.opengl.state.RecordingContext;
import github.kasuminova.flare2d.bridge.opengl.state.RenderExecutionState;
import github.kasuminova.flare2d.bridge.opengl.state.SimulatedGlState;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleParameters.Vertices;
import github.kasuminova.flare2d.bridge.opengl.queue.DiscardableGlCommand;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL41;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.List;

public final class ParticleBatchGl implements DiscardableGlCommand {
    private static final Logger LOGGER = Logger.getLogger(ParticleBatchGl.class);
    private static final int MAX_SHARED_SHORT_QUADS = 16383;
    private static final int QUAD_BYTES = ParticleParameters.VERTEX_BYTES * 4;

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

    private static final VertexLayout VERTEX_LAYOUT = VertexLayout.builder(ParticleParameters.VERTEX_BYTES)
            .floatAttribute(0, 2, 0, 0)
            .floatAttribute(1, 2, 8, 0)
            .attribute(2, 4, GL11.GL_UNSIGNED_BYTE, true, 16, 0)
            .build();

    private static final BlendMode BLEND_REVERSE_SUBTRACT_ADDITIVE = new BlendMode(
            true, GL11.GL_SRC_ALPHA, GL11.GL_ONE, GL11.GL_SRC_ALPHA, GL11.GL_ONE,
            GL14.GL_FUNC_REVERSE_SUBTRACT, GL14.GL_FUNC_REVERSE_SUBTRACT);
    private static final BlendMode BLEND_REVERSE_SUBTRACT_ALPHA = new BlendMode(
            true, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
            GL14.GL_FUNC_REVERSE_SUBTRACT, GL14.GL_FUNC_REVERSE_SUBTRACT);
    private static final BlendMode BLEND_ADDITIVE_INHERIT_EQ =
            BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
    private static final BlendMode BLEND_ALPHA_INHERIT_EQ =
            BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

    private static final CommandPool<ParticleBatchGl> POOL = new CommandPool<>(ParticleBatchGl::new);
    private static final CommandEncoderPool ENCODER_POOL = new CommandEncoderPool();
    private static final ThreadLocal<FloatBuffer> TEX_MATRIX_SCRATCH =
            ThreadLocal.withInitial(() -> FloatBuffer.allocate(16));

    // 仅在渲染线程首次执行时探测并初始化，避免录制线程触发 backend.probeCapabilities()。
    private static volatile RenderPipeline modernPipeline;
    private static volatile Object probedContextToken;
    private static volatile int probedContextEpoch;
    private static volatile int maxModernDrawBytes;
    private static volatile boolean modernCapable;
    private static volatile boolean contextListenerRegistered;

    private ParticleParameters params;
    private PointerSnapshot normal;

    private ParticleBatchGl() {
    }

    public static void submit(ParticleParameters params) {
        if (params.quadCount() <= 0) {
            params.release();
            return;
        }
        if (trySubmitModernOnRecordingThread(params)) {
            return;
        }
        ParticleBatchGl command = POOL.acquire();
        command.params = params;
        try {
            command.normal = params.smooth() ? null : BridgeSupport.pointerState().retainNormal();
        } catch (RuntimeException | Error failure) {
            command.discard();
            throw failure;
        }
        GlDispatch.submit(command, GlDispatch.STATE_IMPACT_NONE);
    }

    @Override
    public void execute() {
        try {
            if (params.quadCount() <= 0) {
                return;
            }
            final FlareGlHost host = BridgeSupport.flareHost();
            final boolean compiling = BridgeSupport.isCompilingDisplayList();
            final boolean supported = ensureModernPipelineProbedOnRenderThread(host);
            if (supported && !compiling && tryExecuteModernOnRenderThread(host, params)) {
                return;
            }

            ClientArrayScratch.ensureLegacyDomain();
            Vertices vertices = params.expand();
            boolean smooth = params.smooth();
            if (smooth && (compiling || !canIsolateArrays())) {
                immediate(vertices);
            } else {
                drawArrays(vertices, smooth, compiling);
            }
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
            normal = null;
        }
        if (params != null) {
            params.release();
            params = null;
        }
        POOL.release(this);
    }

    private static boolean trySubmitModernOnRecordingThread(final ParticleParameters params) {
        final RenderPipeline pipeline = modernPipeline;
        if (!modernCapable || pipeline == null) {
            return false;
        }
        if (probedContextToken != BridgeSupport.mainGlContextToken()
                || probedContextEpoch != BridgeSupport.flareHost().contextEpoch()) {
            return false;
        }
        final int quadCount = params.quadCount();
        final long maxChunkBytes = (long) Math.min(quadCount, MAX_SHARED_SHORT_QUADS) * QUAD_BYTES;
        if (maxChunkBytes > maxModernDrawBytes) {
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

        try {
            final CommandSegment segment = encodeModernSegment(pipeline, blend, params);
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

    private static boolean tryExecuteModernOnRenderThread(final FlareGlHost host, final ParticleParameters params) {
        final RenderPipeline pipeline = modernPipeline;
        if (pipeline == null || host.replaySession().hasActiveRenderPass()) {
            return false;
        }
        final int quadCount = params.quadCount();
        final long maxChunkBytes = (long) Math.min(quadCount, MAX_SHARED_SHORT_QUADS) * QUAD_BYTES;
        if (maxChunkBytes > maxModernDrawBytes) {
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
        final CommandSegment segment = encodeModernSegment(pipeline, blend, params);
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

    private static CommandSegment encodeModernSegment(final RenderPipeline pipeline,
                                                      final BlendMode blend,
                                                      final ParticleParameters params) {
        final int quadCount = params.quadCount();
        final int lastRgba = params.lastColorRgba();
        final boolean smooth = params.smooth();
        final byte lr = (byte) (lastRgba >>> 24);
        final byte lg = (byte) (lastRgba >>> 16);
        final byte lb = (byte) (lastRgba >>> 8);
        final byte la = (byte) lastRgba;

        final CommandEncoder encoder = ENCODER_POOL.acquire();
        try {
            encoder.drawQuads(pipeline, blend, CommandEncoder.TEXTURE_INHERIT_LEGACY, quadCount, params::expandInterleaved);
            encoder.recordLegacy(() -> {
                LegacyFixedFunctionDraw.color4ub(lr, lg, lb, la);
                if (smooth) {
                    LegacyFixedFunctionDraw.texCoord2f(1.0f, 0.0f);
                }
                GlDispatch.onExternalGlStateChange();
            });
            return ENCODER_POOL.sealToPool(encoder);
        } catch (RuntimeException | Error failure) {
            if (!encoder.isSealed()) {
                ENCODER_POOL.releaseUnused(encoder);
            }
            throw failure;
        }
    }

    private static boolean ensureModernPipelineProbedOnRenderThread(final FlareGlHost host) {
        final Object token = BridgeSupport.mainGlContextToken();
        final int epoch = host.contextEpoch();
        if (probedContextToken == token && probedContextEpoch == epoch) {
            return modernCapable;
        }
        if (!contextListenerRegistered) {
            contextListenerRegistered = true;
            GlDispatch.registerContextRecreatedListener(ParticleBatchGl::onContextRecreated);
        }
        boolean supported = false;
        int usableSegmentBytes = 0;
        if (host.capabilities().gl33() && !BridgeSupport.driverProfile().isWindowsIntel()) {
            RenderPipeline pipeline = modernPipeline;
            if (pipeline == null) {
                pipeline = host.registerPipeline(buildPipelineDescriptor());
                modernPipeline = pipeline;
            }
            final GlStateTracker tracker = host.stateTracker();
            try {
                tracker.captureLegacyArrayBufferIfUnknown();
                final int vboId = host.streamingBuffer().ensureInitialized();
                if (host.streamingBuffer().lastUploadBoundArrayBuffer()) {
                    tracker.onModernArrayBufferBound(vboId);
                }
                host.replaySession().preparePipeline(pipeline, vboId, 0L);
                usableSegmentBytes = Math.max(0, host.streamingBuffer().segmentSizeBytes() - ParticleParameters.VERTEX_BYTES);
                supported = true;
            } catch (RuntimeException e) {
                LOGGER.warn("[SSOptimizer] 粒子现代着色器初始化失败，回退至固定管线路径", e);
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

    private static RenderPipelineDescriptor buildPipelineDescriptor() {
        return RenderPipelineDescriptor.builder("particle_quad")
                .shader(new ShaderSource("particle_quad", VERTEX_SHADER_SOURCE, FRAGMENT_SHADER_SOURCE, List.of("uTex")))
                .vertexLayout(VERTEX_LAYOUT)
                .primitiveMode(GL11.GL_TRIANGLES)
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
                    if (eqRgb == GL14.GL_FUNC_REVERSE_SUBTRACT) {
                        return BLEND_REVERSE_SUBTRACT_ALPHA;
                    }
                    if (eqRgb == BlendMode.INHERIT_EQUATION) {
                        return BLEND_ALPHA_INHERIT_EQ;
                    }
                } else if (dstRgb == GL11.GL_ONE) {
                    if (eqRgb == GL14.GL_FUNC_ADD) {
                        return BlendMode.ADDITIVE;
                    }
                    if (eqRgb == GL14.GL_FUNC_REVERSE_SUBTRACT) {
                        return BLEND_REVERSE_SUBTRACT_ADDITIVE;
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

    private static boolean canIsolateArrays() {
        // 已绑定具名 VAO 时，重置客户端属性会切换并修改调用方未压栈的默认 VAO。
        return LegacyFixedFunctionDraw.canIsolateClientVertexArrays(BridgeSupport.executionState().boundVao());
    }

    private void drawArrays(Vertices vertices, boolean smooth, boolean compiling) {
        ByteBuffer colors = vertices.colors();
        int count = vertices.positions().remaining() / 2;
        LegacyFixedFunctionDraw.pushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        try {
            ClientArrayScratch.drawSeparateArrays(
                    GL11.GL_QUADS,
                    count,
                    vertices.positionBytes(),
                    vertices.positions(),
                    vertices.texCoordBytes(),
                    vertices.texCoords(),
                    colors,
                    true,
                    smooth,
                    true,
                    compiling,
                    normal);
        } finally {
            LegacyFixedFunctionDraw.popClientAttrib();
        }
        int last = colors.limit() - 4;
        LegacyFixedFunctionDraw.color4ub(colors.get(last), colors.get(last + 1), colors.get(last + 2), colors.get(last + 3));
        if (smooth) {
            LegacyFixedFunctionDraw.texCoord2f(1f, 0f);
        }
    }

    private static void immediate(Vertices vertices) {
        ByteBuffer colors = vertices.colors();
        FloatBuffer positions = vertices.positions(), uv = vertices.texCoords();
        int count = positions.remaining() / 2;
        LegacyFixedFunctionDraw.emitImmediateQuads2d(colors, positions, uv, count);
    }
}
