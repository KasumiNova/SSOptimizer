package github.kasuminova.ssoptimizer.mixin;

import java.util.Map;
import java.util.Set;

public final class LoadingMixinConfigPlugin extends AbstractSsoMixinConfigPlugin {
    private static final Map<String, String> DISABLE_KEYS = Map.of(
            "loading.TextureLoaderMixin", "textureloader",
            "loading.TextureLoaderUploadMixin", "textureloader",
            "loading.TextureLoaderUploadDirectMixin", "textureloader",
            "loading.ResourceLoaderOpenStreamFallbackMixin", "caseinsensitiveresource"
    );

    private static final Set<String> BRIDGE_ONLY_MIXINS = Set.of(
            "loading.TextureLoaderUploadMixin"
    );

    private static final Set<String> DIRECT_ONLY_MIXINS = Set.of(
            "loading.TextureLoaderUploadDirectMixin"
    );

    public LoadingMixinConfigPlugin() {
        super(DISABLE_KEYS, BRIDGE_ONLY_MIXINS, DIRECT_ONLY_MIXINS);
    }
}
