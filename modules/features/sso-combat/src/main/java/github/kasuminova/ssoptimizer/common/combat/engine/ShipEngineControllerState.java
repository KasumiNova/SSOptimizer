package github.kasuminova.ssoptimizer.common.combat.engine;

import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.combat.entities.ship.MovementStatsProvider;

public final class ShipEngineControllerState {

    public boolean zeroFluxBoostClean;
    public boolean engineDamageClean;
    public boolean clearedZeroFluxThisCall;
    public boolean clearedEngineDamageThisCall;

    public MovementStatsProvider cachedStatsProvider;

    public MutableStat cachedMaxSpeedStat;
    public MutableStat cachedAccelStat;
    public MutableStat cachedDecelStat;
    public MutableStat cachedMaxTurnRateStat;
    public MutableStat cachedTurnAccelStat;

    public boolean zeroFluxCacheValid;
    public int     lastZeroFluxMaxSpeedGen;
    public float   lastAppliedZeroFluxBoost;

}
