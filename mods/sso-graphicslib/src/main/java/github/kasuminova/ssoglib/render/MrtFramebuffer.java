package github.kasuminova.ssoglib.render;

import org.apache.log4j.Logger;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;

import java.nio.IntBuffer;

public final class MrtFramebuffer {
    private static final Logger LOGGER = Logger.getLogger(MrtFramebuffer.class);

    private int fboId;
    private int stencilRbId;
    private boolean ready;
    private final IntBuffer drawBuffers3;
    private final IntBuffer drawBufferSingle;

    public MrtFramebuffer() {
        drawBuffers3 = BufferUtils.createIntBuffer(3);
        drawBuffers3.put(GL30.GL_COLOR_ATTACHMENT0);
        drawBuffers3.put(GL30.GL_COLOR_ATTACHMENT1);
        drawBuffers3.put(GL30.GL_COLOR_ATTACHMENT2);
        drawBuffers3.flip();

        drawBufferSingle = BufferUtils.createIntBuffer(1);
    }

    public boolean initialize(int materialTex, int normalTex, int surfaceTex, int width, int height) {
        destroy();
        if (!GLContext.getCapabilities().OpenGL30
                || materialTex == 0 || normalTex == 0 || surfaceTex == 0
                || width <= 0 || height <= 0) {
            return false;
        }

        int maxBuffers = GL11.glGetInteger(GL20.GL_MAX_DRAW_BUFFERS);
        if (maxBuffers < 3) {
            LOGGER.warn("[SSO-GraphicsLib] 显卡 GL_MAX_DRAW_BUFFERS=" + maxBuffers + " 小于 3，无法启用 MRT 单 Pass 管线");
            return false;
        }

        stencilRbId = GL30.glGenRenderbuffers();
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, stencilRbId);
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL30.GL_STENCIL_INDEX8, width, height);
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, 0);

        fboId = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, materialTex, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT1, GL11.GL_TEXTURE_2D, normalTex, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT2, GL11.GL_TEXTURE_2D, surfaceTex, 0);
        GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_STENCIL_ATTACHMENT, GL30.GL_RENDERBUFFER, stencilRbId);
        GL20.glDrawBuffers(drawBuffers3);

        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);

        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            LOGGER.warn("[SSO-GraphicsLib] MRT FBO 完整性校验失败 (status=" + status + ")，回退原版三 Pass 绘制");
            destroy();
            return false;
        }

        ready = true;
        return true;
    }

    public boolean isReady() {
        return ready && fboId != 0;
    }

    public void bindAllAttachments() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId);
        GL20.glDrawBuffers(drawBuffers3);
    }

    public void selectSingleAttachment(int attachmentEnum) {
        drawBufferSingle.clear();
        drawBufferSingle.put(attachmentEnum).flip();
        GL20.glDrawBuffers(drawBufferSingle);
    }

    public void restoreAllAttachments() {
        GL20.glDrawBuffers(drawBuffers3);
    }

    public void unbind() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
    }

    public void destroy() {
        ready = false;
        if (fboId != 0) {
            GL30.glDeleteFramebuffers(fboId);
            fboId = 0;
        }
        if (stencilRbId != 0) {
            GL30.glDeleteRenderbuffers(stencilRbId);
            stencilRbId = 0;
        }
    }
}
