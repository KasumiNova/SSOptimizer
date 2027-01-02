package github.kasuminova.ssoptimizer.common.combat.ai;

import com.fs.starfarer.combat.CollisionGridQuery;
import com.fs.starfarer.combat.entities.Ship;

import java.util.ArrayList;
import java.util.EnumSet;

public final class CombatEngineAiState {

    public static final ArrayList<Ship> EMPTY_SHIP_LIST = new ArrayList<>(0);

    public CollisionGridQuery incomingDamageGrid;

    public float maxShipCollisionRadius;
    public float currentAdvanceAmount;
    public float fastTimePass = 1.0f;

    public EnumSet<Ship.ShipCommand>       playerBlockedCommands;
    public ArrayList<Ship.ShipCommandItem> playerCommands;

    public Ship[]  fastTimeSnapshot     = new Ship[16];
    public Ship[]  fastTimeSliceShips   = new Ship[16];
    public float[] fastTimeSliceAmounts = new float[16];

}
