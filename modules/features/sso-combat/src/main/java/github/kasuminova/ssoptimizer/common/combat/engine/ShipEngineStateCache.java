package github.kasuminova.ssoptimizer.common.combat.engine;

import com.fs.starfarer.combat.entities.Engine;
import com.fs.starfarer.combat.entities.Engine.EngineState;
import org.jspecify.annotations.Nullable;

public final class ShipEngineStateCache {

    public @Nullable Engine      cachedEngineGlow;
    public @Nullable EngineState cachedEngineState;

    public int cachedEngineStatesVersion = -1;

}
