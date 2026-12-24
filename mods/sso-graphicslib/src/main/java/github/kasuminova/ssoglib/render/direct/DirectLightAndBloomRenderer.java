package github.kasuminova.ssoglib.render.direct;

import github.kasuminova.ssoglib.pipeline.LightBatchPacker;
import github.kasuminova.ssoglib.pipeline.LightFrameData;
import github.kasuminova.ssoglib.render.GlibShaderSources;
import github.kasuminova.ssoptimizer.api.render.RenderThreadExecutor;
import org.apache.log4j.Logger;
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
    private final ByteBuffer uploadBytes = ByteBuffer
            .allocateDirect(LightBatchPacker.MAX_UBO_BYTES)
            .order(ByteOrder.nativeOrder());
    private final FloatBuffer uploadFloats = uploadBytes.asFloatBuffer();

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
        this.framePool = framePool;
    }

    public boolean initialize(boolean normalEnabled, float squareTrans, float initialHdrScale,
                              float specMult, float specHard, float visibleU, float visibleV,
                              boolean initBloom, int bloomQuality, float bloomW, float bloomH,
                              float bloomScale, float bloomIntensity, float hdrMultiplier) {
        destroy();
        ContextCapabilities caps = GLContext.getCapabilities();
        if (caps == null || !caps.OpenGL31) {
            LOGGER.warn("[SSO-GraphicsLib] OpenGL 版本低于 3.1，全屏光照与 Bloom 回退兼容路径");
            return false;
        }
        normalMode = normalEnabled;

        try {
            int maxUboBytes = GL11.glGetInteger(GL31.GL_MAX_UNIFORM_BLOCK_SIZE);
            int maxUboBindings = GL11.glGetInteger(GL31.GL_MAX_UNIFORM_BUFFER_BINDINGS);
            // 选用最高可用槽位，避免覆盖 BoxUtil 等渲染框架在 0 号等低编号槽位上的持久 UBO。
            uboBinding = maxUboBindings >= 2 ? (maxUboBindings - 1) : -1;
            useUbo = maxUboBytes >= LightBatchPacker.MAX_UBO_BYTES && uboBinding > 0;

            String lightFrag = normalEnabled
                    ? GlibShaderSources.buildLightsNormalFrag(useUbo)
                    : GlibShaderSources.buildLightsFlatFrag(useUbo);
            lightProgram = linkFullscreenProgram(lightFrag,
                    normalEnabled ? "DIRECT_LIGHTS_NORMAL_FRAG" : "DIRECT_LIGHTS_FLAT_FRAG");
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
                    LOGGER.warn("[SSO-GraphicsLib] 直接光照着色器未找到 LightBlock，回退兼容路径");
                    destroy();
                    return false;
                }
                GL31.glUniformBlockBinding(lightProgram, blockIndex, uboBinding);
                uboId = GL15.glGenBuffers();
                GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, uboId);
                GL15.glBufferData(GL31.GL_UNIFORM_BUFFER, LightBatchPacker.MAX_UBO_BYTES, GL15.GL_STREAM_DRAW);
                GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, 0);
            } else {
                GL20.glUniform1i(GL20.glGetUniformLocation(lightProgram, "uLightDataTex"), 2);
                dataTexId = GL11.glGenTextures();
                GL11.glBindTexture(GL11.GL_TEXTURE_1D, dataTexId);
                GL11.glTexImage1D(GL11.GL_TEXTURE_1D, 0, GL30.GL_RGBA32F, RGBA32F_TEX_WIDTH, 0,
                        GL11.GL_RGBA, GL11.GL_FLOAT, (ByteBuffer) null);
                GL11.glTexParameteri(GL11.GL_TEXTURE_1D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
                GL11.glTexParameteri(GL11.GL_TEXTURE_1D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
                GL11.glTexParameteri(GL11.GL_TEXTURE_1D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
                GL11.glBindTexture(GL11.GL_TEXTURE_1D, 0);
            }

            if (initBloom) {
                if (!initBloomPrograms(bloomQuality, bloomW, bloomH, visibleU, visibleV,
                        bloomScale, bloomIntensity, hdrMultiplier)) {
                    LOGGER.warn("[SSO-GraphicsLib] 直接原子 Bloom 着色器初始化失败，回退兼容路径");
                    destroy();
                    return false;
                }
            }

            ready = true;
            return true;
        } catch (RuntimeException | Error failure) {
            LOGGER.warn("[SSO-GraphicsLib] 直接原子光照与 Bloom 管线初始化异常，回退兼容路径", failure);
            destroy();
            return false;
        } finally {
            GL20.glUseProgram(0);
            GL30.glBindVertexArray(0);
            GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, 0);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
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
        return "direct-atomic(" + slotDesc + ", bloom=" + bloomReady + ")";
    }

    public void renderFrameAndRecycle(LightFrameData data) {
        if (data == null) {
            return;
        }
        boolean pushedAttrib = false;
        int fboApiMode = data.fboApiMode();
        try {
            if (!ready || data.screenTex() <= 0 || data.rttWidth() <= 0 || data.rttHeight() <= 0) {
                return;
            }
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

            boolean runBloom = data.bloomEnabled() && bloomReady;
            float hdrScale = runBloom ? (1.0f / 16.0f) : 1.0f;
            float visibleU = data.visibleU();
            float visibleV = data.visibleV();

            if (runBloom) {
                bindFramebuffer(fboApiMode, data.hdrBufferId());
                GL11.glViewport(0, 0, data.physW(), data.physH());
                GL11.glColorMask(true, true, true, false);
                GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
                GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
            } else {
                bindFramebuffer(fboApiMode, 0);
                GL11.glViewport(0, 0, data.physW(), data.physH());
                GL11.glColorMask(true, true, true, true);
                if (data.extraScreenClear()) {
                    GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
                    GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
                }
            }

            GL30.glBindVertexArray(emptyVaoId);
            renderLightPass(data, visibleU, visibleV, hdrScale);

            if (runBloom) {
                renderBloomPasses(data, visibleU, visibleV, fboApiMode);
            }
        } catch (RuntimeException | Error failure) {
            LOGGER.error("[SSO-GraphicsLib] 直接原子光照与 Bloom 渲染异常", failure);
            throw failure;
        } finally {
            restoreFullGlState(fboApiMode, pushedAttrib);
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

        horizProgram = linkFullscreenProgram(GlibShaderSources.buildBloomHorizFrag(quality), "DIRECT_BLOOM_HORIZ_FRAG");
        if (horizProgram == 0) {
            return false;
        }
        vertProgram = linkFullscreenProgram(GlibShaderSources.buildBloomVertFrag(quality), "DIRECT_BLOOM_VERT_FRAG");
        if (vertProgram == 0) {
            return false;
        }
        compositeProgram = linkFullscreenProgram(GlibShaderSources.BLOOM_COMPOSITE_FRAG, "DIRECT_BLOOM_COMPOSITE_FRAG");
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

    private void renderLightPass(LightFrameData data, float visibleU, float visibleV, float hdrScale) {
        int totalLights = data.totalLights();
        int floatCount = data.lightFloatCount();

        GL20.glUseProgram(lightProgram);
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
            GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, uboId);
            if (totalLights > 0) {
                GL15.glBufferSubData(GL31.GL_UNIFORM_BUFFER, 0L, uploadFloats);
            }
            GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, uboBinding, uboId);
            GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, 0);
        } else {
            GL13.glActiveTexture(GL13.GL_TEXTURE2);
            GL11.glBindTexture(GL11.GL_TEXTURE_1D, dataTexId);
            if (totalLights > 0) {
                GL11.glTexSubImage1D(GL11.GL_TEXTURE_1D, 0, 0, totalLights * 3,
                        GL11.GL_RGBA, GL11.GL_FLOAT, uploadFloats);
            }
        }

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

        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
    }

    private void renderBloomPasses(LightFrameData data, float visibleU, float visibleV, int fboApiMode) {
        boolean uvChanged = (visibleU != lastBloomVisibleU) || (visibleV != lastBloomVisibleV);

        bindFramebuffer(fboApiMode, data.hdrBuffer2Id());
        GL11.glViewport(0, 0, data.bloomViewportW(), data.bloomViewportH());
        GL11.glColorMask(true, true, true, false);
        GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        GL20.glUseProgram(horizProgram);
        if (uvChanged) {
            GL20.glUniform2f(uHorizVisibleUv, visibleU, visibleV);
            GL20.glUniform2f(uHorizScreen, bloomWidth, visibleU);
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, data.hdrTex());
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

        bindFramebuffer(fboApiMode, data.hdrBuffer3Id());
        GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        GL20.glUseProgram(vertProgram);
        if (uvChanged) {
            GL20.glUniform2f(uVertVisibleUv, visibleU, visibleV);
            GL20.glUniform2f(uVertScreen, bloomHeight, visibleV);
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, data.hdrTex2());
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

        bindFramebuffer(fboApiMode, 0);
        GL11.glViewport(0, 0, data.physW(), data.physH());
        GL11.glColorMask(true, true, true, true);
        GL20.glUseProgram(compositeProgram);
        if (uvChanged) {
            GL20.glUniform2f(uCompVisibleUv, visibleU, visibleV);
            lastBloomVisibleU = visibleU;
            lastBloomVisibleV = visibleV;
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, data.hdrTex());
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, data.hdrTex3());
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
    }

    private void restoreFullGlState(int fboApiMode, boolean pushedAttrib) {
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

    private static int linkFullscreenProgram(String fragSource, String label) {
        int vert = compileShader(GL20.GL_VERTEX_SHADER, GlibShaderSources.FULLSCREEN_QUAD_VERT, label + "_VERT");
        if (vert == 0) {
            return 0;
        }
        int frag = compileShader(GL20.GL_FRAGMENT_SHADER, fragSource, label);
        if (frag == 0) {
            GL20.glDeleteShader(vert);
            return 0;
        }
        int prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vert);
        GL20.glAttachShader(prog, frag);
        GL30.glBindFragDataLocation(prog, 0, "oColor");
        GL20.glLinkProgram(prog);
        GL20.glDeleteShader(vert);
        GL20.glDeleteShader(frag);

        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            LOGGER.error("[SSO-GraphicsLib] 全屏光照/Bloom 着色器链接失败 (" + label + "): "
                    + GL20.glGetProgramInfoLog(prog, 2048));
            GL20.glDeleteProgram(prog);
            return 0;
        }
        return prog;
    }

    private static int compileShader(int type, String source, String label) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            LOGGER.error("[SSO-GraphicsLib] 全屏光照/Bloom 着色器编译失败 (" + label + "): "
                    + GL20.glGetShaderInfoLog(shader, 2048));
            GL20.glDeleteShader(shader);
            return 0;
        }
        return shader;
    }
}
