package github.kasuminova.ssomagiclib.pipeline;

import java.util.Arrays;

public final class MagicTrailPluginState {

    public TrailTrackerAccess[] activeTrackers = new TrailTrackerAccess[256];

    public TrailTrackerAccess[] grow() {
        TrailTrackerAccess[] grown = Arrays.copyOf(activeTrackers, activeTrackers.length * 2);
        activeTrackers = grown;
        return grown;
    }

}
