package github.kasuminova.ssoptimizer.api.mod;

/**
 * 表示 SSO 模组在当前启动周期中的解析与运行状态。
 */
public enum SsoModState {
    /**
     * 已通过全部校验并在当前进程挂载激活。
     */
    ACTIVE,
    /**
     * 已被用户在配置文件或设置面板中手动禁用。
     */
    DISABLED_BY_USER,
    /**
     * 未启用必需的游戏模组，或已启用的游戏模组版本不满足范围要求。
     */
    INACTIVE_MISSING_GAME_MOD,
    /**
     * 当前 SSO 版本、API 版本或游戏版本不满足模组声明条件。
     */
    INACTIVE_VERSION_MISMATCH,
    /**
     * 缺少依赖的其他 SSO 模组，或依赖图中存在循环依赖。
     */
    INACTIVE_MISSING_SSO_MOD,
    /**
     * 与已启用的游戏模组或其他 SSO 模组冲突，或存在重复的模组 ID。
     */
    INACTIVE_CONFLICT,
    /**
     * 目标命名空间（obf 或 named）与当前运行模式不匹配。
     */
    INACTIVE_NAMESPACE_MISMATCH,
    /**
     * 模组清单文件缺失、格式非法或缺少必需字段。
     */
    INVALID_MANIFEST,
    /**
     * 模组入口类加载或初始化阶段抛出异常。
     */
    FAILED_INIT
}
