package github.kasuminova.ssoptimizer.common.combat;

import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.loading.specs.HullVariantSpec;

public final class WarroomShipIconSizeState {

    public boolean sizeCached;
    public Ship    cachedShip;

    public HullVariantSpec cachedVariant;
    public HullVariantSpec cachedSpec;

    public boolean cachedIsStation;
    public boolean cachedIsStationModule;
    public boolean cachedAlive;
    public int     cachedModuleSlotCount;
    public int     cachedCollisionRadiusBits;
    public int     cachedHullSizeScaleBits;
    public float   cachedBaseUnitSize;

}
