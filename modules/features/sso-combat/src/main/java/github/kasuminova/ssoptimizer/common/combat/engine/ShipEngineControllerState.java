package github.kasuminova.ssoptimizer.common.combat.engine;

import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.combat.entities.ship.MovementStatsProvider;
import org.jspecify.annotations.Nullable;

public final class ShipEngineControllerState {

    public boolean zeroFluxBoostClean;
    public boolean engineDamageClean;
    public boolean clearedZeroFluxThisCall;
    public boolean clearedEngineDamageThisCall;

    public @Nullable MovementStatsProvider cachedStatsProvider;

    public @Nullable MutableStat cachedMaxSpeedStat;
    public @Nullable MutableStat cachedAccelStat;
    public @Nullable MutableStat cachedDecelStat;
    public @Nullable MutableStat cachedMaxTurnRateStat;
    public @Nullable MutableStat cachedTurnAccelStat;

    public boolean zeroFluxCacheValid;
    public int     lastZeroFluxMaxSpeedGen;
    public float   lastAppliedZeroFluxBoost;

}
