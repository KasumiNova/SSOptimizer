package github.kasuminova.ssoptimizer.common.config;

/**
 * 配置项保存后的生效方式。
 */
public enum ConfigEffect {
    /**
     * 保存后立即生效，无需重启游戏。
     */
    LIVE,
    /**
     * 需重启游戏后生效。
     */
    RESTART_REQUIRED
}
