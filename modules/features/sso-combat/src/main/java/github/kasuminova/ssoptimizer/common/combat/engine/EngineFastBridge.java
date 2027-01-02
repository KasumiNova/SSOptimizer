package github.kasuminova.ssoptimizer.common.combat.engine;

import com.fs.starfarer.combat.entities.Engine.EngineState;
import com.fs.starfarer.loading.specs.EngineSlot;

public interface EngineFastBridge {

    EngineState ssoptimizer$getStateFast(EngineSlot slot);

    int ssoptimizer$getEngineStatesVersion();

}
