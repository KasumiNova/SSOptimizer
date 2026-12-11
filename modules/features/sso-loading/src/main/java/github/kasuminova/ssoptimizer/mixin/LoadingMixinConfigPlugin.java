package github.kasuminova.ssoptimizer.mixin;

import java.util.Set;

public final class LoadingMixinConfigPlugin extends AbstractSsoMixinConfigPlugin {
    private static final Set<String> BRIDGE_ONLY_MIXINS = Set.of(
            "loading.TextureLoaderUploadMixin"
    );

    private static final Set<String> DIRECT_ONLY_MIXINS = Set.of(
            "loading.TextureLoaderUploadDirectMixin"
    );

    public LoadingMixinConfigPlugin() {
        super(BRIDGE_ONLY_MIXINS, DIRECT_ONLY_MIXINS);
    }
}
