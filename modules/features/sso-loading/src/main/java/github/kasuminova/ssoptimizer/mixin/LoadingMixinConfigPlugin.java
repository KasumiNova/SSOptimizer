package github.kasuminova.ssoptimizer.mixin;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;

import java.util.Set;

public final class LoadingMixinConfigPlugin extends AbstractSsoMixinConfigPlugin {
    private static final Set<String> BRIDGE_ONLY_MIXINS = Set.of(
            "loading.TextureLoaderUploadMixin"
    );

    private static final Set<String> DIRECT_ONLY_MIXINS = Set.of(
            "loading.TextureLoaderUploadDirectMixin"
    );

    private static final String OGG_DECODER_MIXIN = MIXIN_PACKAGE_PREFIX + "loading.OggDecoderMixin";

    public LoadingMixinConfigPlugin() {
        super(BRIDGE_ONLY_MIXINS, DIRECT_ONLY_MIXINS);
    }

    @Override
    protected boolean shouldApplyModuleMixin(final String targetClassName, final String mixinClassName) {
        if (OGG_DECODER_MIXIN.equals(mixinClassName)
                && !SsoConfig.getBoolean(SsoConfigSchema.LOADING_PARALLEL_SOUND)) {
            logger.debug("[SSOptimizer] loading.parallelSound 已关闭，禁用原生 OGG 解码 Mixin: " + mixinClassName);
            return false;
        }
        return true;
    }
}
