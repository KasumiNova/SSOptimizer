package github.kasuminova.ssoptimizer.common.campaign;

import com.fs.starfarer.api.campaign.SectorEntityToken;
import org.jspecify.annotations.Nullable;

public interface CampaignEngineIndexBridge {

    void ssoptimizer$onEntityRenamed(@Nullable SectorEntityToken entity, @Nullable String oldId, @Nullable String newId);

}
