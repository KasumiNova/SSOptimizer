package github.kasuminova.ssoptimizer.common.combat.engine;

import com.fs.starfarer.combat.entities.ContrailEmitter;
import com.fs.starfarer.combat.entities.Engine.EngineState;
import com.fs.starfarer.loading.specs.EngineSlot;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

import java.util.Map;

public final class EngineFastAdvanceState {

    public @Nullable EngineSlot  lastSlot;
    public @Nullable EngineState lastState;

    public @Nullable EngineSlot @Nullable []      cachedSlots;
    public @Nullable EngineState @Nullable []     cachedStates;
    public @Nullable ContrailEmitter @Nullable [] cachedEmitters;

    public int cachedCount;

    public @Nullable Map<EngineSlot, EngineState> cachedStatesMap;

    public int cachedStatesVersion = -1;

    public @Nullable Map<EngineSlot, ContrailEmitter> cachedEmittersMap;

    public int cachedEmittersVersion = -1;

    // 仅限战斗主线程向 ContrailEngine.addSegment 传参复用，该方法内部会拷贝坐标。
    public @Nullable Vector2f scratchPos;

}
