package github.kasuminova.ssoptimizer.common.render.tessellation;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;

public final class ShipMaskTessellationToggle {
    public static final String ENABLE_PROPERTY = "ssoptimizer.render.shipmasktess.enable";

    private ShipMaskTessellationToggle() {
    }

    public static boolean isEnabled() {
        return SsoConfig.getBoolean(SsoConfigSchema.RENDER_SHIP_MASK_TESS);
    }
}
