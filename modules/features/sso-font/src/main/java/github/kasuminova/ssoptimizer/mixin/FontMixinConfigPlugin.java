package github.kasuminova.ssoptimizer.mixin;

import java.util.Map;

public final class FontMixinConfigPlugin extends AbstractSsoMixinConfigPlugin {
    private static final Map<String, String> DISABLE_KEYS = Map.of(
            "font.OriginalFontResourceStreamMixin", "originalfontstream"
    );

    public FontMixinConfigPlugin() {
        super(DISABLE_KEYS);
    }
}
