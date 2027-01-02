package github.kasuminova.ssoptimizer.common.render.campaign;

import com.fs.starfarer.campaign.fleet.ContrailEngineV2;

import java.util.Arrays;

public final class FleetMemberContrailLodState {

    private String           cachedMemberId;
    private String[]         contrailKeys;
    private ContrailEngineV2 cachedContrailEngine;

    private int cachedRemovalGen;

    private ContrailEngineV2.Contrail[] contrailHandles;

    public boolean[] cachedColorValid;
    public int[]     cachedColorRgb;
    public int[]     cachedWidthMultBits;
    public int[]     cachedDurMultBits;
    public int[]     cachedMinSegBits;

    public String[] ensureContrailKeys(final String memberId, final int clusterCount) {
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

    public ContrailEngineV2.Contrail[] ensureHandleCache(final ContrailEngineV2 contrailEngine,
                                                         final ContrailEngineDirectBridge directBridge,
                                                         final int clusterCount) {
        final int currentGen = directBridge != null ? directBridge.ssoptimizer$getRemovalGeneration() : 0;
        ContrailEngineV2.Contrail[] handles = this.contrailHandles;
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
