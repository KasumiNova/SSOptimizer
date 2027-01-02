package github.kasuminova.flare2d.backend;

import github.kasuminova.flare2d.ExperimentalFlareApi;

/**
 * 当前 OpenGL 上下文的能力快照。
 *
 * <p>实例不可变，由 {@link GlBackend#probeCapabilities()} 在渲染线程探测生成。
 */
@ExperimentalFlareApi
public record GlCapabilitiesProfile(
        boolean gl12,
        boolean gl14,
        boolean gl30,
        boolean gl31,
        boolean gl33,
        boolean gl42,
        boolean gl43,
        boolean vertexArrayObject,
        boolean npotTexture,
        boolean pixelBufferObject,
        boolean framebufferObject,
        boolean framebufferBlit,
        boolean framebufferSrgb,
        boolean baseInstance,
        boolean drawElementsBaseVertex,
        boolean bufferStorage,
        boolean directStateAccess,
        boolean shaderStorageBuffer,
        boolean shadingLanguage420pack,
        boolean bindlessTexture,
        boolean arbBindlessTexture,
        boolean textureCompressionBptc,
        boolean textureCompressionS3tc,
        int maxTextureSize,
        int maxTextureImageUnits,
        int maxCombinedTextureImageUnits,
        int maxDrawBuffers,
        int maxUniformBlockSize,
        int maxUniformBufferBindings,
        int maxSsboBindings,
        int maxAttribStackDepth,
        int maxTextureStackDepth,
        String vendor,
        String renderer,
        String version
) {

    /**
     * 无法获取上下文能力时使用的保守默认配置。
     */
    public static final GlCapabilitiesProfile UNKNOWN = new GlCapabilitiesProfile(
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            64,
            1,
            1,
            1,
            0,
            0,
            0,
            16,
            10,
            "",
            "",
            ""
    );

    public GlCapabilitiesProfile(final boolean gl33,
                                 final boolean baseInstance,
                                 final boolean drawElementsBaseVertex,
                                 final boolean bufferStorage,
                                 final boolean directStateAccess,
                                 final boolean bindlessTexture,
                                 final int maxTextureImageUnits,
                                 final int maxCombinedTextureImageUnits,
                                 final int maxAttribStackDepth,
                                 final int maxTextureStackDepth,
                                 final String vendor,
                                 final String renderer
    ) {
        this(
                true,
                true,
                gl33,
                gl33,
                gl33,
                baseInstance,
                bufferStorage,
                gl33,
                true,
                gl33,
                gl33,
                gl33,
                gl33,
                baseInstance,
                drawElementsBaseVertex,
                bufferStorage,
                directStateAccess,
                bufferStorage,
                baseInstance,
                bindlessTexture,
                bindlessTexture,
                false,
                false,
                16384,
                maxTextureImageUnits,
                maxCombinedTextureImageUnits,
                gl33 ? 8 : 1,
                gl33 ? 65536 : 0,
                gl33 ? 36 : 0,
                bufferStorage ? 8 : 0,
                maxAttribStackDepth,
                maxTextureStackDepth,
                vendor,
                renderer,
                ""
        );
    }

    public GlCapabilitiesProfile(final boolean gl33,
                                 final boolean baseInstance,
                                 final boolean bufferStorage,
                                 final boolean directStateAccess,
                                 final boolean bindlessTexture,
                                 final int maxTextureImageUnits,
                                 final int maxCombinedTextureImageUnits,
                                 final int maxAttribStackDepth,
                                 final int maxTextureStackDepth,
                                 final String vendor,
                                 final String renderer
    ) {
        this(
                gl33,
                baseInstance,
                gl33,
                bufferStorage,
                directStateAccess,
                bindlessTexture,
                maxTextureImageUnits,
                maxCombinedTextureImageUnits,
                maxAttribStackDepth,
                maxTextureStackDepth,
                vendor,
                renderer
        );
    }

    public GlCapabilitiesProfile {
        maxTextureSize = Math.max(64, maxTextureSize);
        maxTextureImageUnits = Math.max(1, maxTextureImageUnits);
        maxCombinedTextureImageUnits = Math.max(1, maxCombinedTextureImageUnits);
        maxDrawBuffers = Math.max(1, maxDrawBuffers);
        maxUniformBlockSize = Math.max(0, maxUniformBlockSize);
        maxUniformBufferBindings = Math.max(0, maxUniformBufferBindings);
        maxSsboBindings = Math.max(0, maxSsboBindings);
        maxAttribStackDepth = Math.max(1, maxAttribStackDepth);
        maxTextureStackDepth = Math.max(1, maxTextureStackDepth);
        vendor = vendor == null ? "" : vendor;
        renderer = renderer == null ? "" : renderer;
        version = version == null ? "" : version;
    }

    /**
     * 返回禁用了持久缓冲映射的副本，供特定驱动绕过持久映射使用。
     */
    public GlCapabilitiesProfile withoutBufferStorage() {
        if (!bufferStorage) {
            return this;
        }
        return new GlCapabilitiesProfile(
                gl12,
                gl14,
                gl30,
                gl31,
                gl33,
                gl42,
                gl43,
                vertexArrayObject,
                npotTexture,
                pixelBufferObject,
                framebufferObject,
                framebufferBlit,
                framebufferSrgb,
                baseInstance,
                drawElementsBaseVertex,
                false,
                directStateAccess,
                shaderStorageBuffer,
                shadingLanguage420pack,
                bindlessTexture,
                arbBindlessTexture,
                textureCompressionBptc,
                textureCompressionS3tc,
                maxTextureSize,
                maxTextureImageUnits,
                maxCombinedTextureImageUnits,
                maxDrawBuffers,
                maxUniformBlockSize,
                maxUniformBufferBindings,
                maxSsboBindings,
                maxAttribStackDepth,
                maxTextureStackDepth,
                vendor,
                renderer,
                version
        );
    }

}
