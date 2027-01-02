package github.kasuminova.ssoptimizer.common.profiler;

/**
 * 游戏主流程阶段，用于划分性能分析自动录制区间与输出文件前缀。
 */
public enum GameFlowPhase {

    STARTUP("startup", "启动加载"),
    TITLE_SCREEN("title", "主菜单"),
    CAMPAIGN("campaign", "战役"),
    COMBAT("combat", "战斗"),
    SAVE("save", "存档"),
    LOAD("load", "读档"),
    EXIT("exit", "退出");

    private final String filePrefix;
    private final String displayName;

    GameFlowPhase(final String filePrefix, final String displayName) {
        this.filePrefix = filePrefix;
        this.displayName = displayName;
    }

    public String filePrefix() {
        return filePrefix;
    }

    public String displayName() {
        return displayName;
    }

}
