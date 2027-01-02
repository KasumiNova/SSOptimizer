package github.kasuminova.ssoptimizer.common.render.entity;

import com.fs.starfarer.api.combat.CombatEngineLayers;

public final class ShipModernRenderState {

    public final Object       owner;
    public CombatEngineLayers preparedLayer;

    public ShipModernRenderState(final Object owner) {
        this.owner = owner;
    }

}
