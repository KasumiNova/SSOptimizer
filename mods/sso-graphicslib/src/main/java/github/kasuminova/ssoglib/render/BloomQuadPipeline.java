package github.kasuminova.ssoglib.render;

import org.apache.log4j.Logger;
import org.lwjgl.opengl.ARBFramebufferObject;
import org.lwjgl.opengl.EXTFramebufferObject;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;

public final class BloomQuadPipeline {
    private static final Logger LOGGER = Logger.getLogger(BloomQuadPipeline.class);

    public static final int FBO_API_CORE = 0;
    public static final int FBO_API_ARB = 1;
    public static final int FBO_API_EXT = 2;

    private int horizProgram;
    private int vertProgram;
    private int compositeProgram;
    private int emptyVaoId;

    private int uHorizVisibleUv = -1;
    private int uHorizScreen = -1;
    private int uVertVisibleUv = -1;
    private int uVertScreen = -1;
    private int uCompVisibleUv = -1;

    private float bloomWidth;
    private float bloomHeight;
    private float lastVisibleU = Float.NaN;
    private float lastVisibleV = Float.NaN;
    private boolean ready;

    public static void bindFramebuffer(int fboApiMode, int fboId) {
        if (fboApiMode == FBO_API_CORE) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId);
        } else if (fboApiMode == FBO_API_ARB) {
            ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_FRAMEBUFFER, fboId);
        } else {
            EXTFramebufferObject.glBindFramebufferEXT(EXTFramebufferObject.GL_FRAMEBUFFER_EXT, fboId);
        }
    }

    public boolean initialize(int quality, float bloomW, float bloomH,
                              float visibleU, float visibleV,
                              float bloomScale, float bloomIntensity, float hdrMultiplier) {
        destroy();
        if (!GLContext.getCapabilities().OpenGL30) {
            LOGGER.warn("[SSO-GraphicsLib] OpenGL 3.0 不可用，Bloom 回退原版着色器路径");
            return false;
        }
        bloomWidth = Math.max(1.0f, bloomW);
        bloomHeight = Math.max(1.0f, bloomH);

        horizProgram = linkFullscreenProgram(GlibShaderSources.buildBloomHorizFrag(quality), "BLOOM_HORIZ_FRAG");
        if (horizProgram == 0) {
            destroy();
            return false;
        }
        vertProgram = linkFullscreenProgram(GlibShaderSources.buildBloomVertFrag(quality), "BLOOM_VERT_FRAG");
        if (vertProgram == 0) {
            destroy();
            return false;
        }
        compositeProgram = linkFullscreenProgram(GlibShaderSources.BLOOM_COMPOSITE_FRAG, "BLOOM_COMPOSITE_FRAG");
        if (compositeProgram == 0) {
            destroy();
            return false;
        }

        emptyVaoId = GL30.glGenVertexArrays();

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

        GL20.glUseProgram(0);
        lastVisibleU = visibleU;
        lastVisibleV = visibleV;
        ready = true;
        return true;
    }

    public boolean isReady() {
        return ready && horizProgram != 0 && vertProgram != 0 && compositeProgram != 0 && emptyVaoId != 0;
    }

    public void renderBloom(int hdrBuffer2Id, int hdrBuffer3Id,
                            int hdrTex, int hdrTex2, int hdrTex3,
                            int physW, int physH,
                            int bloomViewportW, int bloomViewportH,
                            float visibleU, float visibleV,
                            int fboApiMode) {
        boolean uvChanged = (visibleU != lastVisibleU) || (visibleV != lastVisibleV);

        GL11.glDisable(GL11.GL_BLEND);
        GL30.glBindVertexArray(emptyVaoId);

        bindFramebuffer(fboApiMode, hdrBuffer2Id);
        GL11.glViewport(0, 0, bloomViewportW, bloomViewportH);
        GL11.glColorMask(true, true, true, false);
        GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        GL20.glUseProgram(horizProgram);
        if (uvChanged) {
            GL20.glUniform2f(uHorizVisibleUv, visibleU, visibleV);
            GL20.glUniform2f(uHorizScreen, bloomWidth, visibleU);
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, hdrTex);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

        bindFramebuffer(fboApiMode, hdrBuffer3Id);
        GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        GL20.glUseProgram(vertProgram);
        if (uvChanged) {
            GL20.glUniform2f(uVertVisibleUv, visibleU, visibleV);
            GL20.glUniform2f(uVertScreen, bloomHeight, visibleV);
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, hdrTex2);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

        bindFramebuffer(fboApiMode, 0);
        GL11.glViewport(0, 0, physW, physH);
        GL11.glColorMask(true, true, true, true);
        GL20.glUseProgram(compositeProgram);
        if (uvChanged) {
            GL20.glUniform2f(uCompVisibleUv, visibleU, visibleV);
            lastVisibleU = visibleU;
            lastVisibleV = visibleV;
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, hdrTex);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, hdrTex3);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

        GL30.glBindVertexArray(0);
        GL20.glUseProgram(0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
    }

    public void destroy() {
        ready = false;
        lastVisibleU = Float.NaN;
        lastVisibleV = Float.NaN;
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
        if (emptyVaoId != 0) {
            GL30.glDeleteVertexArrays(emptyVaoId);
            emptyVaoId = 0;
        }
    }

    private static int linkFullscreenProgram(String fragSource, String label) {
        int vert = MrtQuadBatch.compileShader(
                GL20.GL_VERTEX_SHADER, GlibShaderSources.FULLSCREEN_QUAD_VERT, label + "_VERT");
        if (vert == 0) {
            return 0;
        }
        int frag = MrtQuadBatch.compileShader(GL20.GL_FRAGMENT_SHADER, fragSource, label);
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
            LOGGER.error("[SSO-GraphicsLib] Bloom 着色器链接失败 (" + label + "): "
                    + GL20.glGetProgramInfoLog(prog, 2048));
            GL20.glDeleteProgram(prog);
            return 0;
        }
        return prog;
    }
}
