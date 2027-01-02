package github.kasuminova.ssoptimizer.common.campaign;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;

/**
 * 在舰队可见性精判前按原版距离出口剪枝，仅限战役主线程调用。
 * 调用方必须先排除无传感器轮廓的目标，以及传感器全局关闭时的玩家观察方。
 */
public final class TacticalVisibilityPrefilter {

    private static volatile boolean enabled = SsoConfig.getBoolean(SsoConfigSchema.CAMPAIGN_TACTICAL_PREFILTER);

    static {
        SsoConfig.addChangeListener(cfg -> enabled = cfg.getBoolean(SsoConfigSchema.CAMPAIGN_TACTICAL_PREFILTER));
    }

    private TacticalVisibilityPrefilter() {
    }

    public static boolean isEnabled() {
        return enabled;
    }

    /**
     * 仅在原版距离判定必然不可见时返回 true，调用方须先排除两个距离无关出口。
     */
    public static boolean isDefinitelyInvisible(final float centerDist,
                                                final float targetRadius,
                                                final float viewerRadius,
                                                final float sensorRangeMax,
                                                final float extendedDetectedAtRange) {
        float adjusted = centerDist - targetRadius - viewerRadius;
        if (adjusted < 0.0F) {
            adjusted = 0.0F;
        }
        return adjusted > sensorRangeMax + extendedDetectedAtRange;
    }

}
