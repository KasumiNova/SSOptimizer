package github.kasuminova.flare2d.pass;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.texture.TextureUploads;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import java.util.Arrays;
import java.util.Objects;

final class RenderTargetImpl implements RenderTarget {

    private static final int[] EMPTY_DRAW_BUFFERS = new int[0];

    private final GlBackend backend;

    private final RenderTargetDescriptor descriptor;

    private final int[] drawBuffers;
    private final int[] managedTextures;

    private boolean ready;
    private int     fboId;
    private int     stencilRbId;
    private int     preparedContextEpoch;

    RenderTargetImpl(final GlBackend backend, final RenderTargetDescriptor descriptor) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.descriptor = Objects.requireNonNull(descriptor, "descriptor");
        final int count = descriptor.colorAttachmentCount();
        this.drawBuffers = new int[count];
        for (int i = 0; i < count; i++) {
            this.drawBuffers[i] = GL30.GL_COLOR_ATTACHMENT0 + i;
        }
        this.managedTextures = descriptor.usesManagedColorAttachments() ? new int[count] : EMPTY_DRAW_BUFFERS;
    }

    @Override
    public boolean isDefaultBackbuffer() {
        return false;
    }

    @Override
    public int width() {
        return descriptor.width();
    }

    @Override
    public int height() {
        return descriptor.height();
    }

    @Override
    public int colorAttachmentCount() {
        return descriptor.colorAttachmentCount();
    }

    @Override
    public int colorAttachmentTextureId(final int index) {
        if (descriptor.usesManagedColorAttachments()) {
            return managedTextures[index];
        }
        return descriptor.colorAttachmentTexture(index);
    }

    @Override
    public boolean hasStencilAttachment() {
        return descriptor.hasStencilAttachment();
    }

    @Override
    public int framebufferId() {
        return fboId;
    }

    @Override
    public boolean isReady() {
        return ready;
    }

    @Override
    public int preparedContextEpoch() {
        return preparedContextEpoch;
    }

    @Override
    public int[] drawBufferAttachments() {
        return drawBuffers.clone();
    }

    @Override
    public boolean prepare(final int contextEpoch) {
        if (ready && preparedContextEpoch == contextEpoch && fboId != 0) {
            return false;
        }
        final int prevDrawFbo = backend.getInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        final int prevReadFbo = backend.getInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        final boolean needStencil = descriptor.hasStencilAttachment();
        final int prevRenderbuffer = needStencil ? backend.getInteger(GL30.GL_RENDERBUFFER_BINDING) : 0;
        int createdRbo = 0;
        int createdFbo = 0;
        final int count = descriptor.colorAttachmentCount();
        final int[] createdTextures = descriptor.usesManagedColorAttachments() ? new int[count] : EMPTY_DRAW_BUFFERS;
        boolean succeeded = false;
        try {
            if (descriptor.usesManagedColorAttachments()) {
                final GlCapabilitiesProfile caps = backend.probeCapabilities();
                for (int i = 0; i < count; i++) {
                    createdTextures[i] = TextureUploads.upload2d(
                            backend,
                            caps == null ? GlCapabilitiesProfile.UNKNOWN : caps,
                            descriptor.managedColorAttachment(i),
                            null
                    );
                }
            }
            if (needStencil) {
                createdRbo = backend.createRenderbuffer();
                backend.bindRenderbuffer(GL30.GL_RENDERBUFFER, createdRbo);
                backend.renderbufferStorage(
                        GL30.GL_RENDERBUFFER,
                        GL30.GL_STENCIL_INDEX8,
                        descriptor.width(),
                        descriptor.height()
                );
            }

            createdFbo = backend.createFramebuffer();
            backend.bindFramebuffer(GL30.GL_FRAMEBUFFER, createdFbo);
            for (int i = 0; i < count; i++) {
                final int attachmentTex = descriptor.usesManagedColorAttachments()
                        ? createdTextures[i]
                        : descriptor.colorAttachmentTexture(i);
                backend.framebufferTexture2d(
                        GL30.GL_FRAMEBUFFER,
                        GL30.GL_COLOR_ATTACHMENT0 + i,
                        GL11.GL_TEXTURE_2D,
                        attachmentTex,
                        0
                );
            }
            if (createdRbo != 0) {
                backend.framebufferRenderbuffer(
                        GL30.GL_FRAMEBUFFER,
                        GL30.GL_STENCIL_ATTACHMENT,
                        GL30.GL_RENDERBUFFER,
                        createdRbo
                );
            }
            backend.drawBuffers(drawBuffers);

            final int status = backend.checkFramebufferStatus(GL30.GL_FRAMEBUFFER);
            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException(
                        "离屏渲染目标 FBO 完整性校验失败 (" + descriptor.name() + "): status=0x"
                                + Integer.toHexString(status)
                );
            }

            if (descriptor.usesManagedColorAttachments()) {
                System.arraycopy(createdTextures, 0, managedTextures, 0, count);
            }
            fboId = createdFbo;
            stencilRbId = createdRbo;
            preparedContextEpoch = contextEpoch;
            ready = true;
            succeeded = true;
            return true;
        } finally {
            restoreFramebuffers(prevDrawFbo, prevReadFbo);
            if (needStencil) {
                backend.bindRenderbuffer(GL30.GL_RENDERBUFFER, prevRenderbuffer);
            }
            if (!succeeded) {
                if (createdFbo != 0) {
                    backend.deleteFramebuffer(createdFbo);
                }
                if (createdRbo != 0) {
                    backend.deleteRenderbuffer(createdRbo);
                }
                for (final int tex : createdTextures) {
                    if (tex != 0) {
                        backend.deleteTexture(tex);
                    }
                }
            }
        }
    }

    private void restoreFramebuffers(final int drawFbo, final int readFbo) {
        if (drawFbo == readFbo) {
            backend.bindFramebuffer(GL30.GL_FRAMEBUFFER, drawFbo);
        } else {
            backend.bindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFbo);
            backend.bindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFbo);
        }
    }

    @Override
    public void onContextRecreated() {
        ready = false;
        fboId = 0;
        stencilRbId = 0;
        Arrays.fill(managedTextures, 0);
        preparedContextEpoch = 0;
    }

    @Override
    public void close() {
        if (fboId != 0) {
            backend.deleteFramebuffer(fboId);
            fboId = 0;
        }
        if (stencilRbId != 0) {
            backend.deleteRenderbuffer(stencilRbId);
            stencilRbId = 0;
        }
        for (int i = 0; i < managedTextures.length; i++) {
            if (managedTextures[i] != 0) {
                backend.deleteTexture(managedTextures[i]);
                managedTextures[i] = 0;
            }
        }
        ready = false;
        preparedContextEpoch = 0;
    }

    static final class DefaultBackbufferTarget implements RenderTarget {

        private final int width;
        private final int height;

        DefaultBackbufferTarget(final int width, final int height) {
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("默认帧缓冲尺寸必须为正整数: " + width + "x" + height);
            }
            this.width = width;
            this.height = height;
        }

        @Override
        public boolean isDefaultBackbuffer() {
            return true;
        }

        @Override
        public int width() {
            return width;
        }

        @Override
        public int height() {
            return height;
        }

        @Override
        public int colorAttachmentCount() {
            return 1;
        }

        @Override
        public boolean hasStencilAttachment() {
            return false;
        }

        @Override
        public int framebufferId() {
            return 0;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public int preparedContextEpoch() {
            return 0;
        }

        @Override
        public boolean prepare(final int contextEpoch) {
            return false;
        }

        @Override
        public int[] drawBufferAttachments() {
            return EMPTY_DRAW_BUFFERS;
        }

        @Override
        public void onContextRecreated() {
        }

        @Override
        public void close() {
        }

    }

}
