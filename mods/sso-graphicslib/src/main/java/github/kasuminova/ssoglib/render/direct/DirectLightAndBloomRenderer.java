package github.kasuminova.ssoglib.render.direct;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.host.ReplaySession;
import github.kasuminova.flare2d.memory.NativeDirectBuffers;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlStateTracker;
import github.kasuminova.flare2d.state.StencilMode;
import github.kasuminova.ssoglib.pipeline.LightBatchPacker;
import github.kasuminova.ssoglib.pipeline.LightFrameData;
import github.kasuminova.ssoglib.render.GlibRuntimeBridge;
import github.kasuminova.ssoglib.render.GlibShaderSources;
import github.kasuminova.ssoptimizer.api.render.RenderThreadExecutor;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.List;

/**
 * 位于 transformerExclusions 内的 OpenGL 3.1+ 全屏光照与 Bloom 渲染器，全部着色器管线、
 * 状态保存恢复与缓冲操作经 Flare2D 的 {@link FlareGlHost}、{@link CommandEncoder} 与 {@link ReplaySession} 执行。
 * 所有含 GL 调用的方法必须仅由 {@link RenderThreadExecutor} 调度到真实 GL 上下文线程上执行。
 */
public final class DirectLightAndBloomRenderer {

    private static final Logger LOGGER = Logger.getLogger(DirectLightAndBloomRenderer.class);

    private static final int          RGBA32F_TEX_WIDTH   = LightBatchPacker.MAX_LIGHTS * 3;
    private static final List<String> SINGLE_COLOR_OUTPUT = List.of("oColor");

    private final LightFrameData.Pool framePool;

    private final FlareGlHost    host;
    private final boolean        ownsHost;
    private final GlBackend      backend;
    private final GlStateTracker stateTracker;
    private final ReplaySession  replaySession;
    private final CommandEncoder encoder;

    private NativeDirectBuffers.@Nullable Lease tex1dUploadLease;

    private @Nullable ByteBuffer  tex1dUploadBytes;
    private @Nullable FloatBuffer tex1dUploadFloats;

    private final int[]     texSlotScratch  = new int[5];
    private final int[]     savedViewport   = new int[4];
    private final float[]   savedClearColor = new float[4];
    private final boolean[] savedColorMask  = new boolean[4];

    private float @Nullable [] pendingLightData;

    private int pendingLightFloatCount;

    private final CommandEncoder.InstanceWriter uboLightWriter = this::writeUboLightData;

    private boolean frameUboSaved;
    private int     prevGenericUbo;
    private boolean frameTex1dSaved;
    private int     prevTex1dUnit2;

    private boolean ready;
    private int     initializedContextEpoch;
    private boolean normalMode;
    private boolean useUbo;
    private int     uboBinding = -1;
    private int     uboId;
    private int     dataTexId;

    private @Nullable RenderPipeline lightPipeline;

    private int   uVisibleUv   = -1;
    private int   uRanges      = -1;
    private int   uHdr         = -1;
    private float lastHdrScale = Float.NaN;

    private boolean bloomReady;

    private @Nullable RenderPipeline horizPipeline;
    private @Nullable RenderPipeline vertPipeline;
    private @Nullable RenderPipeline compositePipeline;

    private int   uHorizVisibleUv   = -1;
    private int   uHorizScreen      = -1;
    private int   uVertVisibleUv    = -1;
    private int   uVertScreen       = -1;
    private int   uCompVisibleUv    = -1;
    private float bloomWidth;
    private float bloomHeight;
    private float lastBloomVisibleU = Float.NaN;
    private float lastBloomVisibleV = Float.NaN;

    public DirectLightAndBloomRenderer(LightFrameData.Pool framePool) {
        this(framePool, GlibRuntimeBridge.flareHost());
    }

    public DirectLightAndBloomRenderer(LightFrameData.Pool framePool, @Nullable FlareGlHost flareHost) {
        this.framePool = framePool;
        if (flareHost != null) {
            this.host = flareHost;
            this.ownsHost = false;
        } else {
            this.host = FlareGlHost.createLwjgl3();
            this.ownsHost = true;
        }
        this.backend = this.host.backend();
        this.stateTracker = this.host.stateTracker();
        this.replaySession = this.host.replaySession();
        this.encoder = this.host.createEncoder();
    }

    public boolean initialize(boolean normalEnabled, float squareTrans, float initialHdrScale,
                              float specMult, float specHard, float visibleU, float visibleV,
                              boolean initBloom, int bloomQuality, float bloomW, float bloomH,
                              float bloomScale, float bloomIntensity, float hdrMultiplier) {
        destroyResources();
        if (ownsHost) {
            stateTracker.invalidateLegacyUnknown();
        }
        GlCapabilitiesProfile caps = host.capabilities();
        if (!caps.gl31()) {
            LOGGER.warn("[SSO-GraphicsLib] OpenGL 版本低于 3.1，全屏光照与 Bloom 将退回 GraphicsLib 原版渲染路径");
            return false;
        }
        normalMode = normalEnabled;
        initializedContextEpoch = host.contextEpoch();

        boolean initUboSaved = false;
        int initPrevGenericUbo = 0;
        boolean initTex1dSaved = false;
        int initPrevTex1d = 0;

        try {
            int maxUboBytes = caps.maxUniformBlockSize();
            int maxUboBindings = caps.maxUniformBufferBindings();
            // 选用最高可用槽位，避免覆盖 BoxUtil 等渲染框架在 0 号等低编号槽位上的持久 UBO。
            uboBinding = maxUboBindings >= 2 ? (maxUboBindings - 1) : -1;
            useUbo = maxUboBytes >= LightBatchPacker.MAX_UBO_BYTES && uboBinding > 0;

            String lightFrag = normalEnabled
                    ? GlibShaderSources.buildLightsNormalFrag(useUbo)
                    : GlibShaderSources.buildLightsFlatFrag(useUbo);
            RenderPipeline pipeline = host.registerPipeline(buildFullscreenPipelineDescriptor(
                    normalEnabled ? "direct-lights-normal" : "direct-lights-flat",
                    lightFrag,
                    List.of(),
                    normalEnabled ? 5 : 2
            ));
            lightPipeline = pipeline;
            replaySession.preparePipeline(pipeline, 0, 0L);

            setUniform1iIfPresent(pipeline, "uTex", 0);
            setUniform1iIfPresent(pipeline, "uBuf", 1);
            if (normalEnabled) {
                setUniform1iIfPresent(pipeline, "uNormal", 3);
                setUniform1iIfPresent(pipeline, "uSurface", 4);
                setUniform1fIfPresent(pipeline, "uSpecHard", specHard);
            }
            setUniform1fIfPresent(pipeline, "uTrans", squareTrans);
            uHdr = pipeline.uniformLocation("uHdr");
            if (uHdr >= 0) {
                backend.uniform1f(uHdr, initialHdrScale);
            }
            lastHdrScale = initialHdrScale;
            setUniform1fIfPresent(pipeline, "uSpecMult", specMult);
            uVisibleUv = pipeline.uniformLocation("uVisibleUv");
            uRanges = pipeline.uniformLocation("uRanges");
            if (uVisibleUv >= 0) {
                backend.uniform2f(uVisibleUv, visibleU, visibleV);
            }

            if (useUbo) {
                int blockIndex = backend.getUniformBlockIndex(pipeline.programId(), "LightBlock");
                if (blockIndex == GL31.GL_INVALID_INDEX) {
                    LOGGER.warn("[SSO-GraphicsLib] 直接光照着色器未找到 LightBlock，将退回 GraphicsLib 原版渲染路径");
                    destroyResources();
                    return false;
                }
                backend.uniformBlockBinding(pipeline.programId(), blockIndex, uboBinding);
                initPrevGenericUbo = readLegacyUniformBufferBinding();
                initUboSaved = true;
                uboId = backend.createBuffer();
                backend.bindBuffer(GL31.GL_UNIFORM_BUFFER, uboId);
                backend.bufferData(GL31.GL_UNIFORM_BUFFER, LightBatchPacker.MAX_UBO_BYTES, GL15.GL_STREAM_DRAW);
                backend.bindBuffer(GL31.GL_UNIFORM_BUFFER, initPrevGenericUbo);
            } else {
                setUniform1iIfPresent(pipeline, "uLightDataTex", 2);
                initPrevTex1d = backend.getInteger(GL11.GL_TEXTURE_BINDING_1D);
                initTex1dSaved = true;
                dataTexId = backend.createTexture();
                backend.bindTexture(GL11.GL_TEXTURE_1D, dataTexId);
                backend.texImage1dNull(GL11.GL_TEXTURE_1D, 0, GL30.GL_RGBA32F, RGBA32F_TEX_WIDTH,
                        GL11.GL_RGBA, GL11.GL_FLOAT);
                backend.texParameteri(GL11.GL_TEXTURE_1D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
                backend.texParameteri(GL11.GL_TEXTURE_1D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
                backend.texParameteri(GL11.GL_TEXTURE_1D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
                backend.bindTexture(GL11.GL_TEXTURE_1D, initPrevTex1d);
            }

            if (initBloom) {
                initBloomPrograms(bloomQuality, bloomW, bloomH, visibleU, visibleV,
                        bloomScale, bloomIntensity, hdrMultiplier);
            }

            ready = true;
            return true;
        } catch (RuntimeException | Error failure) {
            LOGGER.warn("[SSO-GraphicsLib] 直接原子光照与 Bloom 管线初始化异常，将退回 GraphicsLib 原版渲染路径", failure);
            destroyResources();
            return false;
        } finally {
            if (initUboSaved) {
                backend.bindBuffer(GL31.GL_UNIFORM_BUFFER, initPrevGenericUbo);
            }
            if (initTex1dSaved) {
                backend.bindTexture(GL11.GL_TEXTURE_1D, initPrevTex1d);
            }
            stateTracker.invalidateModernBindings();
            stateTracker.ensureLegacy();
        }
    }

    public boolean isReady() {
        return ready
                && initializedContextEpoch != 0
                && initializedContextEpoch == host.contextEpoch()
                && lightPipeline != null
                && lightPipeline.isReady();
    }

    public boolean isBloomReady() {
        return bloomReady
                && horizPipeline != null && horizPipeline.isReady()
                && vertPipeline != null && vertPipeline.isReady()
                && compositePipeline != null && compositePipeline.isReady();
    }

    public int uboBinding() {
        return useUbo ? uboBinding : -1;
    }

    public String modeSummary() {
        String slotDesc = useUbo ? ("uboSlot=" + uboBinding) : "tex1D";
        return "direct-atomic(" + slotDesc
                + ", bloom=" + bloomReady
                + ", sharedFlareHost=" + (!ownsHost) + ")";
    }

    public void renderFrameAndRecycle(@Nullable LightFrameData data) {
        if (data == null) {
            return;
        }
        boolean stateEntered = false;
        boolean fboSaved = false;
        int prevDrawFbo = 0;
        int prevReadFbo = 0;
        boolean viewportSaved = false;
        boolean depthWasEnabled = false;
        boolean scissorWasEnabled = false;
        boolean cullWasEnabled = false;
        boolean clearColorSaved = false;
        frameUboSaved = false;
        prevGenericUbo = 0;
        frameTex1dSaved = false;
        prevTex1dUnit2 = 0;

        try {
            RenderPipeline activeLightPipeline = lightPipeline;
            if (!isReady() || activeLightPipeline == null || data.screenTex() <= 0 || data.rttWidth() <= 0 || data.rttHeight() <= 0) {
                return;
            }
            if (ownsHost) {
                stateTracker.invalidateLegacyUnknown();
            }
            stateEntered = true;
            boolean runBloom = data.bloomEnabled() && isBloomReady();

            replaySession.flushOpenBatch();
            stateTracker.ensureLegacy();

            if (stateTracker.isLegacyDrawFramebufferKnown()) {
                prevDrawFbo = stateTracker.legacyDrawFramebuffer();
            } else {
                prevDrawFbo = backend.getInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
                stateTracker.onLegacyBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
            }
            if (stateTracker.isLegacyReadFramebufferKnown()) {
                prevReadFbo = stateTracker.legacyReadFramebuffer();
            } else {
                prevReadFbo = backend.getInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
                stateTracker.onLegacyBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevReadFbo);
            }
            fboSaved = true;

            backend.getIntegerv(GL11.GL_VIEWPORT, savedViewport);
            viewportSaved = true;

            if (!stateTracker.isLegacyColorMaskKnown()) {
                backend.getBooleanv(GL11.GL_COLOR_WRITEMASK, savedColorMask);
                stateTracker.onLegacyColorMask(
                        savedColorMask[0], savedColorMask[1], savedColorMask[2], savedColorMask[3]);
            }
            if (runBloom || data.extraScreenClear()) {
                backend.getFloatv(GL11.GL_COLOR_CLEAR_VALUE, savedClearColor);
                clearColorSaved = true;
            }

            depthWasEnabled = backend.isEnabled(GL11.GL_DEPTH_TEST);
            if (depthWasEnabled) {
                backend.disable(GL11.GL_DEPTH_TEST);
            }
            scissorWasEnabled = backend.isEnabled(GL11.GL_SCISSOR_TEST);
            if (scissorWasEnabled) {
                backend.disable(GL11.GL_SCISSOR_TEST);
            }
            cullWasEnabled = backend.isEnabled(GL11.GL_CULL_FACE);
            if (cullWasEnabled) {
                backend.disable(GL11.GL_CULL_FACE);
            }

            // 显式切回 FBO 0，确保始终从主帧缓冲抓取当前画面。
            backend.bindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
            texSlotScratch[0] = data.screenTex();
            stateTracker.enterModern(
                    activeLightPipeline.programId(),
                    activeLightPipeline.vaoId(),
                    BlendMode.DISABLED,
                    StencilMode.DISABLED,
                    AlphaTestMode.INHERIT,
                    texSlotScratch,
                    1);
            copyMainScreenTexture(data);

            float hdrScale = runBloom ? (1.0f / 16.0f) : 1.0f;
            float visibleU = data.visibleU();
            float visibleV = data.visibleV();

            if (runBloom) {
                backend.bindFramebuffer(GL30.GL_FRAMEBUFFER, data.hdrBufferId());
                backend.viewport(0, 0, data.physW(), data.physH());
                setColorMask(true, true, true, false);
                backend.clearColor(0.0f, 0.0f, 0.0f, 0.0f);
                backend.clear(GL11.GL_COLOR_BUFFER_BIT);
            } else {
                backend.bindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
                backend.viewport(0, 0, data.physW(), data.physH());
                setColorMask(true, true, true, true);
                if (data.extraScreenClear()) {
                    backend.clearColor(0.0f, 0.0f, 0.0f, 0.0f);
                    backend.clear(GL11.GL_COLOR_BUFFER_BIT);
                }
            }

            renderLightPass(activeLightPipeline, data, visibleU, visibleV, hdrScale);

            if (runBloom) {
                renderBloomPasses(data, visibleU, visibleV);
            }
        } catch (RuntimeException | Error failure) {
            LOGGER.error("[SSO-GraphicsLib] 直接原子光照与 Bloom 渲染异常", failure);
            throw failure;
        } finally {
            if (stateEntered) {
                restoreGlState(
                        fboSaved, prevDrawFbo, prevReadFbo,
                        viewportSaved, clearColorSaved,
                        depthWasEnabled, scissorWasEnabled, cullWasEnabled);
            }
            framePool.recycle(data);
        }
    }

    public void destroy() {
        boolean sameContext = initializedContextEpoch == 0 || initializedContextEpoch == host.contextEpoch();
        try {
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
        } finally {
            if (tex1dUploadLease != null) {
                tex1dUploadLease.close();
                tex1dUploadLease = null;
                tex1dUploadBytes = null;
                tex1dUploadFloats = null;
            }
        }
    }

    private void destroyResources() {
        boolean sameContext = initializedContextEpoch != 0 && initializedContextEpoch == host.contextEpoch();
        ready = false;
        initializedContextEpoch = 0;
        encoder.reset();
        bloomReady = false;
        useUbo = false;
        uboBinding = -1;
        uHdr = -1;
        uVisibleUv = -1;
        uRanges = -1;
        uHorizVisibleUv = -1;
        uHorizScreen = -1;
        uVertVisibleUv = -1;
        uVertScreen = -1;
        uCompVisibleUv = -1;
        lastHdrScale = Float.NaN;
        lastBloomVisibleU = Float.NaN;
        lastBloomVisibleV = Float.NaN;

        if (lightPipeline != null) {
            host.unregisterPipeline(lightPipeline);
            lightPipeline = null;
        }
        if (horizPipeline != null) {
            host.unregisterPipeline(horizPipeline);
            horizPipeline = null;
        }
        if (vertPipeline != null) {
            host.unregisterPipeline(vertPipeline);
            vertPipeline = null;
        }
        if (compositePipeline != null) {
            host.unregisterPipeline(compositePipeline);
            compositePipeline = null;
        }
        if (uboId != 0) {
            if (sameContext) {
                backend.deleteBuffer(uboId);
            }
            uboId = 0;
        }
        if (dataTexId != 0) {
            if (sameContext) {
                backend.deleteTexture(dataTexId);
            }
            dataTexId = 0;
        }
    }

    private void initBloomPrograms(int quality, float bloomW, float bloomH,
                                   float visibleU, float visibleV,
                                   float bloomScale, float bloomIntensity, float hdrMultiplier) {
        bloomWidth = Math.max(1.0f, bloomW);
        bloomHeight = Math.max(1.0f, bloomH);

        RenderPipeline horiz = host.registerPipeline(buildFullscreenPipelineDescriptor(
                "direct-bloom-horiz",
                GlibShaderSources.buildBloomHorizFrag(quality),
                List.of("uTex"),
                1
        ));
        horizPipeline = horiz;
        replaySession.preparePipeline(horiz, 0, 0L);
        uHorizScreen = horiz.uniformLocation("uScreen");
        uHorizVisibleUv = horiz.uniformLocation("uVisibleUv");
        if (uHorizScreen >= 0) {
            backend.uniform2f(uHorizScreen, bloomWidth, visibleU);
        }
        setUniform1fIfPresent(horiz, "uHdr", hdrMultiplier);
        setUniform1fIfPresent(horiz, "uScale", bloomScale);
        if (uHorizVisibleUv >= 0) {
            backend.uniform2f(uHorizVisibleUv, visibleU, visibleV);
        }

        RenderPipeline vert = host.registerPipeline(buildFullscreenPipelineDescriptor(
                "direct-bloom-vert",
                GlibShaderSources.buildBloomVertFrag(quality),
                List.of("uTex"),
                1
        ));
        vertPipeline = vert;
        replaySession.preparePipeline(vert, 0, 0L);
        uVertScreen = vert.uniformLocation("uScreen");
        uVertVisibleUv = vert.uniformLocation("uVisibleUv");
        if (uVertScreen >= 0) {
            backend.uniform2f(uVertScreen, bloomHeight, visibleV);
        }
        setUniform1fIfPresent(vert, "uIntensity", bloomIntensity);
        setUniform1fIfPresent(vert, "uScale", bloomScale);
        if (uVertVisibleUv >= 0) {
            backend.uniform2f(uVertVisibleUv, visibleU, visibleV);
        }

        RenderPipeline comp = host.registerPipeline(buildFullscreenPipelineDescriptor(
                "direct-bloom-composite",
                GlibShaderSources.BLOOM_COMPOSITE_FRAG,
                List.of("uTex", "uGlow"),
                2
        ));
        compositePipeline = comp;
        replaySession.preparePipeline(comp, 0, 0L);
        uCompVisibleUv = comp.uniformLocation("uVisibleUv");
        setUniform1fIfPresent(comp, "uHdr", hdrMultiplier);
        if (uCompVisibleUv >= 0) {
            backend.uniform2f(uCompVisibleUv, visibleU, visibleV);
        }

        lastBloomVisibleU = visibleU;
        lastBloomVisibleV = visibleV;
        bloomReady = true;
    }

    private void copyMainScreenTexture(LightFrameData data) {
        // enterModern 在单元 0 已绑定同一纹理时不会切换活跃单元，先经跟踪器切到 GL_TEXTURE0。
        stateTracker.setModernActiveTextureUnit(GL13.GL_TEXTURE0);
        if (data.firstScreenCopy()) {
            backend.copyTexImage2d(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA,
                    0, 0, data.rttWidth(), data.rttHeight(), 0);
        } else {
            backend.copyTexSubImage2d(GL11.GL_TEXTURE_2D, 0,
                    0, 0, 0, 0, data.rttWidth(), data.rttHeight());
        }
    }

    private void renderLightPass(RenderPipeline activeLightPipeline, LightFrameData data,
                                 float visibleU, float visibleV, float hdrScale) {
        int totalLights = data.totalLights();
        int floatCount = data.lightFloatCount();

        texSlotScratch[0] = data.screenTex();
        texSlotScratch[1] = data.fgTex();
        int texCount;
        if (normalMode) {
            stateTracker.captureLegacyTexture2dIfUnknown(2);
            texSlotScratch[2] = stateTracker.legacyBoundTexture2d(2);
            texSlotScratch[3] = data.normalTex();
            texSlotScratch[4] = data.auxTex();
            texCount = 5;
        } else {
            texCount = 2;
        }
        stateTracker.enterModern(
                activeLightPipeline.programId(),
                activeLightPipeline.vaoId(),
                BlendMode.DISABLED,
                StencilMode.DISABLED,
                AlphaTestMode.INHERIT,
                texSlotScratch,
                texCount);

        if (uVisibleUv >= 0) {
            backend.uniform2f(uVisibleUv, visibleU, visibleV);
        }
        if (uRanges >= 0) {
            backend.uniform4i(uRanges, data.dirEnd(), data.pointEnd(), data.lineEnd(), data.coneEnd());
        }
        if (hdrScale != lastHdrScale) {
            if (uHdr >= 0) {
                backend.uniform1f(uHdr, hdrScale);
            }
            lastHdrScale = hdrScale;
        }

        if (useUbo) {
            if (totalLights > 0) {
                uploadLightsToUbo(data.lightDataArray(), floatCount);
            }
            if (!frameUboSaved) {
                prevGenericUbo = readLegacyUniformBufferBinding();
                frameUboSaved = true;
            }
            backend.bindBufferBase(GL31.GL_UNIFORM_BUFFER, uboBinding, uboId);
            backend.bindBuffer(GL31.GL_UNIFORM_BUFFER, prevGenericUbo);
        } else {
            ByteBuffer uploadBytes = null;
            if (totalLights > 0) {
                uploadBytes = ensureTex1dUploadBuffer();
                FloatBuffer uploadFloats = tex1dUploadFloats;
                if (uploadFloats != null) {
                    uploadFloats.clear();
                    uploadFloats.put(data.lightDataArray(), 0, floatCount);
                }
                uploadBytes.position(0).limit(floatCount * Float.BYTES);
            }
            stateTracker.setModernActiveTextureUnit(GL13.GL_TEXTURE2);
            if (!frameTex1dSaved) {
                prevTex1dUnit2 = backend.getInteger(GL11.GL_TEXTURE_BINDING_1D);
                frameTex1dSaved = true;
            }
            backend.bindTexture(GL11.GL_TEXTURE_1D, dataTexId);
            if (totalLights > 0 && uploadBytes != null) {
                backend.texSubImage1d(GL11.GL_TEXTURE_1D, 0, 0, totalLights * 3,
                        GL11.GL_RGBA, GL11.GL_FLOAT, uploadBytes);
            }
        }

        backend.drawArrays(GL11.GL_TRIANGLES, 0, 3);
    }

    private void uploadLightsToUbo(float[] lightData, int floatCount) {
        encoder.reset();
        pendingLightData = lightData;
        pendingLightFloatCount = floatCount;
        try {
            encoder.uploadBuffer(GL31.GL_UNIFORM_BUFFER, uboId, 0L, floatCount * Float.BYTES, uboLightWriter);
            CommandSegment segment = encoder.seal();
            replaySession.executeSegment(segment);
        } finally {
            pendingLightData = null;
            pendingLightFloatCount = 0;
            encoder.reset();
        }
    }

    private void writeUboLightData(ByteBuffer dst, int byteOffset) {
        float[] src = pendingLightData;
        if (src == null) {
            return;
        }
        int count = pendingLightFloatCount;
        FloatBuffer floatDst = dst.duplicate().order(ByteOrder.nativeOrder())
                .position(byteOffset)
                .limit(byteOffset + count * Float.BYTES)
                .asFloatBuffer();
        floatDst.put(src, 0, count);
    }

    private ByteBuffer ensureTex1dUploadBuffer() {
        ByteBuffer existing = tex1dUploadBytes;
        if (existing != null) {
            return existing;
        }
        NativeDirectBuffers.Lease lease = NativeDirectBuffers.borrow(LightBatchPacker.MAX_UBO_BYTES);
        tex1dUploadLease = lease;
        ByteBuffer buf = lease.buffer();
        tex1dUploadBytes = buf;
        tex1dUploadFloats = buf.asFloatBuffer();
        return buf;
    }

    private void renderBloomPasses(LightFrameData data, float visibleU, float visibleV) {
        RenderPipeline horiz = horizPipeline;
        RenderPipeline vert = vertPipeline;
        RenderPipeline comp = compositePipeline;
        if (horiz == null || vert == null || comp == null) {
            return;
        }
        boolean uvChanged = (visibleU != lastBloomVisibleU) || (visibleV != lastBloomVisibleV);

        backend.bindFramebuffer(GL30.GL_FRAMEBUFFER, data.hdrBuffer2Id());
        backend.viewport(0, 0, data.bloomViewportW(), data.bloomViewportH());
        setColorMask(true, true, true, false);
        backend.clearColor(0.0f, 0.0f, 0.0f, 0.0f);
        backend.clear(GL11.GL_COLOR_BUFFER_BIT);
        texSlotScratch[0] = data.hdrTex();
        stateTracker.enterModern(
                horiz.programId(), horiz.vaoId(),
                BlendMode.DISABLED, StencilMode.DISABLED, AlphaTestMode.INHERIT,
                texSlotScratch, 1);
        if (uvChanged) {
            if (uHorizVisibleUv >= 0) {
                backend.uniform2f(uHorizVisibleUv, visibleU, visibleV);
            }
            if (uHorizScreen >= 0) {
                backend.uniform2f(uHorizScreen, bloomWidth, visibleU);
            }
        }
        backend.drawArrays(GL11.GL_TRIANGLES, 0, 3);

        backend.bindFramebuffer(GL30.GL_FRAMEBUFFER, data.hdrBuffer3Id());
        backend.clearColor(0.0f, 0.0f, 0.0f, 0.0f);
        backend.clear(GL11.GL_COLOR_BUFFER_BIT);
        texSlotScratch[0] = data.hdrTex2();
        stateTracker.enterModern(
                vert.programId(), vert.vaoId(),
                BlendMode.DISABLED, StencilMode.DISABLED, AlphaTestMode.INHERIT,
                texSlotScratch, 1);
        if (uvChanged) {
            if (uVertVisibleUv >= 0) {
                backend.uniform2f(uVertVisibleUv, visibleU, visibleV);
            }
            if (uVertScreen >= 0) {
                backend.uniform2f(uVertScreen, bloomHeight, visibleV);
            }
        }
        backend.drawArrays(GL11.GL_TRIANGLES, 0, 3);

        backend.bindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        backend.viewport(0, 0, data.physW(), data.physH());
        setColorMask(true, true, true, true);
        texSlotScratch[0] = data.hdrTex();
        texSlotScratch[1] = data.hdrTex3();
        stateTracker.enterModern(
                comp.programId(), comp.vaoId(),
                BlendMode.DISABLED, StencilMode.DISABLED, AlphaTestMode.INHERIT,
                texSlotScratch, 2);
        if (uvChanged) {
            if (uCompVisibleUv >= 0) {
                backend.uniform2f(uCompVisibleUv, visibleU, visibleV);
            }
            lastBloomVisibleU = visibleU;
            lastBloomVisibleV = visibleV;
        }
        backend.drawArrays(GL11.GL_TRIANGLES, 0, 3);
    }

    private void setColorMask(boolean red, boolean green, boolean blue, boolean alpha) {
        backend.colorMask(red, green, blue, alpha);
        stateTracker.onModernColorMaskChanged(red, green, blue, alpha);
    }

    private void restoreGlState(boolean fboSaved, int prevDrawFbo, int prevReadFbo,
                                boolean viewportSaved, boolean clearColorSaved,
                                boolean depthWasEnabled, boolean scissorWasEnabled, boolean cullWasEnabled) {
        try {
            if (useUbo && frameUboSaved) {
                if (uboBinding >= 0) {
                    backend.bindBufferBase(GL31.GL_UNIFORM_BUFFER, uboBinding, 0);
                }
                backend.bindBuffer(GL31.GL_UNIFORM_BUFFER, prevGenericUbo);
            }
            if (fboSaved) {
                if (prevDrawFbo == prevReadFbo) {
                    backend.bindFramebuffer(GL30.GL_FRAMEBUFFER, prevDrawFbo);
                } else {
                    backend.bindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
                    backend.bindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevReadFbo);
                }
            }
            if (frameTex1dSaved) {
                stateTracker.setModernActiveTextureUnit(GL13.GL_TEXTURE2);
                backend.bindTexture(GL11.GL_TEXTURE_1D, prevTex1dUnit2);
            }
            if (viewportSaved) {
                backend.viewport(savedViewport[0], savedViewport[1], savedViewport[2], savedViewport[3]);
            }
            if (clearColorSaved) {
                backend.clearColor(savedClearColor[0], savedClearColor[1], savedClearColor[2], savedClearColor[3]);
            }
            if (depthWasEnabled) {
                backend.enable(GL11.GL_DEPTH_TEST);
            }
            if (scissorWasEnabled) {
                backend.enable(GL11.GL_SCISSOR_TEST);
            }
            if (cullWasEnabled) {
                backend.enable(GL11.GL_CULL_FACE);
            }
        } finally {
            replaySession.ensureLegacy();
        }
    }

    private int readLegacyUniformBufferBinding() {
        if (stateTracker.isLegacyUniformBufferKnown()) {
            return stateTracker.legacyUniformBuffer();
        }
        int binding = backend.getInteger(GL31.GL_UNIFORM_BUFFER_BINDING);
        stateTracker.onLegacyBindBuffer(GL31.GL_UNIFORM_BUFFER, binding);
        return binding;
    }

    private void setUniform1iIfPresent(RenderPipeline pipeline, String name, int value) {
        int loc = pipeline.uniformLocation(name);
        if (loc >= 0) {
            backend.uniform1i(loc, value);
        }
    }

    private void setUniform1fIfPresent(RenderPipeline pipeline, String name, float value) {
        int loc = pipeline.uniformLocation(name);
        if (loc >= 0) {
            backend.uniform1f(loc, value);
        }
    }

    private static RenderPipelineDescriptor buildFullscreenPipelineDescriptor(String name,
                                                                              String fragSource,
                                                                              List<String> samplerUniforms,
                                                                              int textureSlotCount) {
        ShaderSource shader = new ShaderSource(
                name,
                GlibShaderSources.FULLSCREEN_QUAD_VERT,
                fragSource,
                samplerUniforms,
                SINGLE_COLOR_OUTPUT
        );
        return RenderPipelineDescriptor.builder(name)
                .shader(shader)
                .vertexLayout(VertexLayout.EMPTY)
                .primitiveMode(GL11.GL_TRIANGLES)
                .verticesPerInstance(3)
                .blendMode(BlendMode.DISABLED)
                .stencilMode(StencilMode.DISABLED)
                .alphaTestMode(AlphaTestMode.INHERIT)
                .textureSlotCount(textureSlotCount)
                .texSlotAttributeByteOffset(-1)
                .build();
    }

}
