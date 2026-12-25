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
            1,
            1,
            16,
            10,
            "",
            ""
    );

    public GlCapabilitiesProfile {
        maxTextureImageUnits = Math.max(1, maxTextureImageUnits);
        maxCombinedTextureImageUnits = Math.max(1, maxCombinedTextureImageUnits);
        maxAttribStackDepth = Math.max(1, maxAttribStackDepth);
        maxTextureStackDepth = Math.max(1, maxTextureStackDepth);
        vendor = vendor == null ? "" : vendor;
        renderer = renderer == null ? "" : renderer;
    }
}
