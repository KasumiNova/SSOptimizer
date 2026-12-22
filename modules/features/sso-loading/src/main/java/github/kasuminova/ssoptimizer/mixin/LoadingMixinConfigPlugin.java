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
    private static final String SCRIPT_STORE_DEFERRED_MIXIN = MIXIN_PACKAGE_PREFIX + "loading.ScriptStoreDeferredLoadingMixin";
    private static final String BASE_STATE_TEX_COMPRESS_OVERLAY_MIXIN =
            MIXIN_PACKAGE_PREFIX + "loading.BaseGameStateTexCompressOverlayMixin";
    private static final String COMBAT_STATE_TEX_COMPRESS_OVERLAY_MIXIN =
            MIXIN_PACKAGE_PREFIX + "loading.CombatStateTexCompressOverlayMixin";
    private static final String TEXTURE_MANAGER_MIXIN =
            MIXIN_PACKAGE_PREFIX + "loading.TextureManagerMixin";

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
        if (SCRIPT_STORE_DEFERRED_MIXIN.equals(mixinClassName)
                && !SsoConfig.getBoolean(SsoConfigSchema.LOADING_DEFERRED_SCRIPT_LOADING)) {
            logger.debug("[SSOptimizer] loading.deferredScriptLoading 已关闭，禁用脚本分级延迟加载 Mixin: " + mixinClassName);
            return false;
        }
        if ((BASE_STATE_TEX_COMPRESS_OVERLAY_MIXIN.equals(mixinClassName)
                || COMBAT_STATE_TEX_COMPRESS_OVERLAY_MIXIN.equals(mixinClassName))
                && !SsoConfig.getBoolean(SsoConfigSchema.LOADING_TEX_COMPRESS)) {
            logger.debug("[SSOptimizer] loading.texCompress 已关闭，禁用纹理压缩进度条 Mixin: " + mixinClassName);
            return false;
        }
        if (TEXTURE_MANAGER_MIXIN.equals(mixinClassName)
                && !SsoConfig.getBoolean(SsoConfigSchema.LOADING_LAZY_TEXTURE)
                && !SsoConfig.getBoolean(SsoConfigSchema.LOADING_TEX_COMPRESS)) {
            logger.debug("[SSOptimizer] loading.lazyTexture 与 loading.texCompress 均已关闭，禁用纹理表包装 Mixin: " + mixinClassName);
            return false;
        }
        return true;
    }
}
