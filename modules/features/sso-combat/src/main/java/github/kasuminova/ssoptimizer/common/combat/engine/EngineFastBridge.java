package github.kasuminova.ssoptimizer.common.combat.engine;

import com.fs.starfarer.combat.entities.Engine.EngineState;
import com.fs.starfarer.loading.specs.EngineSlot;
import org.jspecify.annotations.Nullable;

public interface EngineFastBridge {

    EngineState ssoptimizer$getStateFast(@Nullable EngineSlot slot);

    int ssoptimizer$getEngineStatesVersion();

}
