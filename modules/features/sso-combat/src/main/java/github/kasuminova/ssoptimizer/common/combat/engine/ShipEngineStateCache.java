package github.kasuminova.ssoptimizer.common.combat.engine;

import com.fs.starfarer.combat.entities.Engine;
import com.fs.starfarer.combat.entities.Engine.EngineState;

public final class ShipEngineStateCache {

    public Engine      cachedEngineGlow;
    public EngineState cachedEngineState;
    public int         cachedEngineStatesVersion = -1;

}
