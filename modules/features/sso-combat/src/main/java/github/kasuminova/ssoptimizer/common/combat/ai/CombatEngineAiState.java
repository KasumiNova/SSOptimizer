package github.kasuminova.ssoptimizer.common.combat.ai;

import com.fs.starfarer.combat.CollisionGridQuery;
import com.fs.starfarer.combat.entities.Ship;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumSet;

public final class CombatEngineAiState {

    public static final ArrayList<Ship> EMPTY_SHIP_LIST = new ArrayList<>(0);

    public @Nullable CollisionGridQuery incomingDamageGrid;

    public float maxShipCollisionRadius;
    public float currentAdvanceAmount;
    public float fastTimePass = 1.0f;

    public @Nullable EnumSet<Ship.ShipCommand>       playerBlockedCommands;
    public @Nullable ArrayList<Ship.ShipCommandItem> playerCommands;

    public @Nullable Ship[] fastTimeSnapshot   = new @Nullable Ship[16];
    public @Nullable Ship[] fastTimeSliceShips = new @Nullable Ship[16];

    public float[] fastTimeSliceAmounts = new float[16];

}
