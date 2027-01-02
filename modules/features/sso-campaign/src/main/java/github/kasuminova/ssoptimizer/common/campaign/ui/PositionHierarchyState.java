package github.kasuminova.ssoptimizer.common.campaign.ui;

import com.fs.starfarer.ui.PositionImpl;

public final class PositionHierarchyState {

    private static int multiOwnerBaseEpoch;

    public final Object owner;
    public boolean      childrenSortDirty    = true;
    public int          lastSortedMultiEpoch = -1;
    public boolean      containsSelf;
    public PositionImpl ownerParent;
    public boolean      hasMultipleOwners;

    public PositionHierarchyState(final Object owner) {
        this.owner = owner;
    }

    public static int multiOwnerBaseEpoch() {
        return multiOwnerBaseEpoch;
    }

    public static void bumpMultiOwnerBaseEpoch() {
        multiOwnerBaseEpoch++;
    }

}
