package github.kasuminova.ssoptimizer.common.diagnostics.crash;

public enum CrashScenario {

    FATAL_STARTUP("fatal-startup", "启动加载阶段崩溃", false),
    FATAL_TITLE_SCREEN("fatal-title", "主菜单崩溃", false),
    FATAL_UNRECOVERABLE("fatal", "不可恢复崩溃", false),
    CAMPAIGN("campaign", "生涯模式崩溃", true),
    CAMPAIGN_COMBAT("campaign-combat", "生涯战斗场景崩溃", true),
    CAMPAIGN_COMBAT_ABORT_FAILED("campaign-combat-abort-failed", "强制中止战斗返回生涯失败", true),
    MISSION_COMBAT("mission-combat", "战役战斗场景崩溃", true),
    SAVE_FAILURE("save-failure", "存档失败", true),
    LOAD_FAILURE("load-failure", "读档失败", true);

    private final String  fileTag;
    private final String  displayName;
    private final boolean recoverable;

    CrashScenario(final String fileTag, final String displayName, final boolean recoverable) {
        this.fileTag = fileTag;
        this.displayName = displayName;
        this.recoverable = recoverable;
    }

    public String fileTag() {
        return fileTag;
    }

    public String displayName() {
        return displayName;
    }

    public boolean recoverable() {
        return recoverable;
    }

}
