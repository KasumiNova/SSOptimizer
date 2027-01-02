package github.kasuminova.ssoptimizer.common.combat;

import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import org.jspecify.annotations.Nullable;

public final class WarroomShipIconSizeState {

    public boolean sizeCached;

    public @Nullable Ship cachedShip;

    public @Nullable HullVariantSpec cachedVariant;
    public @Nullable HullVariantSpec cachedSpec;

    public boolean cachedIsStation;
    public boolean cachedIsStationModule;
    public boolean cachedAlive;
    public int     cachedModuleSlotCount;
    public int     cachedCollisionRadiusBits;
    public int     cachedHullSizeScaleBits;
    public float   cachedBaseUnitSize;

}
