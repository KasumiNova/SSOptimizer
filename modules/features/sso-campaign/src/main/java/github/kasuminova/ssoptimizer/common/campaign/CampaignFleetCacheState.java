package github.kasuminova.ssoptimizer.common.campaign;

import com.fs.starfarer.api.combat.ShipAPI;
import org.jspecify.annotations.Nullable;

public final class CampaignFleetCacheState {

    // 绑定宿主实例，防止 CampaignFleet 浅拷贝后与原实例共享缓存。
    public final Object owner;

    public long    ownStrengthFrame = -1L;
    public int     ownStrengthVersion;
    public float   cachedOwnStrength;
    public float   cachedLowCrStrength;
    public float   cachedOwnFp;
    public boolean cachedAllCiv;
    public boolean cachedAllNoFighters;

    public long  otherStrengthFrame = -1L;
    public int   otherStrengthVersion;
    public float cachedOtherStrength;
    public float cachedOtherFp;

    public boolean countsCacheValid;
    public int     lastMembershipVersion;
    public int     lastMemberCount = -1;

    public long    lastSensorSignature;
    public boolean lastIsPlayerFleet;
    public float   cachedBaseProfile;
    public float   cachedBaseStrength;

    public ShipAPI.@Nullable HullSize preUpdateLargestShipSize;

    public CampaignFleetCacheState(final Object owner) {
        this.owner = owner;
    }

}
