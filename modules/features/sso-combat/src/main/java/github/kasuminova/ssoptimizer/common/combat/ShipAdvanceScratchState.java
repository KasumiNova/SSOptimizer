package github.kasuminova.ssoptimizer.common.combat;

import org.jspecify.annotations.Nullable;

import java.util.HashSet;

public final class ShipAdvanceScratchState {

    private static final int MAX_RETAINED_WEAPON_SET_ELEMENTS = 64;

    public final Object owner;

    private @Nullable ReusableFastHashSet cmdSeenSet;
    private @Nullable ReusableFastHashSet groupedWeaponsSet;

    private boolean cmdSetInUse;
    private boolean weaponSetInUse;
    private int     advanceDepth;

    public ShipAdvanceScratchState(final Object owner) {
        this.owner = owner;
    }

    public void enterAdvance() {
        this.advanceDepth++;
    }

    public void exitAdvance() {
        this.advanceDepth--;
        if (this.advanceDepth == 0) {
            if (this.cmdSetInUse) {
                this.cmdSetInUse = false;
                if (this.cmdSeenSet != null) {
                    this.cmdSeenSet.clear();
                }
            }
            if (this.weaponSetInUse) {
                this.weaponSetInUse = false;
                if (this.groupedWeaponsSet != null) {
                    this.groupedWeaponsSet.clearAndTrim(MAX_RETAINED_WEAPON_SET_ELEMENTS);
                }
            }
        }
    }

    public HashSet<Object> borrowCommandSeenSet() {
        if (this.advanceDepth != 1 || this.cmdSetInUse) {
            return new HashSet<>();
        }
        ReusableFastHashSet set = this.cmdSeenSet;
        if (set == null) {
            set = new ReusableFastHashSet(8);
            this.cmdSeenSet = set;
        } else {
            set.clear();
        }
        this.cmdSetInUse = true;
        return set;
    }

    public HashSet<Object> borrowGroupedWeaponsSet() {
        if (this.advanceDepth != 1 || this.weaponSetInUse) {
            return new HashSet<>();
        }
        ReusableFastHashSet set = this.groupedWeaponsSet;
        if (set == null) {
            set = new ReusableFastHashSet(16);
            this.groupedWeaponsSet = set;
        } else {
            set.clear();
        }
        this.weaponSetInUse = true;
        return set;
    }

}
