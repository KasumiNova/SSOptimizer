package github.kasuminova.ssoptimizer.mixin;

import java.util.Map;

public final class ImeMixinConfigPlugin extends AbstractSsoMixinConfigPlugin {
    private static final Map<String, String> DISABLE_KEYS = Map.of(
            "ime.TooltipTextFieldFactoryMixin", "tooltiptextfieldime",
            "ime.SettingsTextFieldFactoryMixin", "settingstextfieldime",
            "ime.TextFieldImplementationMixin", "textfieldimplime"
    );

    public ImeMixinConfigPlugin() {
        super(DISABLE_KEYS);
    }
}
