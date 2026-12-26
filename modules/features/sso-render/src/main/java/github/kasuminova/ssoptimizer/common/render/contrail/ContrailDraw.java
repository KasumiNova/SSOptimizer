package github.kasuminova.ssoptimizer.common.render.contrail;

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
import github.kasuminova.flare2d.bridge.opengl.batch.VertexBatchCommand;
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
import java.nio.FloatBuffer;
import java.util.List;

public abstract class ContrailDraw implements DiscardableGlCommand {
    private static final Logger LOGGER = Logger.getLogger(ContrailDraw.class);
    protected static final int VERTEX_BYTES = 4 * Float.BYTES + 4;
    protected static final int STRIP_LIMIT = 262_144;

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

    private PointerSnapshot normal;
    private int lastExpandedRgba;
    protected CurrentColor currentColor;

    record EncodedSegment(CommandSegment segment, int lastRgba) {
    }

    // 同一次 render 的条带依序写入末色，所有纹理绑定之后才更新 OpenGL current color。
    public static final class CurrentColor {
        private byte r, g, b, a;
        private boolean hasLegacyPending;

        void setRgba(final int rgba) {
            this.r = (byte) (rgba >>> 24);
            this.g = (byte) (rgba >>> 16);
            this.b = (byte) (rgba >>> 8);
            this.a = (byte) rgba;
        }

        void markLegacyPending() {
            this.hasLegacyPending = true;
        }

        boolean hasLegacyPending() {
            return hasLegacyPending;
        }

        public void restore(boolean queued) {
            if (queued) {
                GlDispatch.submit(VertexBatchCommand.owned(sink -> sink.color4ub(r, g, b, a)),
                        GlDispatch.STATE_IMPACT_NONE);
            } else {
                LegacyFixedFunctionDraw.color4ub(r, g, b, a);
            }
        }
    }

    protected abstract ByteBuffer expand();

    protected abstract int vertexCount();

    protected abstract int expandInto(ByteBuffer dst, int byteOffset);

    protected abstract void releaseParameters();

    static boolean canEncodeModernForContrailBuckets() {
        if (!modernCapable || modernPipeline == null || maxModernDrawBytes <= 0) {
            return false;
        }
        if (probedContextToken != BridgeSupport.mainGlContextToken()
                || probedContextEpoch != BridgeSupport.flareHost().contextEpoch()) {
            return false;
        }
        if (BridgeSupport.isCompilingDisplayList()) {
            return false;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        if (ctx.auxNative || ctx.isRecordingDisplayList() || ctx.vertexStream.hasOpenSegment()) {
            return false;
        }
        final SimulatedGlState sim = ctx.simulatedState;
        return isRecordingFixedStateCompatible(sim) && Boolean.TRUE.equals(sim.getBoolean(GL11.GL_BLEND));
    }

    static BlendMode resolveContrailBlendMode(final boolean glow) {
        final SimulatedGlState sim = BridgeSupport.recordingContext().simulatedState;
        final Integer eqRgbObj = sim.getInteger(GL14.GL_BLEND_EQUATION);
        final Integer eqAlphaObj = sim.getInteger(GL20.GL_BLEND_EQUATION_ALPHA);
        final int eqRgb = (eqRgbObj != null && eqAlphaObj != null) ? eqRgbObj : BlendMode.INHERIT_EQUATION;
        final int eqAlpha = (eqRgbObj != null && eqAlphaObj != null) ? eqAlphaObj : BlendMode.INHERIT_EQUATION;
        final int dst = glow ? GL11.GL_ONE : GL11.GL_ONE_MINUS_SRC_ALPHA;
        return cachedBlendMode(GL11.GL_SRC_ALPHA, dst, GL11.GL_SRC_ALPHA, dst, eqRgb, eqAlpha);
    }

    static boolean canEncodeModernVertexCount(final int vertexCount) {
        return vertexCount >= 3 && (long) vertexCount * VERTEX_BYTES <= maxModernDrawBytes;
    }

    /** 线程安全：供 Stride 工作线程在 FrozenFramePlan 中并行展开尾迹顶点到 CommandEncoder。 */
    static EncodedSegment encodeBatchToSegment(final ContrailDraw batch, final BlendMode blend) {
        final RenderPipeline pipeline = modernPipeline;
        final int count = batch.vertexCount();
        final CommandEncoder encoder = ENCODER_POOL.acquire();
        try {
            encoder.drawArrays(pipeline, blend, CommandEncoder.TEXTURE_INHERIT_LEGACY, count, batch::writeVerticesIntoPage);
            final CommandSegment segment = ENCODER_POOL.sealToPool(encoder);
            return new EncodedSegment(segment, batch.lastExpandedRgba);
        } catch (RuntimeException | Error failure) {
            if (!encoder.isSealed()) {
                ENCODER_POOL.releaseUnused(encoder);
            }
            throw failure;
        } finally {
            batch.discard();
        }
    }

    protected final void submitRecorded() {
        if (vertexCount() <= 0) {
            discard();
            return;
        }
        if (trySubmitModernOnRecordingThread()) {
            return;
        }
        if (currentColor != null) {
            currentColor.markLegacyPending();
        }
        try {
            normal = BridgeSupport.pointerState().retainNormal();
        } catch (RuntimeException | Error failure) {
            discard();
            throw failure;
        }
        GlDispatch.submit(this, GlDispatch.STATE_IMPACT_NONE);
    }

    @Override
    public final void execute() {
        draw(true);
    }

    protected final void draw(boolean queued) {
        try {
            if (vertexCount() <= 0) {
                return;
            }
            if (queued) {
                final FlareGlHost host = BridgeSupport.flareHost();
                final boolean compiling = BridgeSupport.isCompilingDisplayList();
                final boolean supported = ensureModernPipelineProbedOnRenderThread(host);
                if (supported && !compiling && tryExecuteModernOnRenderThread(host)) {
                    return;
                }
            }
            drawArrays(expand(), queued);
        } finally {
            try {
                if (queued) {
                    GlDispatch.onExternalGlStateChange();
                }
            } finally {
                discard();
            }
        }
    }

    @Override
    public final void discard() {
        try {
            if (normal != null) {
                normal.release();
            }
        } finally {
            normal = null;
            currentColor = null;
            lastExpandedRgba = 0;
            releaseParameters();
        }
    }

    private void writeVerticesIntoPage(final ByteBuffer dst, final int byteOffset) {
        lastExpandedRgba = expandInto(dst, byteOffset);
    }

    private boolean trySubmitModernOnRecordingThread() {
        final RenderPipeline pipeline = modernPipeline;
        final int count = vertexCount();
        if (!modernCapable || pipeline == null || !canEncodeModernVertexCount(count)) {
            return false;
        }
        if (probedContextToken != BridgeSupport.mainGlContextToken()
                || probedContextEpoch != BridgeSupport.flareHost().contextEpoch()) {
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

        final CurrentColor targetColor = this.currentColor;
        final CommandEncoder encoder = ENCODER_POOL.acquire();
        try {
            encoder.drawArrays(pipeline, blend, CommandEncoder.TEXTURE_INHERIT_LEGACY, count, this::writeVerticesIntoPage);
            final int rgba = this.lastExpandedRgba;
            if (targetColor != null && targetColor.hasLegacyPending()) {
                encoder.recordLegacy(() -> targetColor.setRgba(rgba));
            }
            final CommandSegment segment = ENCODER_POOL.sealToPool(encoder);
            boolean submitted = false;
            try {
                BridgeSupport.submitCommandSegment(segment);
                submitted = true;
            } finally {
                if (!submitted) {
                    segment.release();
                }
            }
            if (targetColor != null && !targetColor.hasLegacyPending()) {
                targetColor.setRgba(rgba);
            }
            return true;
        } catch (RuntimeException | Error failure) {
            if (!encoder.isSealed()) {
                ENCODER_POOL.releaseUnused(encoder);
            }
            throw failure;
        } finally {
            discard();
        }
    }

    private boolean tryExecuteModernOnRenderThread(final FlareGlHost host) {
        final RenderPipeline pipeline = modernPipeline;
        final int count = vertexCount();
        if (pipeline == null || host.replaySession().hasActiveRenderPass() || !canEncodeModernVertexCount(count)) {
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
        final CommandEncoder encoder = ENCODER_POOL.acquire();
        try {
            encoder.drawArrays(pipeline, blend, CommandEncoder.TEXTURE_INHERIT_LEGACY, count, this::writeVerticesIntoPage);
            final CommandSegment segment = ENCODER_POOL.sealToPool(encoder);
            boolean executed = false;
            try {
                host.execute(segment);
                executed = true;
            } finally {
                if (!executed) {
                    segment.release();
                }
            }
            if (currentColor != null) {
                currentColor.setRgba(lastExpandedRgba);
            }
            return true;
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
            GlDispatch.registerContextRecreatedListener(ContrailDraw::onContextRecreated);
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
                usableSegmentBytes = Math.max(0, host.streamingBuffer().segmentSizeBytes() - VERTEX_BYTES);
                supported = true;
            } catch (RuntimeException e) {
                LOGGER.warn("[SSOptimizer] 尾迹现代着色器初始化失败，回退至固定管线路径", e);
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
        return RenderPipelineDescriptor.builder("contrail_strip")
                .shader(new ShaderSource("contrail_strip", VERTEX_SHADER_SOURCE, FRAGMENT_SHADER_SOURCE, List.of("uTex")))
                .vertexLayout(VERTEX_LAYOUT)
                .primitiveMode(GL11.GL_TRIANGLE_STRIP)
                .verticesPerInstance(1)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .stencilMode(StencilMode.INHERIT)
                .alphaTestMode(AlphaTestMode.INHERIT)
                .textureSlotCount(1)
                .build();
    }

    private static boolean isRecordingFixedStateCompatible(final SimulatedGlState sim) {
        final Integer program = sim.getInteger(GL20.GL_CURRENT_PROGRAM);
        if (program == null || program != 0) {
            return false;
        }
        final Integer pipelineBinding = sim.getInteger(GL41.GL_PROGRAM_PIPELINE_BINDING);
        if (pipelineBinding == null || pipelineBinding != 0) {
            return false;
        }
        final Integer activeTex = sim.getInteger(GL13.GL_ACTIVE_TEXTURE);
        if (activeTex == null || activeTex != GL13.GL_TEXTURE0) {
            return false;
        }
        if (!Boolean.TRUE.equals(sim.getBoolean(GL11.GL_TEXTURE_2D))) {
            return false;
        }
        if (!Boolean.FALSE.equals(sim.getBoolean(GL11.GL_FOG))) {
            return false;
        }
        if (!Boolean.FALSE.equals(sim.getBoolean(GL11.GL_LIGHTING))) {
            return false;
        }
        final Boolean alphaTest = sim.getBoolean(GL11.GL_ALPHA_TEST);
        if (alphaTest == null) {
            return false;
        }
        if (alphaTest) {
            final Integer alphaFunc = sim.getInteger(GL11.GL_ALPHA_TEST_FUNC);
            final Float alphaRef = sim.getFloat(GL11.GL_ALPHA_TEST_REF);
            if (alphaFunc == null || alphaFunc != GL11.GL_NOTEQUAL || alphaRef == null || alphaRef != 0.0f) {
                return false;
            }
        }
        return isTextureMatrixIdentity(sim);
    }

    private static BlendMode resolveRecordingModernBlend(final SimulatedGlState sim) {
        if (!isRecordingFixedStateCompatible(sim)) {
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

    private void drawArrays(ByteBuffer vertices, boolean queued) {
        if (queued) {
            ClientArrayScratch.ensureLegacyDomain();
        }
        LegacyFixedFunctionDraw.pushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        try {
            int count = vertices.limit() / VERTEX_BYTES;
            ClientArrayScratch.drawInterleavedArrays(
                    GL11.GL_QUAD_STRIP,
                    vertices,
                    count,
                    VERTEX_BYTES,
                    queued,
                    queued && BridgeSupport.isCompilingDisplayList(),
                    normal);
            if (currentColor != null && vertices.limit() >= 4) {
                int color = vertices.limit() - 4;
                currentColor.r = vertices.get(color);
                currentColor.g = vertices.get(color + 1);
                currentColor.b = vertices.get(color + 2);
                currentColor.a = vertices.get(color + 3);
            }
        } finally {
            LegacyFixedFunctionDraw.popClientAttrib();
        }
    }
}
