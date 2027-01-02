package github.kasuminova.ssoptimizer.common.campaign.ui;

import com.fs.starfarer.ui.PositionImpl;
import org.jspecify.annotations.Nullable;

public final class PositionHierarchyState {

    private static int multiOwnerBaseEpoch;

    public final Object owner;

    public boolean childrenSortDirty    = true;
    public int     lastSortedMultiEpoch = -1;
    public boolean containsSelf;
    public boolean hasMultipleOwners;

    public @Nullable PositionImpl ownerParent;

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
