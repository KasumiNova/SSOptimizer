package github.kasuminova.ssoptimizer.common.campaign.ui;

import com.fs.starfarer.ui.PositionImpl;

public interface PositionSortTracker {

    void ssoptimizer$markChildrenSortDirty();

    void ssoptimizer$onAddedToParent(PositionImpl owner);

    void ssoptimizer$onRemovedFromParent(PositionImpl owner);

}
