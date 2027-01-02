package github.kasuminova.ssoptimizer.common.combat.engine;

import com.fs.starfarer.combat.entities.ContrailEmitter;
import com.fs.starfarer.combat.entities.Engine.EngineState;
import com.fs.starfarer.loading.specs.EngineSlot;
import org.lwjgl.util.vector.Vector2f;

import java.util.Map;

public final class EngineFastAdvanceState {

    public EngineSlot  lastSlot;
    public EngineState lastState;

    public EngineSlot[]      cachedSlots;
    public EngineState[]     cachedStates;
    public ContrailEmitter[] cachedEmitters;

    public int cachedCount;

    public Map<EngineSlot, EngineState> cachedStatesMap;

    public int cachedStatesVersion = -1;

    public Map<EngineSlot, ContrailEmitter> cachedEmittersMap;

    public int cachedEmittersVersion = -1;

    // 仅限战斗主线程向 ContrailEngine.addSegment 传参复用，该方法内部会拷贝坐标。
    public Vector2f scratchPos;

}
