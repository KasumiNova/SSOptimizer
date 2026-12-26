package github.kasuminova.flare2d.backend;

import github.kasuminova.flare2d.ExperimentalFlareApi;

/**
 * 当前 OpenGL 上下文的能力快照。
 *
 * <p>实例不可变，由 {@link GlBackend#probeCapabilities()} 在渲染线程探测生成。
 */
@ExperimentalFlareApi
public record GlCapabilitiesProfile(
        boolean gl33,
        boolean baseInstance,
        boolean drawElementsBaseVertex,
        boolean bufferStorage,
        boolean directStateAccess,
        boolean bindlessTexture,
        int maxTextureImageUnits,
        int maxCombinedTextureImageUnits,
        int maxAttribStackDepth,
        int maxTextureStackDepth,
        String vendor,
        String renderer
) {
    /** 无法获取上下文能力时使用的保守默认配置。 */
    public static final GlCapabilitiesProfile UNKNOWN = new GlCapabilitiesProfile(
            false,
            false,
            false,
            false,
            false,
            false,
            1,
            1,
            16,
            10,
            "",
            ""
    );

    public GlCapabilitiesProfile(
            final boolean gl33,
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
        maxTextureImageUnits = Math.max(1, maxTextureImageUnits);
        maxCombinedTextureImageUnits = Math.max(1, maxCombinedTextureImageUnits);
        maxAttribStackDepth = Math.max(1, maxAttribStackDepth);
        maxTextureStackDepth = Math.max(1, maxTextureStackDepth);
        vendor = vendor == null ? "" : vendor;
        renderer = renderer == null ? "" : renderer;
    }

    /** 返回禁用了持久缓冲映射的副本，供特定驱动绕过持久映射使用。 */
    public GlCapabilitiesProfile withoutBufferStorage() {
        if (!bufferStorage) {
            return this;
        }
        return new GlCapabilitiesProfile(
                gl33,
                baseInstance,
                drawElementsBaseVertex,
                false,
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
}
