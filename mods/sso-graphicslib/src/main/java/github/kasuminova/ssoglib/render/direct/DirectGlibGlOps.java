package github.kasuminova.ssoglib.render.direct;

import github.kasuminova.flare2d.backend.GlBackend;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/**
 * 位于 transformerExclusions 内的渲染线程原生辅助操作，供 GlibRuntimeBridge 通过 RenderThreadExecutor 调度执行。
 */
public final class DirectGlibGlOps {

    private static final Logger LOGGER = Logger.getLogger(DirectGlibGlOps.class);

    private DirectGlibGlOps() {
    }

    public static long makeTrackedFramebuffer(int attachment, int texture, int texWidth, int texHeight, int mipLevel) {
        GlBackend backend = GlBackend.lwjgl3();
        int rbStencilId = backend.createRenderbuffer();
        backend.bindRenderbuffer(GL30.GL_RENDERBUFFER, rbStencilId);
        backend.renderbufferStorage(GL30.GL_RENDERBUFFER, GL30.GL_STENCIL_INDEX8, texWidth, texHeight);
        backend.bindRenderbuffer(GL30.GL_RENDERBUFFER, 0);

        int bufferId = backend.createFramebuffer();
        backend.bindFramebuffer(GL30.GL_FRAMEBUFFER, bufferId);
        backend.framebufferTexture2d(GL30.GL_FRAMEBUFFER, attachment, GL11.GL_TEXTURE_2D, texture, mipLevel);
        backend.framebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_STENCIL_ATTACHMENT, GL30.GL_RENDERBUFFER, rbStencilId);

        int status = backend.checkFramebufferStatus(GL30.GL_FRAMEBUFFER);
        backend.bindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            LOGGER.error("[SSO-GraphicsLib] 创建带模板附件的 Framebuffer 失败，状态码: " + status);
            backend.deleteFramebuffer(bufferId);
            backend.deleteRenderbuffer(rbStencilId);
            return 0L;
        }
        return (((long) bufferId) << 32) | (rbStencilId & 0xFFFFFFFFL);
    }

    public static void deleteRenderbuffer(int renderbufferId) {
        if (renderbufferId > 0) {
            GlBackend.lwjgl3().deleteRenderbuffer(renderbufferId);
        }
    }

    public static void deleteTexture(int textureId) {
        if (textureId > 0) {
            GlBackend.lwjgl3().deleteTexture(textureId);
        }
    }

    public static boolean probeNpotTextureSupport() {
        return GlBackend.lwjgl3().probeCapabilities().npotTexture();
    }

}
