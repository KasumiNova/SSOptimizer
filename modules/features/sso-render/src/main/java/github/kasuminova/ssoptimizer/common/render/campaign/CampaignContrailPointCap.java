package github.kasuminova.ssoptimizer.common.render.campaign;

import com.fs.starfarer.campaign.fleet.ContrailEngineV2;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import org.jspecify.annotations.Nullable;

public final class CampaignContrailPointCap {

    public static final int CONTRAIL_MAX_POINTS = 256;

    private CampaignContrailPointCap() {
    }

    public static int maxPoints() {
        return SsoConfig.getInt(SsoConfigSchema.RENDER_CONTRAIL_MAX_POINTS);
    }

    public static boolean isContrailPointCapReached(final ContrailEngineV2.@Nullable Contrail contrail,
                                                    final int maxPoints) {
        return maxPoints > 0 && contrail != null && contrail.points.size() >= maxPoints;
    }

}
