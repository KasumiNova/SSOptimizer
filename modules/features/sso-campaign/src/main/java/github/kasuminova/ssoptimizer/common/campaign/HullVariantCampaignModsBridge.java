package github.kasuminova.ssoptimizer.common.campaign;

import com.fs.starfarer.loading.specs.HullModSpec;

import java.util.List;

public interface HullVariantCampaignModsBridge {

    List<HullModSpec> ssoptimizer$getCampaignAdvanceMods();

    int ssoptimizer$getDModCount();

    void ssoptimizer$invalidateCampaignAdvanceMods();

}
