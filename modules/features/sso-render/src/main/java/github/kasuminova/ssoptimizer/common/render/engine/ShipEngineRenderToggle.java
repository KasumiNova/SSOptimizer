package github.kasuminova.ssoptimizer.common.render.engine;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;

public final class ShipEngineRenderToggle {
    public static final String ENABLE_PROPERTY = "ssoptimizer.render.shipengine.enable";

    private ShipEngineRenderToggle() {
    }

    public static boolean isEnabled() {
        return SsoConfig.getBoolean(SsoConfigSchema.RENDER_SHIP_ENGINE_BATCH);
    }
}