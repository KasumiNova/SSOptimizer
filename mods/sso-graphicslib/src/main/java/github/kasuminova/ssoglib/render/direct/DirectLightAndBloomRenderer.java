package github.kasuminova.ssoglib.render.direct;

import github.kasuminova.flare2d.FlareDevice;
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
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.ARBFramebufferObject;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.EXTFramebufferObject;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GLContext;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * 位于 transformerExclusions 内的原生 OpenGL 全屏光照与 Bloom 渲染器。
 * 所有含 GL 调用的方法必须仅由 {@link RenderThreadExecutor} 调度到真实 GL 上下文线程上执行。
 */
public final class DirectLightAndBloomRenderer {
    private static final Logger LOGGER = Logger.getLogger(DirectLightAndBloomRenderer.class);

    public static final int FBO_API_CORE = 0;
    public static final int FBO_API_ARB = 1;
    public static final int FBO_API_EXT = 2;

    private static final int RGBA32F_TEX_WIDTH = LightBatchPacker.MAX_LIGHTS * 3;
    private static final int SAVED_ATTRIB_MASK = GL11.GL_VIEWPORT_BIT
            | GL11.GL_COLOR_BUFFER_BIT
            | GL11.GL_ENABLE_BIT
            | GL11.GL_SCISSOR_BIT
            | GL11.GL_TEXTURE_BIT;

    private final LightFrameData.Pool framePool;
    private final GlStateTracker stateTracker;
    private final ByteBuffer uploadBytes = ByteBuffer
            .allocateDirect(LightBatchPacker.MAX_UBO_BYTES)
            .order(ByteOrder.nativeOrder());
    private final FloatBuffer uploadFloats = uploadBytes.asFloatBuffer();
    private final IntBuffer viewportScratch = BufferUtils.createIntBuffer(4);
    private final FloatBuffer clearColorScratch = BufferUtils.createFloatBuffer(4);
    private final int[] texSlotScratch = new int[5];

    private boolean frameUboSaved;
    private int prevGenericUbo;
    private boolean frameTex1dSaved;
    private int prevTex1dUnit2;

    private boolean ready;
    private boolean normalMode;
    private boolean useUbo;
    private int uboBinding = -1;
    private int lightProgram;
    private int uboId;
    private int dataTexId;
    private int emptyVaoId;

    private int uVisibleUv = -1;
    private int uRanges = -1;
    private int uHdr = -1;
    private float lastHdrScale = Float.NaN;

    private boolean bloomReady;
    private int horizProgram;
    private int vertProgram;
    private int compositeProgram;
    private int uHorizVisibleUv = -1;
    private int uHorizScreen = -1;
    private int uVertVisibleUv = -1;
    private int uVertScreen = -1;
    private int uCompVisibleUv = -1;
    private float bloomWidth;
    private float bloomHeight;
    private float lastBloomVisibleU = Float.NaN;
    private float lastBloomVisibleV = Float.NaN;

    public DirectLightAndBloomRenderer(LightFrameData.Pool framePool) {
        this(framePool, GlibRuntimeBridge.flareDevice());
    }

    public DirectLightAndBloomRenderer(LightFrameData.Pool framePool, FlareDevice flareDevice) {
        this.framePool = framePool;
        this.stateTracker = flareDevice != null ? flareDevice.stateTracker() : null;
    }

    public boolean initialize(boolean normalEnabled, float squareTrans, float initialHdrScale,
                              float specMult, float specHard, float visibleU, float visibleV,
                              boolean initBloom, int bloomQuality, float bloomW, float bloomH,
                              float bloomScale, float bloomIntensity, float hdrMultiplier) {
        destroy();
        ContextCapabilities caps = GLContext.getCapabilities();
        if (caps == null || !caps.OpenGL31) {
            LOGGER.warn("[SSO-GraphicsLib] OpenGL 版本低于 3.1，全屏光照与 Bloom 将退回 GraphicsLib 原版渲染路径");
            return false;
        }
        normalMode = normalEnabled;

        boolean useTracker = stateTracker != null;
        boolean initUboSaved = false;
        int initPrevGenericUbo = 0;
        boolean initTex1dSaved = false;
        int initPrevTex1d = 0;

        try {
            int maxUboBytes = GL11.glGetInteger(GL31.GL_MAX_UNIFORM_BLOCK_SIZE);
            int maxUboBindings = GL11.glGetInteger(GL31.GL_MAX_UNIFORM_BUFFER_BINDINGS);
            // 选用最高可用槽位，避免覆盖 BoxUtil 等渲染框架在 0 号等低编号槽位上的持久 UBO。
            uboBinding = maxUboBindings >= 2 ? (maxUboBindings - 1) : -1;
            useUbo = maxUboBytes >= LightBatchPacker.MAX_UBO_BYTES && uboBinding > 0;

            String lightFrag = normalEnabled
                    ? GlibShaderSources.buildLightsNormalFrag(useUbo)
                    : GlibShaderSources.buildLightsFlatFrag(useUbo);
            lightProgram = DirectGlUtil.compileAndLinkProgram(
                    LOGGER,
                    GlibShaderSources.FULLSCREEN_QUAD_VERT,
                    lightFrag,
                    normalEnabled ? "DIRECT_LIGHTS_NORMAL" : "DIRECT_LIGHTS_FLAT",
                    "oColor");
            if (lightProgram == 0) {
                destroy();
                return false;
            }

            emptyVaoId = GL30.glGenVertexArrays();

            GL20.glUseProgram(lightProgram);
            GL20.glUniform1i(GL20.glGetUniformLocation(lightProgram, "uTex"), 0);
            GL20.glUniform1i(GL20.glGetUniformLocation(lightProgram, "uBuf"), 1);
            if (normalEnabled) {
                GL20.glUniform1i(GL20.glGetUniformLocation(lightProgram, "uNormal"), 3);
                GL20.glUniform1i(GL20.glGetUniformLocation(lightProgram, "uSurface"), 4);
                GL20.glUniform1f(GL20.glGetUniformLocation(lightProgram, "uSpecHard"), specHard);
            }
            GL20.glUniform1f(GL20.glGetUniformLocation(lightProgram, "uTrans"), squareTrans);
            uHdr = GL20.glGetUniformLocation(lightProgram, "uHdr");
            GL20.glUniform1f(uHdr, initialHdrScale);
            lastHdrScale = initialHdrScale;
            GL20.glUniform1f(GL20.glGetUniformLocation(lightProgram, "uSpecMult"), specMult);
            uVisibleUv = GL20.glGetUniformLocation(lightProgram, "uVisibleUv");
            uRanges = GL20.glGetUniformLocation(lightProgram, "uRanges");
            GL20.glUniform2f(uVisibleUv, visibleU, visibleV);

            if (useUbo) {
                int blockIndex = GL31.glGetUniformBlockIndex(lightProgram, "LightBlock");
                if (blockIndex == GL31.GL_INVALID_INDEX) {
                    LOGGER.warn("[SSO-GraphicsLib] 直接光照着色器未找到 LightBlock，将退回 GraphicsLib 原版渲染路径");
                    destroy();
                    return false;
                }
                GL31.glUniformBlockBinding(lightProgram, blockIndex, uboBinding);
                if (useTracker) {
                    initPrevGenericUbo = GL11.glGetInteger(GL31.GL_UNIFORM_BUFFER_BINDING);
                    initUboSaved = true;
                }
                uboId = GL15.glGenBuffers();
                GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, uboId);
                GL15.glBufferData(GL31.GL_UNIFORM_BUFFER, LightBatchPacker.MAX_UBO_BYTES, GL15.GL_STREAM_DRAW);
                GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, initUboSaved ? initPrevGenericUbo : 0);
            } else {
                GL20.glUniform1i(GL20.glGetUniformLocation(lightProgram, "uLightDataTex"), 2);
                if (useTracker) {
                    initPrevTex1d = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_1D);
                    initTex1dSaved = true;
                }
                dataTexId = GL11.glGenTextures();
                GL11.glBindTexture(GL11.GL_TEXTURE_1D, dataTexId);
                GL11.glTexImage1D(GL11.GL_TEXTURE_1D, 0, GL30.GL_RGBA32F, RGBA32F_TEX_WIDTH, 0,
                        GL11.GL_RGBA, GL11.GL_FLOAT, (ByteBuffer) null);
                GL11.glTexParameteri(GL11.GL_TEXTURE_1D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
                GL11.glTexParameteri(GL11.GL_TEXTURE_1D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
                GL11.glTexParameteri(GL11.GL_TEXTURE_1D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
                GL11.glBindTexture(GL11.GL_TEXTURE_1D, initTex1dSaved ? initPrevTex1d : 0);
            }

            if (initBloom) {
                if (!initBloomPrograms(bloomQuality, bloomW, bloomH, visibleU, visibleV,
                        bloomScale, bloomIntensity, hdrMultiplier)) {
                    LOGGER.warn("[SSO-GraphicsLib] 直接原子 Bloom 着色器初始化失败，将退回 GraphicsLib 原版渲染路径");
                    destroy();
                    return false;
                }
            }

            ready = true;
            return true;
        } catch (RuntimeException | Error failure) {
            LOGGER.warn("[SSO-GraphicsLib] 直接原子光照与 Bloom 管线初始化异常，将退回 GraphicsLib 原版渲染路径", failure);
            destroy();
            return false;
        } finally {
            if (useTracker) {
                if (initUboSaved) {
                    GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, initPrevGenericUbo);
                }
                if (initTex1dSaved) {
                    GL11.glBindTexture(GL11.GL_TEXTURE_1D, initPrevTex1d);
                }
                stateTracker.invalidateModernBindings();
                stateTracker.ensureLegacy();
            } else {
                GL20.glUseProgram(0);
                GL30.glBindVertexArray(0);
                GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, 0);
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
            }
        }
    }

    public boolean isReady() {
        return ready && lightProgram != 0 && emptyVaoId != 0;
    }

    public boolean isBloomReady() {
        return bloomReady && horizProgram != 0 && vertProgram != 0 && compositeProgram != 0;
    }

    public int uboBinding() {
        return useUbo ? uboBinding : -1;
    }

    public String modeSummary() {
        String slotDesc = useUbo ? ("uboSlot=" + uboBinding) : "tex1D";
        return "direct-atomic(" + slotDesc
                + ", bloom=" + bloomReady
                + ", flareTracker=" + (stateTracker != null) + ")";
    }

    public void renderFrameAndRecycle(LightFrameData data) {
        if (data == null) {
            return;
        }
        boolean useTracker = stateTracker != null;
        boolean stateEntered = false;
        boolean pushedAttrib = false;
        boolean fboSaved = false;
        int prevDrawFbo = 0;
        int prevReadFbo = 0;
        boolean viewportSaved = false;
        int prevVpX = 0;
        int prevVpY = 0;
        int prevVpW = 0;
        int prevVpH = 0;
        boolean disabledDepthTest = false;
        boolean disabledScissorTest = false;
        boolean disabledCullFace = false;
        boolean clearColorSaved = false;
        float prevClearR = 0.0f;
        float prevClearG = 0.0f;
        float prevClearB = 0.0f;
        float prevClearA = 0.0f;
        frameUboSaved = false;
        prevGenericUbo = 0;
        frameTex1dSaved = false;
        prevTex1dUnit2 = 0;

        int fboApiMode = data.fboApiMode();
        try {
            if (!ready || data.screenTex() <= 0 || data.rttWidth() <= 0 || data.rttHeight() <= 0) {
                return;
            }
            stateEntered = true;
            if (useTracker) {
                if (fboApiMode == FBO_API_CORE) {
                    prevDrawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
                    prevReadFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
                } else if (fboApiMode == FBO_API_ARB) {
                    prevDrawFbo = GL11.glGetInteger(ARBFramebufferObject.GL_DRAW_FRAMEBUFFER_BINDING);
                    prevReadFbo = GL11.glGetInteger(ARBFramebufferObject.GL_READ_FRAMEBUFFER_BINDING);
                } else {
                    prevDrawFbo = GL11.glGetInteger(EXTFramebufferObject.GL_FRAMEBUFFER_BINDING_EXT);
                    prevReadFbo = prevDrawFbo;
                }
                fboSaved = true;

                viewportScratch.clear();
                GL11.glGetInteger(GL11.GL_VIEWPORT, viewportScratch);
                prevVpX = viewportScratch.get(0);
                prevVpY = viewportScratch.get(1);
                prevVpW = viewportScratch.get(2);
                prevVpH = viewportScratch.get(3);
                viewportSaved = true;

                if (GL11.glIsEnabled(GL11.GL_DEPTH_TEST)) {
                    GL11.glDisable(GL11.GL_DEPTH_TEST);
                    disabledDepthTest = true;
                }
                if (GL11.glIsEnabled(GL11.GL_SCISSOR_TEST)) {
                    GL11.glDisable(GL11.GL_SCISSOR_TEST);
                    disabledScissorTest = true;
                }
                if (GL11.glIsEnabled(GL11.GL_CULL_FACE)) {
                    GL11.glDisable(GL11.GL_CULL_FACE);
                    disabledCullFace = true;
                }

                // 显式切回 FBO 0，确保始终从主帧缓冲抓取当前画面。
                bindFramebuffer(fboApiMode, 0);
                resolveUnknownLegacyTex2dUnits(normalMode ? 5 : 2);
                texSlotScratch[0] = data.screenTex();
                stateTracker.enterModern(
                        lightProgram,
                        emptyVaoId,
                        BlendMode.DISABLED,
                        StencilMode.DISABLED,
                        AlphaTestMode.INHERIT,
                        texSlotScratch,
                        1);
                copyMainScreenTexturePreservingActiveUnit(data);
            } else {
                GL11.glPushAttrib(SAVED_ATTRIB_MASK);
                pushedAttrib = true;

                // 显式切回 FBO 0，确保始终从主帧缓冲抓取当前画面。
                bindFramebuffer(fboApiMode, 0);
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, data.screenTex());
                if (data.firstScreenCopy()) {
                    GL11.glCopyTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA,
                            0, 0, data.rttWidth(), data.rttHeight(), 0);
                } else {
                    GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0,
                            0, 0, 0, 0, data.rttWidth(), data.rttHeight());
                }

                GL11.glDisable(GL11.GL_BLEND);
                GL11.glDisable(GL11.GL_DEPTH_TEST);
                GL11.glDisable(GL11.GL_STENCIL_TEST);
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
                GL11.glDisable(GL11.GL_CULL_FACE);
            }

            boolean runBloom = data.bloomEnabled() && bloomReady;
            float hdrScale = runBloom ? (1.0f / 16.0f) : 1.0f;
            float visibleU = data.visibleU();
            float visibleV = data.visibleV();

            if (runBloom) {
                bindFramebuffer(fboApiMode, data.hdrBufferId());
                GL11.glViewport(0, 0, data.physW(), data.physH());
                setColorMask(true, true, true, false, useTracker);
                if (useTracker) {
                    clearColorScratch.clear();
                    GL11.glGetFloat(GL11.GL_COLOR_CLEAR_VALUE, clearColorScratch);
                    prevClearR = clearColorScratch.get(0);
                    prevClearG = clearColorScratch.get(1);
                    prevClearB = clearColorScratch.get(2);
                    prevClearA = clearColorScratch.get(3);
                    clearColorSaved = true;
                }
                GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
                GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
            } else {
                bindFramebuffer(fboApiMode, 0);
                GL11.glViewport(0, 0, data.physW(), data.physH());
                setColorMask(true, true, true, true, useTracker);
                if (data.extraScreenClear()) {
                    if (useTracker) {
                        clearColorScratch.clear();
                        GL11.glGetFloat(GL11.GL_COLOR_CLEAR_VALUE, clearColorScratch);
                        prevClearR = clearColorScratch.get(0);
                        prevClearG = clearColorScratch.get(1);
                        prevClearB = clearColorScratch.get(2);
                        prevClearA = clearColorScratch.get(3);
                        clearColorSaved = true;
                    }
                    GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
                    GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
                }
            }

            if (!useTracker) {
                GL30.glBindVertexArray(emptyVaoId);
            }
            renderLightPass(data, visibleU, visibleV, hdrScale, useTracker);

            if (runBloom) {
                renderBloomPasses(data, visibleU, visibleV, fboApiMode, useTracker);
            }
        } catch (RuntimeException | Error failure) {
            LOGGER.error("[SSO-GraphicsLib] 直接原子光照与 Bloom 渲染异常", failure);
            throw failure;
        } finally {
            if (stateEntered) {
                if (useTracker) {
                    restoreTrackedGlState(
                            fboApiMode, fboSaved, prevDrawFbo, prevReadFbo,
                            viewportSaved, prevVpX, prevVpY, prevVpW, prevVpH,
                            disabledDepthTest, disabledScissorTest, disabledCullFace,
                            clearColorSaved, prevClearR, prevClearG, prevClearB, prevClearA);
                } else {
                    restoreFallbackGlState(fboApiMode, pushedAttrib);
                }
            }
            framePool.recycle(data);
        }
    }

    public void destroy() {
        ready = false;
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

        if (lightProgram != 0) {
            GL20.glDeleteProgram(lightProgram);
            lightProgram = 0;
        }
        if (horizProgram != 0) {
            GL20.glDeleteProgram(horizProgram);
            horizProgram = 0;
        }
        if (vertProgram != 0) {
            GL20.glDeleteProgram(vertProgram);
            vertProgram = 0;
        }
        if (compositeProgram != 0) {
            GL20.glDeleteProgram(compositeProgram);
            compositeProgram = 0;
        }
        if (uboId != 0) {
            GL15.glDeleteBuffers(uboId);
            uboId = 0;
        }
        if (dataTexId != 0) {
            GL11.glDeleteTextures(dataTexId);
            dataTexId = 0;
        }
        if (emptyVaoId != 0) {
            GL30.glDeleteVertexArrays(emptyVaoId);
            emptyVaoId = 0;
        }
    }

    private boolean initBloomPrograms(int quality, float bloomW, float bloomH,
                                      float visibleU, float visibleV,
                                      float bloomScale, float bloomIntensity, float hdrMultiplier) {
        bloomWidth = Math.max(1.0f, bloomW);
        bloomHeight = Math.max(1.0f, bloomH);

        horizProgram = DirectGlUtil.compileAndLinkProgram(
                LOGGER, GlibShaderSources.FULLSCREEN_QUAD_VERT,
                GlibShaderSources.buildBloomHorizFrag(quality), "DIRECT_BLOOM_HORIZ", "oColor");
        if (horizProgram == 0) {
            return false;
        }
        vertProgram = DirectGlUtil.compileAndLinkProgram(
                LOGGER, GlibShaderSources.FULLSCREEN_QUAD_VERT,
                GlibShaderSources.buildBloomVertFrag(quality), "DIRECT_BLOOM_VERT", "oColor");
        if (vertProgram == 0) {
            return false;
        }
        compositeProgram = DirectGlUtil.compileAndLinkProgram(
                LOGGER, GlibShaderSources.FULLSCREEN_QUAD_VERT,
                GlibShaderSources.BLOOM_COMPOSITE_FRAG, "DIRECT_BLOOM_COMPOSITE", "oColor");
        if (compositeProgram == 0) {
            return false;
        }

        GL20.glUseProgram(horizProgram);
        GL20.glUniform1i(GL20.glGetUniformLocation(horizProgram, "uTex"), 0);
        uHorizScreen = GL20.glGetUniformLocation(horizProgram, "uScreen");
        uHorizVisibleUv = GL20.glGetUniformLocation(horizProgram, "uVisibleUv");
        GL20.glUniform2f(uHorizScreen, bloomWidth, visibleU);
        GL20.glUniform1f(GL20.glGetUniformLocation(horizProgram, "uHdr"), hdrMultiplier);
        GL20.glUniform1f(GL20.glGetUniformLocation(horizProgram, "uScale"), bloomScale);
        GL20.glUniform2f(uHorizVisibleUv, visibleU, visibleV);

        GL20.glUseProgram(vertProgram);
        GL20.glUniform1i(GL20.glGetUniformLocation(vertProgram, "uTex"), 0);
        uVertScreen = GL20.glGetUniformLocation(vertProgram, "uScreen");
        uVertVisibleUv = GL20.glGetUniformLocation(vertProgram, "uVisibleUv");
        GL20.glUniform2f(uVertScreen, bloomHeight, visibleV);
        GL20.glUniform1f(GL20.glGetUniformLocation(vertProgram, "uIntensity"), bloomIntensity);
        GL20.glUniform1f(GL20.glGetUniformLocation(vertProgram, "uScale"), bloomScale);
        GL20.glUniform2f(uVertVisibleUv, visibleU, visibleV);

        GL20.glUseProgram(compositeProgram);
        GL20.glUniform1i(GL20.glGetUniformLocation(compositeProgram, "uTex"), 0);
        GL20.glUniform1i(GL20.glGetUniformLocation(compositeProgram, "uGlow"), 1);
        uCompVisibleUv = GL20.glGetUniformLocation(compositeProgram, "uVisibleUv");
        GL20.glUniform1f(GL20.glGetUniformLocation(compositeProgram, "uHdr"), hdrMultiplier);
        GL20.glUniform2f(uCompVisibleUv, visibleU, visibleV);

        lastBloomVisibleU = visibleU;
        lastBloomVisibleV = visibleV;
        bloomReady = true;
        return true;
    }

    private void resolveUnknownLegacyTex2dUnits(int unitCount) {
        boolean anyUnknown = false;
        for (int unit = 0; unit < unitCount; unit++) {
            if (!stateTracker.isLegacyTexture2dKnown(unit)) {
                anyUnknown = true;
                break;
            }
        }
        if (!anyUnknown) {
            return;
        }
        int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        try {
            for (int unit = 0; unit < unitCount; unit++) {
                if (!stateTracker.isLegacyTexture2dKnown(unit)) {
                    GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
                    int binding = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
                    stateTracker.onLegacyBindTexture2dUnit(unit, binding);
                }
            }
        } finally {
            GL13.glActiveTexture(prevActive);
        }
    }

    private void copyMainScreenTexturePreservingActiveUnit(LightFrameData data) {
        // enterModern 在单元 0 已绑定同一纹理时不会主动切活跃单元，此处确保拷贝始终写入 GL_TEXTURE0。
        int activeBeforeCopy = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        if (activeBeforeCopy != GL13.GL_TEXTURE0) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
        }
        try {
            if (data.firstScreenCopy()) {
                GL11.glCopyTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA,
                        0, 0, data.rttWidth(), data.rttHeight(), 0);
            } else {
                GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0,
                        0, 0, 0, 0, data.rttWidth(), data.rttHeight());
            }
        } finally {
            if (activeBeforeCopy != GL13.GL_TEXTURE0) {
                GL13.glActiveTexture(activeBeforeCopy);
            }
        }
    }

    private void renderLightPass(LightFrameData data, float visibleU, float visibleV,
                                 float hdrScale, boolean useTracker) {
        int totalLights = data.totalLights();
        int floatCount = data.lightFloatCount();

        if (useTracker) {
            texSlotScratch[0] = data.screenTex();
            texSlotScratch[1] = data.fgTex();
            int texCount;
            if (normalMode) {
                texSlotScratch[2] = stateTracker.isLegacyTexture2dKnown(2)
                        ? stateTracker.legacyBoundTexture2d(2) : 0;
                texSlotScratch[3] = data.normalTex();
                texSlotScratch[4] = data.auxTex();
                texCount = 5;
            } else {
                texCount = 2;
            }
            stateTracker.enterModern(
                    lightProgram,
                    emptyVaoId,
                    BlendMode.DISABLED,
                    StencilMode.DISABLED,
                    AlphaTestMode.INHERIT,
                    texSlotScratch,
                    texCount);
        } else {
            GL20.glUseProgram(lightProgram);
        }

        GL20.glUniform2f(uVisibleUv, visibleU, visibleV);
        GL20.glUniform4i(uRanges, data.dirEnd(), data.pointEnd(), data.lineEnd(), data.coneEnd());
        if (hdrScale != lastHdrScale) {
            GL20.glUniform1f(uHdr, hdrScale);
            lastHdrScale = hdrScale;
        }

        if (totalLights > 0) {
            uploadFloats.clear();
            uploadFloats.put(data.lightDataArray(), 0, floatCount);
            uploadFloats.flip();
        }

        if (useUbo) {
            if (useTracker && !frameUboSaved) {
                prevGenericUbo = GL11.glGetInteger(GL31.GL_UNIFORM_BUFFER_BINDING);
                frameUboSaved = true;
            }
            GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, uboId);
            if (totalLights > 0) {
                GL15.glBufferSubData(GL31.GL_UNIFORM_BUFFER, 0L, uploadFloats);
            }
            GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, uboBinding, uboId);
            GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, useTracker ? prevGenericUbo : 0);
        } else {
            int prevActive = useTracker ? GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE) : GL13.GL_TEXTURE0;
            GL13.glActiveTexture(GL13.GL_TEXTURE2);
            try {
                if (useTracker && !frameTex1dSaved) {
                    prevTex1dUnit2 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_1D);
                    frameTex1dSaved = true;
                }
                GL11.glBindTexture(GL11.GL_TEXTURE_1D, dataTexId);
                if (totalLights > 0) {
                    GL11.glTexSubImage1D(GL11.GL_TEXTURE_1D, 0, 0, totalLights * 3,
                            GL11.GL_RGBA, GL11.GL_FLOAT, uploadFloats);
                }
            } finally {
                if (useTracker) {
                    GL13.glActiveTexture(prevActive);
                }
            }
        }

        if (!useTracker) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, data.screenTex());
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, data.fgTex());
            if (normalMode) {
                GL13.glActiveTexture(GL13.GL_TEXTURE3);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, data.normalTex());
                GL13.glActiveTexture(GL13.GL_TEXTURE4);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, data.auxTex());
            }
        }

        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
    }

    private void renderBloomPasses(LightFrameData data, float visibleU, float visibleV,
                                   int fboApiMode, boolean useTracker) {
        boolean uvChanged = (visibleU != lastBloomVisibleU) || (visibleV != lastBloomVisibleV);

        bindFramebuffer(fboApiMode, data.hdrBuffer2Id());
        GL11.glViewport(0, 0, data.bloomViewportW(), data.bloomViewportH());
        setColorMask(true, true, true, false, useTracker);
        GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        if (useTracker) {
            texSlotScratch[0] = data.hdrTex();
            stateTracker.enterModern(
                    horizProgram, emptyVaoId, BlendMode.DISABLED, StencilMode.DISABLED,
                    AlphaTestMode.INHERIT, texSlotScratch, 1);
        } else {
            GL20.glUseProgram(horizProgram);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, data.hdrTex());
        }
        if (uvChanged) {
            GL20.glUniform2f(uHorizVisibleUv, visibleU, visibleV);
            GL20.glUniform2f(uHorizScreen, bloomWidth, visibleU);
        }
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

        bindFramebuffer(fboApiMode, data.hdrBuffer3Id());
        GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        if (useTracker) {
            texSlotScratch[0] = data.hdrTex2();
            stateTracker.enterModern(
                    vertProgram, emptyVaoId, BlendMode.DISABLED, StencilMode.DISABLED,
                    AlphaTestMode.INHERIT, texSlotScratch, 1);
        } else {
            GL20.glUseProgram(vertProgram);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, data.hdrTex2());
        }
        if (uvChanged) {
            GL20.glUniform2f(uVertVisibleUv, visibleU, visibleV);
            GL20.glUniform2f(uVertScreen, bloomHeight, visibleV);
        }
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

        bindFramebuffer(fboApiMode, 0);
        GL11.glViewport(0, 0, data.physW(), data.physH());
        setColorMask(true, true, true, true, useTracker);
        if (useTracker) {
            texSlotScratch[0] = data.hdrTex();
            texSlotScratch[1] = data.hdrTex3();
            stateTracker.enterModern(
                    compositeProgram, emptyVaoId, BlendMode.DISABLED, StencilMode.DISABLED,
                    AlphaTestMode.INHERIT, texSlotScratch, 2);
        } else {
            GL20.glUseProgram(compositeProgram);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, data.hdrTex());
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, data.hdrTex3());
        }
        if (uvChanged) {
            GL20.glUniform2f(uCompVisibleUv, visibleU, visibleV);
            lastBloomVisibleU = visibleU;
            lastBloomVisibleV = visibleV;
        }
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
    }

    private void setColorMask(boolean red, boolean green, boolean blue, boolean alpha, boolean useTracker) {
        GL11.glColorMask(red, green, blue, alpha);
        if (useTracker) {
            stateTracker.onModernColorMaskChanged(red, green, blue, alpha);
        }
    }

    private void restoreTrackedGlState(int fboApiMode,
                                       boolean fboSaved, int prevDrawFbo, int prevReadFbo,
                                       boolean viewportSaved, int prevVpX, int prevVpY, int prevVpW, int prevVpH,
                                       boolean disabledDepthTest, boolean disabledScissorTest, boolean disabledCullFace,
                                       boolean clearColorSaved, float prevClearR, float prevClearG,
                                       float prevClearB, float prevClearA) {
        if (useUbo && frameUboSaved) {
            if (uboBinding >= 0) {
                GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, uboBinding, 0);
            }
            GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, prevGenericUbo);
        }
        if (clearColorSaved) {
            GL11.glClearColor(prevClearR, prevClearG, prevClearB, prevClearA);
        }
        if (disabledDepthTest) {
            GL11.glEnable(GL11.GL_DEPTH_TEST);
        }
        if (disabledScissorTest) {
            GL11.glEnable(GL11.GL_SCISSOR_TEST);
        }
        if (disabledCullFace) {
            GL11.glEnable(GL11.GL_CULL_FACE);
        }
        if (viewportSaved) {
            GL11.glViewport(prevVpX, prevVpY, prevVpW, prevVpH);
        }
        if (fboSaved) {
            restoreFramebuffer(fboApiMode, prevDrawFbo, prevReadFbo);
        }
        stateTracker.ensureLegacy();
        if (frameTex1dSaved) {
            int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            try {
                GL13.glActiveTexture(GL13.GL_TEXTURE2);
                GL11.glBindTexture(GL11.GL_TEXTURE_1D, prevTex1dUnit2);
            } finally {
                GL13.glActiveTexture(prevActive);
            }
        }
    }

    private void restoreFallbackGlState(int fboApiMode, boolean pushedAttrib) {
        GL20.glUseProgram(0);
        GL30.glBindVertexArray(0);
        if (useUbo) {
            if (uboBinding >= 0) {
                GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, uboBinding, 0);
            }
            GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, 0);
        } else if (dataTexId != 0) {
            GL13.glActiveTexture(GL13.GL_TEXTURE2);
            GL11.glBindTexture(GL11.GL_TEXTURE_1D, 0);
        }
        bindFramebuffer(fboApiMode, 0);
        GL11.glColorMask(true, true, true, true);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        if (pushedAttrib) {
            GL11.glPopAttrib();
        }
    }

    private static void bindFramebuffer(int fboApiMode, int fboId) {
        if (fboApiMode == FBO_API_CORE) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId);
        } else if (fboApiMode == FBO_API_ARB) {
            ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_FRAMEBUFFER, fboId);
        } else {
            EXTFramebufferObject.glBindFramebufferEXT(EXTFramebufferObject.GL_FRAMEBUFFER_EXT, fboId);
        }
    }

    private static void restoreFramebuffer(int fboApiMode, int drawFbo, int readFbo) {
        if (fboApiMode == FBO_API_EXT || drawFbo == readFbo) {
            bindFramebuffer(fboApiMode, drawFbo);
        } else if (fboApiMode == FBO_API_CORE) {
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFbo);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFbo);
        } else {
            ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_DRAW_FRAMEBUFFER, drawFbo);
            ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_READ_FRAMEBUFFER, readFbo);
        }
    }
}
