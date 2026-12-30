package github.kasuminova.ssoptimizer.common.campaign;

import com.fs.starfarer.api.campaign.SectorEntityToken;

public interface CampaignEngineIndexBridge {
    void ssoptimizer$onEntityRenamed(SectorEntityToken entity, String oldId, String newId);
}
