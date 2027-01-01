package github.kasuminova.ssoptimizer.common.runtime;

/**
 * 原版游戏字体的语义角色分组，每组可独立配置有序首选/备选字体链、字号缩放与目标字重。
 */
public enum FontRole {
    GLOBAL_DEFAULT(
            "global",
            "全局默认",
            "所有未单独配置的角色都会继承此字体链；留空时使用内置默认字体。",
            false,
            100,
            false
    ),
    BODY_REGULAR(
            "bodyRegular",
            "正文常规",
            "常规界面文本、提示标签与属性列表（Insignia 12/15/16/17）。",
            true,
            100,
            false
    ),
    BODY_EMPHASIS(
            "bodyEmphasis",
            "正文大号与粗体",
            "图鉴正文（18pt 缩放）、长段说明、面板副标题与大号正文（Insignia 12 Bold / 21 / 25 / 42）。",
            true,
            95,
            false
    ),
    TITLE_REGULAR(
            "titleRegular",
            "标题与按钮常规",
            "导航标签、按钮、列表表头与小号标题（Orbitron 10/12/16/20/24）。",
            true,
            100,
            false
    ),
    TITLE_BOLD(
            "titleBold",
            "标题粗体",
            "大号粗体标题、弹窗主标题与强调数字（Orbitron 12/20/24 Bold）。",
            true,
            95,
            true
    ),
    COMBAT_FLOATING(
            "combatFloating",
            "战斗伤害飘字",
            "战斗中舰船护盾、装甲与船体伤害数字飘字（Orbitron 20 Bold）。",
            true,
            95,
            true
    ),
    TACTICAL_MONO(
            "tacticalMono",
            "战术小字与 HUD",
            "战场 HUD 数值、武器状态与战术等宽标注（Victor 10/12/14/16/21）。",
            true,
            95,
            false
    ),
    AUX_SMALL(
            "auxSmall",
            "原版辅助小字",
            "原版界面辅助小号字与紧凑标注（Arial 10/12B/16B、SmallFonts 8）。",
            true,
            100,
            false
    );

    private final String id;
    private final String displayName;
    private final String description;
    private final boolean concrete;
    private final int defaultScalePercent;
    private final boolean defaultBold;

    FontRole(final String id,
             final String displayName,
             final String description,
             final boolean concrete,
             final int defaultScalePercent,
             final boolean defaultBold) {
        this.id = id;
        this.displayName = displayName;
        this.description = description;
        this.concrete = concrete;
        this.defaultScalePercent = defaultScalePercent;
        this.defaultBold = defaultBold;
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public String description() {
        return description;
    }

    public boolean concrete() {
        return concrete;
    }

    public int defaultScalePercent() {
        return defaultScalePercent;
    }

    public boolean defaultBold() {
        return defaultBold;
    }
}
