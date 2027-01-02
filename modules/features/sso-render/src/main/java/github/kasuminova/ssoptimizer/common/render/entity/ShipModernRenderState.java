package github.kasuminova.ssoptimizer.common.render.entity;

import com.fs.starfarer.api.combat.CombatEngineLayers;
import org.jspecify.annotations.Nullable;

public final class ShipModernRenderState {

    public final Object owner;

    public @Nullable CombatEngineLayers preparedLayer;

    public ShipModernRenderState(final Object owner) {
        this.owner = owner;
    }

}
