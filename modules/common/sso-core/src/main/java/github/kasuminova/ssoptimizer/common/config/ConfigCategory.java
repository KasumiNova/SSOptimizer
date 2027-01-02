package github.kasuminova.ssoptimizer.common.config;

/**
 * 玩家可见配置项的功能分类。
 */
public enum ConfigCategory {

    PROFILER("性能分析"),
    RENDER("渲染与性能"),
    CAMPAIGN_COMBAT("战役与战斗"),
    LOADING("加载与显存"),
    FONT_IME("字体与输入法"),
    SAVE("存档优化"),
    DIAGNOSTICS("诊断与日志");

    private final String displayName;

    ConfigCategory(final String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

}
