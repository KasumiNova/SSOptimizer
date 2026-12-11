package github.kasuminova.ssoptimizer.mixin;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;

public final class FontMixinConfigPlugin extends AbstractSsoMixinConfigPlugin {
    public FontMixinConfigPlugin() {
        super();
    }

    @Override
    protected boolean shouldApplyModuleMixin(final String targetClassName, final String mixinClassName) {
        if (mixinClassName.endsWith(".font.OriginalFontResourceStreamMixin")
                && !SsoConfig.getBoolean(SsoConfigSchema.FONT_TTF_ENABLE)) {
            logger.debug("[SSOptimizer] TrueType 动态字体已通过配置关闭，跳过 Mixin: " + mixinClassName);
            return false;
        }
        return true;
    }
}
