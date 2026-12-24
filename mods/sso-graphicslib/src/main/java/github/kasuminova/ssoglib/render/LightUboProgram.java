package github.kasuminova.ssoglib.render;

import github.kasuminova.ssoglib.pipeline.LightBatchPacker;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GLContext;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

public final class LightUboProgram {
    private static final Logger LOGGER = Logger.getLogger(LightUboProgram.class);
    private static final int RGBA32F_TEX_WIDTH = LightBatchPacker.MAX_LIGHTS * 3;

    private int programId;
    private int uboId;
    private int uboBinding = -1;
    private int dataTexId;
    private int emptyVaoId;

    private int uVisibleUv = -1;
    private int uRanges = -1;
    private int uHdr = -1;

    private float lastHdrScale = Float.NaN;
    private boolean useUbo;
    private boolean normalMode;
    private boolean ready;

    public boolean initialize(boolean normalEnabled, float squareTrans, float hdrScale,
                              float specMult, float specHard, float visibleU, float visibleV) {
        destroy();
        if (!GLContext.getCapabilities().OpenGL31) {
            return false;
        }
        normalMode = normalEnabled;

        int maxUboBytes = GL11.glGetInteger(GL31.GL_MAX_UNIFORM_BLOCK_SIZE);
        int maxUboBindings = GL11.glGetInteger(GL31.GL_MAX_UNIFORM_BUFFER_BINDINGS);
        // 第三方渲染框架（如 BoxUtil）会在初始化期将全局 UBO 永久绑定在 0 号等低编号槽位，
        // 这里选用最高可用槽位避免覆写；驱动报告槽位不足 2 个时退回 1D 纹理路径。
        uboBinding = maxUboBindings >= 2 ? (maxUboBindings - 1) : -1;
        useUbo = maxUboBytes >= LightBatchPacker.MAX_UBO_BYTES && uboBinding > 0;

        String fragSource = normalEnabled
                ? GlibShaderSources.buildLightsNormalFrag(useUbo)
                : GlibShaderSources.buildLightsFlatFrag(useUbo);

        int vert = MrtQuadBatch.compileShader(GL20.GL_VERTEX_SHADER, GlibShaderSources.FULLSCREEN_QUAD_VERT, "LIGHT_QUAD_VERT");
        if (vert == 0) {
            return false;
        }
        int frag = MrtQuadBatch.compileShader(GL20.GL_FRAGMENT_SHADER, fragSource,
                normalEnabled ? "LIGHTS_NORMAL_UBO_FRAG" : "LIGHTS_FLAT_UBO_FRAG");
        if (frag == 0) {
            GL20.glDeleteShader(vert);
            return false;
        }

        int prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vert);
        GL20.glAttachShader(prog, frag);
        GL30.glBindFragDataLocation(prog, 0, "oColor");
        GL20.glLinkProgram(prog);
        GL20.glDeleteShader(vert);
        GL20.glDeleteShader(frag);

        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            LOGGER.error("[SSO-GraphicsLib] 光照 UBO 着色器链接失败: " + GL20.glGetProgramInfoLog(prog, 2048));
            GL20.glDeleteProgram(prog);
            return false;
        }

        programId = prog;
        emptyVaoId = GL30.glGenVertexArrays();

        GL20.glUseProgram(programId);
        GL20.glUniform1i(GL20.glGetUniformLocation(programId, "uTex"), 0);
        GL20.glUniform1i(GL20.glGetUniformLocation(programId, "uBuf"), 1);
        if (normalEnabled) {
            GL20.glUniform1i(GL20.glGetUniformLocation(programId, "uNormal"), 3);
            GL20.glUniform1i(GL20.glGetUniformLocation(programId, "uSurface"), 4);
            GL20.glUniform1f(GL20.glGetUniformLocation(programId, "uSpecHard"), specHard);
        }
        GL20.glUniform1f(GL20.glGetUniformLocation(programId, "uTrans"), squareTrans);
        uHdr = GL20.glGetUniformLocation(programId, "uHdr");
        GL20.glUniform1f(uHdr, hdrScale);
        lastHdrScale = hdrScale;
        GL20.glUniform1f(GL20.glGetUniformLocation(programId, "uSpecMult"), specMult);
        uVisibleUv = GL20.glGetUniformLocation(programId, "uVisibleUv");
        uRanges = GL20.glGetUniformLocation(programId, "uRanges");
        GL20.glUniform2f(uVisibleUv, visibleU, visibleV);

        if (useUbo) {
            int blockIndex = GL31.glGetUniformBlockIndex(programId, "LightBlock");
            if (blockIndex == GL31.GL_INVALID_INDEX) {
                LOGGER.warn("[SSO-GraphicsLib] 光照着色器未找到 LightBlock");
                GL20.glUseProgram(0);
                destroy();
                return false;
            }
            GL31.glUniformBlockBinding(programId, blockIndex, uboBinding);
            uboId = GL15.glGenBuffers();
            GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, uboId);
            GL15.glBufferData(GL31.GL_UNIFORM_BUFFER, LightBatchPacker.MAX_UBO_BYTES, GL15.GL_STREAM_DRAW);
            GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, 0);
        } else {
            GL20.glUniform1i(GL20.glGetUniformLocation(programId, "uLightDataTex"), 2);
            dataTexId = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_1D, dataTexId);
            GL11.glTexImage1D(GL11.GL_TEXTURE_1D, 0, GL30.GL_RGBA32F, RGBA32F_TEX_WIDTH, 0,
                    GL11.GL_RGBA, GL11.GL_FLOAT, (ByteBuffer) null);
            GL11.glTexParameteri(GL11.GL_TEXTURE_1D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_1D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_1D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
            GL11.glBindTexture(GL11.GL_TEXTURE_1D, 0);
        }

        GL20.glUseProgram(0);
        ready = true;
        return true;
    }

    public boolean isReady() {
        return ready && programId != 0;
    }

    public int uboBinding() {
        return useUbo ? uboBinding : -1;
    }

    public void renderFullscreen(LightBatchPacker packer,
                                 int screenTex, int foregroundTex,
                                 int normalTex, int surfaceTex,
                                 float visibleU, float visibleV,
                                 float hdrScale) {
        int totalLights = packer.totalCount();
        FloatBuffer data = packer.packForUpload();

        GL20.glUseProgram(programId);
        GL20.glUniform2f(uVisibleUv, visibleU, visibleV);
        GL20.glUniform4i(uRanges, packer.dirEnd(), packer.pointEnd(), packer.lineEnd(), packer.coneEnd());
        if (hdrScale != lastHdrScale) {
            GL20.glUniform1f(uHdr, hdrScale);
            lastHdrScale = hdrScale;
        }

        if (useUbo) {
            GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, uboId);
            if (totalLights > 0) {
                GL15.glBufferSubData(GL31.GL_UNIFORM_BUFFER, 0L, data);
            }
            GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, uboBinding, uboId);
            GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, 0);
        } else {
            GL13.glActiveTexture(GL13.GL_TEXTURE2);
            GL11.glBindTexture(GL11.GL_TEXTURE_1D, dataTexId);
            if (totalLights > 0) {
                GL11.glTexSubImage1D(GL11.GL_TEXTURE_1D, 0, 0, totalLights * 3, GL11.GL_RGBA, GL11.GL_FLOAT, data);
            }
        }

        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, screenTex);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, foregroundTex);
        if (normalMode) {
            GL13.glActiveTexture(GL13.GL_TEXTURE3);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, normalTex);
            GL13.glActiveTexture(GL13.GL_TEXTURE4);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, surfaceTex);
        }

        GL11.glDisable(GL11.GL_BLEND);
        GL30.glBindVertexArray(emptyVaoId);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
        GL30.glBindVertexArray(0);
        GL20.glUseProgram(0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
    }

    public void destroy() {
        ready = false;
        useUbo = false;
        uboBinding = -1;
        uHdr = -1;
        lastHdrScale = Float.NaN;
        if (programId != 0) {
            GL20.glDeleteProgram(programId);
            programId = 0;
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
}
