package github.kasuminova.ssoptimizer.common.render.campaign;

import com.fs.starfarer.campaign.fleet.ContrailEngineV2;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;

public final class FleetMemberContrailLodState {

    private static final boolean[] EMPTY_BOOLEANS = new boolean[0];
    private static final int[]     EMPTY_INTS     = new int[0];

    private @Nullable String           cachedMemberId;
    private String @Nullable []        contrailKeys;
    private @Nullable ContrailEngineV2 cachedContrailEngine;

    private int cachedRemovalGen;

    private ContrailEngineV2.@Nullable Contrail @Nullable [] contrailHandles;

    public boolean[] cachedColorValid    = EMPTY_BOOLEANS;
    public int[]     cachedColorRgb      = EMPTY_INTS;
    public int[]     cachedWidthMultBits = EMPTY_INTS;
    public int[]     cachedDurMultBits   = EMPTY_INTS;
    public int[]     cachedMinSegBits    = EMPTY_INTS;

    public String[] ensureContrailKeys(final @Nullable String memberId, final int clusterCount) {
        String[] keys = this.contrailKeys;
        if (keys != null && keys.length == clusterCount
                && (memberId == null
                        ? this.cachedMemberId == null
                        : memberId.equals(this.cachedMemberId))) {
            return keys;
        }
        keys = new String[clusterCount];
        for (int i = 0; i < clusterCount; i++) {
            keys[i] = memberId + "_1_" + i;
        }
        this.cachedMemberId = memberId;
        this.contrailKeys = keys;
        this.contrailHandles = null;
        return keys;
    }

    public ContrailEngineV2.@Nullable Contrail[] ensureHandleCache(final ContrailEngineV2 contrailEngine,
                                                                   final @Nullable ContrailEngineDirectBridge directBridge,
                                                                   final int clusterCount) {
        final int currentGen = directBridge != null ? directBridge.ssoptimizer$getRemovalGeneration() : 0;
        ContrailEngineV2.@Nullable Contrail[] handles = this.contrailHandles;
        if (handles == null || handles.length != clusterCount) {
            handles = new ContrailEngineV2.Contrail[clusterCount];
            this.contrailHandles = handles;
            this.cachedColorValid = new boolean[clusterCount];
            this.cachedColorRgb = new int[clusterCount];
            this.cachedWidthMultBits = new int[clusterCount];
            this.cachedDurMultBits = new int[clusterCount];
            this.cachedMinSegBits = new int[clusterCount];
            this.cachedContrailEngine = contrailEngine;
            this.cachedRemovalGen = currentGen;
            return handles;
        }
        if (this.cachedContrailEngine != contrailEngine
                || (directBridge != null && this.cachedRemovalGen != currentGen)) {
            Arrays.fill(handles, null);
            Arrays.fill(this.cachedColorValid, false);
            this.cachedContrailEngine = contrailEngine;
            this.cachedRemovalGen = currentGen;
        }
        return handles;
    }

}
