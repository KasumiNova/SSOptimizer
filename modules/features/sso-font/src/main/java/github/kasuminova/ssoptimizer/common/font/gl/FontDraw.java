package github.kasuminova.ssoptimizer.common.font.gl;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.bridge.opengl.batch.LegacyFixedFunctionDraw;
import github.kasuminova.flare2d.bridge.opengl.batch.VertexBatchCommand;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.host.FlareGlHost;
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
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

public final class FontDraw {

    private static final Logger LOGGER = Logger.getLogger(FontDraw.class);

    private static final CommandEncoderPool ENCODER_POOL = new CommandEncoderPool(4096, 32, 4_096, 256 * 1024,
            64L * 1024L * 1024L);

    private static final ThreadLocal<FontTextDraw.ExitStateScratch> EXIT_SCRATCH = ThreadLocal
            .withInitial(FontTextDraw.ExitStateScratch::new);

    private static final int       ALPHA_MULTI_TEX_SLOTS  = 8;
    private static final Object    LEGACY_EXIT_KEY_ATLAS  = new Object();
    private static final Object    LEGACY_EXIT_KEY_RGBA   = new Object();
    private static final BlendMode DEFAULT_ALPHA_BLEND    = BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA,
            GL11.GL_ONE_MINUS_SRC_ALPHA);
    private static final BlendMode DEFAULT_ADDITIVE_BLEND = BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA,
            GL11.GL_ONE);

    private static final String ALPHA_MULTI_VERTEX_SHADER_SOURCE = """
            #version 330 compatibility
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUv;
            layout(location = 2) in vec4 aColor;
            layout(location = 3) in float aTexSlot;

            out vec2 vUv;
            out vec4 vColor;
            flat out int vTexSlot;

            void main() {
                gl_Position = gl_ModelViewProjectionMatrix * vec4(aPos, 0.0, 1.0);
                vUv = aUv;
                vColor = aColor;
                vTexSlot = int(aTexSlot + 0.5);
            }
            """;

    private static final String RGBA_VERTEX_SHADER_SOURCE = """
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

    // FontAtlasGl 使用 GL_ALPHA8 纹理，保持固定管线 GL_MODULATE 下保留顶点 RGB 并仅调制 Alpha 的语义。
    private static final String ALPHA_MULTI_FRAGMENT_SHADER_SOURCE = """
            #version 330 compatibility
            uniform sampler2D uTextures[8];

            in vec2 vUv;
            in vec4 vColor;
            flat in int vTexSlot;

            out vec4 fragColor;

            float sampleAlpha(int slot, vec2 uv) {
                if (slot < 4) {
                    if (slot < 2) {
                        return slot == 0 ? texture(uTextures[0], uv).a : texture(uTextures[1], uv).a;
                    }
                    return slot == 2 ? texture(uTextures[2], uv).a : texture(uTextures[3], uv).a;
                }
                if (slot < 6) {
                    return slot == 4 ? texture(uTextures[4], uv).a : texture(uTextures[5], uv).a;
                }
                return slot == 6 ? texture(uTextures[6], uv).a : texture(uTextures[7], uv).a;
            }

            void main() {
                fragColor = vec4(vColor.rgb, vColor.a * sampleAlpha(vTexSlot, vUv));
            }
            """;

    private static final String RGBA_FRAGMENT_SHADER_SOURCE = """
            #version 330 compatibility
            uniform sampler2D uTex;

            in vec2 vUv;
            in vec4 vColor;

            out vec4 fragColor;

            void main() {
                fragColor = texture(uTex, vUv) * vColor;
            }
            """;

    private static final VertexLayout FONT_VERTEX_LAYOUT = VertexLayout.builder(FontTextDraw.VERTEX_BYTES)
            .floatAttribute(0, 2, 0, 0)
            .floatAttribute(1, 2, 8, 0)
            .attribute(2, 4, GL11.GL_UNSIGNED_BYTE, true, 16, 0)
            .floatAttribute(3, 1, FontTextDraw.TEX_SLOT_OFFSET, 0)
            .build();

    private record ModernPipelines(
            Object contextToken,
            int contextEpoch,
            RenderPipeline alphaPipeline,
            RenderPipeline rgbaPipeline
    ) {
    }

    private static volatile boolean modernReady;

    private static volatile @Nullable ModernPipelines modernPipelines;

    private static final AtomicBoolean PROBE_SCHEDULED = new AtomicBoolean();

    private static @Nullable RenderPipeline registeredAlphaPipeline;
    private static @Nullable RenderPipeline registeredRgbaPipeline;

    static {
        BridgeSupport.registerContextRecreatedListener(FontDraw::onContextRecreated);
    }

    private FontDraw() {
    }

    private static void onContextRecreated() {
        modernReady = false;
        modernPipelines = null;
        PROBE_SCHEDULED.set(false);
    }

    static RenderPipelineDescriptor buildAlphaPipelineDescriptor() {
        return RenderPipelineDescriptor.builder("font_alpha_quad")
                .shader(ShaderSource.of(
                        "font_alpha_quad",
                        ALPHA_MULTI_VERTEX_SHADER_SOURCE,
                        ALPHA_MULTI_FRAGMENT_SHADER_SOURCE))
                .vertexLayout(FONT_VERTEX_LAYOUT)
                .primitiveMode(GL11.GL_TRIANGLES)
                .verticesPerInstance(1)
                .blendMode(DEFAULT_ALPHA_BLEND)
                .dynamicBlend(true)
                .stencilMode(StencilMode.INHERIT)
                .alphaTestMode(AlphaTestMode.INHERIT)
                .textureSlotCount(ALPHA_MULTI_TEX_SLOTS)
                .texSlotAttributeByteOffset(FontTextDraw.TEX_SLOT_OFFSET)
                .build();
    }

    static RenderPipelineDescriptor buildRgbaPipelineDescriptor() {
        return RenderPipelineDescriptor.builder("font_rgba_quad")
                .shader(new ShaderSource(
                        "font_rgba_quad",
                        RGBA_VERTEX_SHADER_SOURCE,
                        RGBA_FRAGMENT_SHADER_SOURCE,
                        List.of("uTex")))
                .vertexLayout(FONT_VERTEX_LAYOUT)
                .primitiveMode(GL11.GL_TRIANGLES)
                .verticesPerInstance(1)
                .blendMode(DEFAULT_ALPHA_BLEND)
                .dynamicBlend(true)
                .stencilMode(StencilMode.INHERIT)
                .alphaTestMode(AlphaTestMode.INHERIT)
                .textureSlotCount(1)
                .build();
    }

    public static <P> boolean trySubmit(final List<P> passes,
                                        final Function<? super P, ? extends List<? extends GlyphVertices>> glyphs,
                                        final boolean atlas, final int blendSrc, final int blendDst) {
        if (!GlDispatch.canSubmitOwnedDraw()) {
            return false;
        }
        final FontTextDraw draw = FontTextDraw.capture(passes, glyphs, atlas, blendSrc, blendDst);
        if (draw == null) {
            return false;
        }
        final ModernPipelines pipelines = resolveModernPipelinesIfAvailable(atlas);
        if (pipelines != null) {
            final RenderPipeline pipeline = atlas ? pipelines.alphaPipeline() : pipelines.rgbaPipeline();
            submitModernDraw(draw, pipeline, atlas, blendSrc, blendDst);
            draw.updateRecordingState(BridgeSupport.recordingContext());
            return true;
        }
        GlDispatch.submit(VertexBatchCommand.owned(draw::replay), GlDispatch.STATE_IMPACT_NONE);
        draw.updateRecordingState(BridgeSupport.recordingContext());
        scheduleModernProbeIfNeeded();
        return true;
    }

    /**
     * 提交不可变的相对坐标紧凑文本布局，仅传入本次绘制的平移与三色参数。
     * 必须在主录制线程调用；{@code text} 底层数组提交后不得再被修改。
     */
    public static boolean trySubmit(final @Nullable PackedText text,
                                    final float offsetX,
                                    final float offsetY,
                                    final int shadowColor,
                                    final int strokeColor,
                                    final int fillColor,
                                    final boolean atlas,
                                    final int blendSrc,
                                    final int blendDst) {
        if (text == null || text.isEmpty() || !GlDispatch.canSubmitOwnedDraw()) {
            return false;
        }
        final ModernPipelines pipelines = resolveModernPipelinesIfAvailable(atlas);
        if (pipelines != null) {
            final RenderPipeline pipeline = atlas ? pipelines.alphaPipeline() : pipelines.rgbaPipeline();
            submitModernPacked(text, offsetX, offsetY, shadowColor, strokeColor, fillColor,
                    atlas, blendSrc, blendDst, pipeline);
            FontTextDraw.updateRecordingState(BridgeSupport.recordingContext(), text, atlas, blendSrc, blendDst);
            return true;
        }
        final FontTextDraw draw = FontTextDraw.fromPacked(
                text, offsetX, offsetY, shadowColor, strokeColor, fillColor, atlas, blendSrc, blendDst);
        GlDispatch.submit(VertexBatchCommand.owned(draw::replay), GlDispatch.STATE_IMPACT_NONE);
        draw.updateRecordingState(BridgeSupport.recordingContext());
        scheduleModernProbeIfNeeded();
        return true;
    }

    private static @Nullable ModernPipelines resolveModernPipelinesIfAvailable(final boolean atlas) {
        if (!modernReady || BridgeSupport.isCompilingDisplayList()) {
            return null;
        }
        final ModernPipelines pipelines = modernPipelines;
        if (pipelines == null
                || pipelines.contextToken() != BridgeSupport.mainGlContextToken()
                || pipelines.contextEpoch() != BridgeSupport.flareHost().contextEpoch()) {
            return null;
        }
        if (!canRecordModernSegment(atlas)) {
            return null;
        }
        return pipelines;
    }

    private static boolean canRecordModernSegment(final boolean atlas) {
        return BridgeSupport.simulatedState().canRecordFontModernSegment(atlas);
    }

    private static void submitModernPacked(final PackedText text,
                                           final float offsetX,
                                           final float offsetY,
                                           final int shadowColor,
                                           final int strokeColor,
                                           final int fillColor,
                                           final boolean atlas,
                                           final int blendSrc,
                                           final int blendDst,
                                           final RenderPipeline pipeline) {
        final BlendMode blendMode = resolveBlendMode(blendSrc, blendDst);
        final CommandEncoder encoder = ENCODER_POOL.acquire();
        final FontTextDraw.ExitStateScratch exit = EXIT_SCRATCH.get();
        final CommandSegment segment;
        try {
            FontTextDraw.encodeModernInto(
                    text, offsetX, offsetY, shadowColor, strokeColor, fillColor,
                    atlas, pipeline, blendMode, encoder, exit);
            if (!exit.hasQuads) {
                ENCODER_POOL.releaseUnused(encoder);
                return;
            }
            recordExitState(encoder, atlas, exit.hasLastTexture, exit.lastTextureId, blendSrc, blendDst, exit.lastColor);
            segment = ENCODER_POOL.sealToPool(encoder);
        } catch (RuntimeException | Error e) {
            if (!encoder.isSealed()) {
                ENCODER_POOL.releaseUnused(encoder);
            }
            throw e;
        }
        submitSegmentSafely(segment);
    }

    private static void submitModernDraw(final FontTextDraw draw,
                                         final RenderPipeline pipeline,
                                         final boolean atlas,
                                         final int blendSrc,
                                         final int blendDst) {
        final BlendMode blendMode = resolveBlendMode(blendSrc, blendDst);
        final CommandEncoder encoder = ENCODER_POOL.acquire();
        final FontTextDraw.ExitStateScratch exit = EXIT_SCRATCH.get();
        final CommandSegment segment;
        try {
            draw.encodeModernInto(pipeline, blendMode, encoder, exit);
            if (!exit.hasQuads) {
                ENCODER_POOL.releaseUnused(encoder);
                return;
            }
            recordExitState(encoder, atlas, exit.hasLastTexture, exit.lastTextureId, blendSrc, blendDst, exit.lastColor);
            segment = ENCODER_POOL.sealToPool(encoder);
        } catch (RuntimeException | Error e) {
            if (!encoder.isSealed()) {
                ENCODER_POOL.releaseUnused(encoder);
            }
            throw e;
        }
        submitSegmentSafely(segment);
    }

    private static void recordExitState(final CommandEncoder encoder,
                                        final boolean atlas,
                                        final boolean hasLastTexture,
                                        final int lastTextureId,
                                        final int blendSrc,
                                        final int blendDst,
                                        final int lastColor) {
        final Object key = atlas ? LEGACY_EXIT_KEY_ATLAS : LEGACY_EXIT_KEY_RGBA;
        encoder.recordDeferredLegacyExit(key, () -> applyLegacyExitState(atlas, hasLastTexture, lastTextureId, blendSrc, blendDst, lastColor));
    }

    private static void submitSegmentSafely(final CommandSegment segment) {
        try {
            BridgeSupport.submitCommandSegment(segment);
        } catch (RuntimeException | Error e) {
            segment.release();
            throw e;
        }
    }

    private static BlendMode resolveBlendMode(final int blendSrc, final int blendDst) {
        if (blendSrc == GL11.GL_SRC_ALPHA) {
            if (blendDst == GL11.GL_ONE_MINUS_SRC_ALPHA) {
                return DEFAULT_ALPHA_BLEND;
            }
            if (blendDst == GL11.GL_ONE) {
                return DEFAULT_ADDITIVE_BLEND;
            }
        }
        return BlendMode.ofInheritingEquation(blendSrc, blendDst);
    }

    private static void applyLegacyExitState(final boolean atlas,
                                             final boolean hasLastTexture,
                                             final int lastTextureId,
                                             final int blendSrc,
                                             final int blendDst,
                                             final int lastColor) {
        final FlareGlHost host = BridgeSupport.flareHost();
        final GlBackend backend = host.backend();
        final GlStateTracker tracker = host.stateTracker();
        if (atlas) {
            if (!tracker.isLegacyActiveTextureUnitKnown() || tracker.legacyActiveTextureUnit() != GL13.GL_TEXTURE0) {
                backend.activeTexture(GL13.GL_TEXTURE0);
                BridgeSupport.onExecutedActiveTexture(GL13.GL_TEXTURE0);
            }
            if (!tracker.isLegacyTexture2dEnableKnown(0) || !tracker.isLegacyTexture2dEnabled(0)) {
                backend.enable(GL11.GL_TEXTURE_2D);
                BridgeSupport.onExecutedEnable(GL11.GL_TEXTURE_2D);
            }
            if (hasLastTexture
                    && (!tracker.isLegacyTexture2dKnown(0) || tracker.legacyBoundTexture2d(0) != lastTextureId)) {
                backend.bindTexture2d(lastTextureId);
                BridgeSupport.onExecutedBindTexture(GL11.GL_TEXTURE_2D, lastTextureId);
            }
        }
        final BlendMode legacyBlend = tracker.legacyBlendMode();
        if (!tracker.isLegacyBlendFuncKnown()
                || legacyBlend.srcRgb() != blendSrc
                || legacyBlend.dstRgb() != blendDst
                || legacyBlend.srcAlpha() != blendSrc
                || legacyBlend.dstAlpha() != blendDst) {
            backend.blendFuncSeparate(blendSrc, blendDst, blendSrc, blendDst);
            BridgeSupport.onExecutedBlendFunc(blendSrc, blendDst);
        }
        if (!tracker.isLegacyBlendEnableKnown() || legacyBlend.enabled()) {
            backend.disable(GL11.GL_BLEND);
            BridgeSupport.onExecutedDisable(GL11.GL_BLEND);
        }
        LegacyFixedFunctionDraw.color4ub(
                (byte) (lastColor >>> 16),
                (byte) (lastColor >>> 8),
                (byte) lastColor,
                (byte) (lastColor >>> 24));
        GlDispatch.onExternalGlStateChange();
    }

    private static void scheduleModernProbeIfNeeded() {
        if (modernReady) {
            return;
        }
        if (!PROBE_SCHEDULED.compareAndSet(false, true)) {
            return;
        }
        try {
            GlDispatch.submit(FontDraw::probeModernPipelinesOnRenderThread, GlDispatch.STATE_IMPACT_NONE);
        } catch (RuntimeException | Error e) {
            PROBE_SCHEDULED.set(false);
            throw e;
        }
    }

    private static void probeModernPipelinesOnRenderThread() {
        if (BridgeSupport.isCompilingDisplayList()) {
            PROBE_SCHEDULED.set(false);
            return;
        }
        final FlareGlHost host = BridgeSupport.flareHost();
        final Object token = BridgeSupport.mainGlContextToken();
        final int epoch = host.contextEpoch();
        final ModernPipelines current = modernPipelines;
        if (current != null && current.contextToken() == token && current.contextEpoch() == epoch) {
            modernReady = true;
            return;
        }
        final GlCapabilitiesProfile caps = host.capabilities();
        if (!caps.gl33() || BridgeSupport.driverProfile().isWindowsIntel()) {
            modernReady = false;
            return;
        }
        final GlStateTracker tracker = host.stateTracker();
        final StreamingRingBuffer sharedRing = host.streamingBuffer();
        try {
            tracker.ensureLegacy();
            tracker.captureLegacyArrayBufferIfUnknown();
            final int vboId = sharedRing.ensureInitialized();
            if (sharedRing.lastUploadBoundArrayBuffer()) {
                tracker.onModernArrayBufferBound(vboId);
            }
            RenderPipeline alphaPipeline = registeredAlphaPipeline;
            if (alphaPipeline == null) {
                alphaPipeline = host.registerPipeline(buildAlphaPipelineDescriptor());
                registeredAlphaPipeline = alphaPipeline;
            }
            RenderPipeline rgbaPipeline = registeredRgbaPipeline;
            if (rgbaPipeline == null) {
                rgbaPipeline = host.registerPipeline(buildRgbaPipelineDescriptor());
                registeredRgbaPipeline = rgbaPipeline;
            }
            host.replaySession().preparePipeline(alphaPipeline, vboId, 0L);
            host.replaySession().preparePipeline(rgbaPipeline, vboId, 0L);
            modernPipelines = new ModernPipelines(token, epoch, alphaPipeline, rgbaPipeline);
            modernReady = true;
        } catch (RuntimeException e) {
            modernReady = false;
            LOGGER.warn("[SSOptimizer] 字体现代着色器初始化失败，回退至固定管线路径", e);
        } finally {
            tracker.ensureLegacy();
        }
    }

    /**
     * 按原绘制顺序提供四组位置及 UV、ARGB 颜色及纹理 ID。实例必须允许渲染线程延后读取。
     */
    public interface GlyphVertices {

        float x1();

        float y1();

        float u1();

        float v1();

        float x2();

        float y2();

        float u2();

        float v2();

        float x3();

        float y3();

        float u3();

        float v3();

        float x4();

        float y4();

        float u4();

        float v4();

        int color();

        int textureId();

    }

    /**
     * 不可变的紧凑文本几何与纹理分段数据，允许跨帧缓存并由渲染线程延后读取。
     * <p>
     * 当 {@code axisAligned} 为 {@code true} 时，每个 quad 占 8 个 float：
     * {@code [x0, yTop, x1, yBottom, u0, v0, u1, v1]}；
     * 否则占 16 个 float，依次存 4 个顶点的 {@code (x, y, u, v)}。
     */
    public static final class PackedText {

        public static final byte COLOR_ROLE_SHADOW   = 0;
        public static final byte COLOR_ROLE_STROKE   = 1;
        public static final byte COLOR_ROLE_FILL     = 2;
        public static final byte COLOR_ROLE_PER_QUAD = 3;

        public static final int AXIS_ALIGNED_STRIDE = 8;
        public static final int SHEARED_STRIDE      = 16;

        public static final PackedText EMPTY = new PackedText(
                new float[0], true, 0, new int[0], new int[0], new byte[0], null);

        final float[] geometry;
        final boolean axisAligned;
        final int     quadCount;
        final int[]   runTextureIds;
        final int[]   runEndQuads;
        final byte[]  runColorRoles;

        final int @Nullable [] perQuadColors;

        final int     lastTextureId;
        final boolean singleTexture;
        final int     firstNonEmptyTextureId;
        final int     lastNonEmptyRunIndex;
        final int     lastNonEmptyEndQuad;
        final int     totalEffectiveQuads;

        /**
         * 二次命中同参绘制时缓存的交错顶点字节快照（仅主录制线程读写，单条上限 512 quad）。
         */
        boolean vertexCacheObserved;
        int     cachedOffsetXBits;
        int     cachedOffsetYBits;
        int     cachedShadowColor;
        int     cachedStrokeColor;
        int     cachedFillColor;
        boolean cachedVertexReady;

        byte @Nullable [] cachedVertexBytes;

        public PackedText(final float[] geometry,
                          final boolean axisAligned,
                          final int quadCount,
                          final int[] runTextureIds,
                          final int[] runEndQuads,
                          final byte[] runColorRoles,
                          final int @Nullable [] perQuadColors) {
            final int stride = axisAligned ? AXIS_ALIGNED_STRIDE : SHEARED_STRIDE;
            if (quadCount < 0 || geometry.length < quadCount * stride) {
                throw new IllegalArgumentException("紧凑文本几何数组长度不足: quads=" + quadCount + " len=" + geometry.length);
            }
            if (runTextureIds.length != runEndQuads.length || runTextureIds.length != runColorRoles.length) {
                throw new IllegalArgumentException("紧凑文本分段数组长度不一致");
            }
            if (perQuadColors != null && perQuadColors.length < quadCount) {
                throw new IllegalArgumentException("逐字颜色数组长度不足: quads=" + quadCount + " len=" + perQuadColors.length);
            }
            this.geometry = geometry;
            this.axisAligned = axisAligned;
            this.quadCount = quadCount;
            this.runTextureIds = runTextureIds;
            this.runEndQuads = runEndQuads;
            this.runColorRoles = runColorRoles;
            this.perQuadColors = perQuadColors;
            this.lastTextureId = runTextureIds.length == 0 ? 0 : runTextureIds[runTextureIds.length - 1];

            boolean allSameTex = true;
            boolean hasFirstTex = false;
            int firstTex = 0;
            int lastRun = -1;
            int lastEnd = 0;
            int effectiveQuads = 0;
            int prevEnd = 0;
            for (int r = 0; r < runEndQuads.length; r++) {
                final int end = runEndQuads[r];
                if (end <= prevEnd) {
                    continue;
                }
                effectiveQuads += end - prevEnd;
                prevEnd = end;
                lastRun = r;
                lastEnd = end;
                final int tex = runTextureIds[r];
                if (!hasFirstTex) {
                    firstTex = tex;
                    hasFirstTex = true;
                } else if (tex != firstTex) {
                    allSameTex = false;
                }
            }
            this.singleTexture = allSameTex;
            this.firstNonEmptyTextureId = firstTex;
            this.lastNonEmptyRunIndex = lastRun;
            this.lastNonEmptyEndQuad = lastEnd;
            this.totalEffectiveQuads = effectiveQuads;
        }

        public boolean isEmpty() {
            return quadCount == 0 || runEndQuads.length == 0;
        }

        public boolean axisAligned() {
            return axisAligned;
        }

        public int quadCount() {
            return quadCount;
        }

        public int runCount() {
            return runEndQuads.length;
        }

        public int runTextureId(final int runIndex) {
            return runTextureIds[runIndex];
        }

        public int runEndQuad(final int runIndex) {
            return runEndQuads[runIndex];
        }

        public byte runColorRole(final int runIndex) {
            return runColorRoles[runIndex];
        }

        public int lastTextureId() {
            return lastTextureId;
        }

        public float[] geometry() {
            return geometry;
        }

        public int @Nullable [] perQuadColors() {
            return perQuadColors;
        }

    }

}
