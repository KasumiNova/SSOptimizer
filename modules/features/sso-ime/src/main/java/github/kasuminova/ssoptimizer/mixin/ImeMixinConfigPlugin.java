package github.kasuminova.ssoptimizer.mixin;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;

import java.util.Map;

public final class ImeMixinConfigPlugin extends AbstractSsoMixinConfigPlugin {
    public static final String IME_DISABLE_PROPERTY = "ssoptimizer.disable.ime";

    private static final Map<String, String> DISABLE_KEYS = Map.of(
            "ime.TooltipTextFieldFactoryMixin", "tooltiptextfieldime",
            "ime.SettingsTextFieldFactoryMixin", "settingstextfieldime",
            "ime.TextFieldImplementationMixin", "textfieldimplime"
    );

    public ImeMixinConfigPlugin() {
        super(DISABLE_KEYS);
    }

    @Override
    protected boolean shouldApplyModuleMixin(final String targetClassName, final String mixinClassName) {
        if (!SsoConfig.getBoolean(SsoConfigSchema.IME_ENABLE)) {
            logger.debug("[SSOptimizer] IME mixin disabled via config or -D" + IME_DISABLE_PROPERTY
                    + "=true: " + mixinClassName);
            return false;
        }
        return true;
    }
}
