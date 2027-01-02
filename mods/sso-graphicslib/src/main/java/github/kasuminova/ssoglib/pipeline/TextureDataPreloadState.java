package github.kasuminova.ssoglib.pipeline;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class TextureDataPreloadState {
    public static boolean alwaysPreloadIndexBuilt;
    public static final Set<String> alwaysPreloadShipHulls = new HashSet<>();
    public static final Set<String> alwaysPreloadFighterHulls = new HashSet<>();
    public static final Set<String> alwaysPreloadWeapons = new HashSet<>();
    public static final Set<String> alwaysPreloadMissileHulls = new HashSet<>();
    public static final Set<String> missingShipJsonHulls = new HashSet<>();
    public static List<NormalBakeExecutor.SpecCandidate> cachedCandidates;
    public static boolean bypassAutoGenSingle;

    private TextureDataPreloadState() {
    }
}
