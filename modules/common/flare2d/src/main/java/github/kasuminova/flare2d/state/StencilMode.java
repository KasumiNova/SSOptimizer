package github.kasuminova.flare2d.state;

import github.kasuminova.flare2d.ExperimentalFlareApi;

/**
 * 现代管线绘制期间对模板测试开关的要求。
 */
@ExperimentalFlareApi
public enum StencilMode {
    /**
     * 沿用兼容域当前的模板测试开关与模板参数。
     */
    INHERIT,
    /**
     * 强制开启模板测试并在切回兼容域时还原。
     */
    ENABLED,
    /**
     * 强制关闭模板测试并在切回兼容域时还原。
     */
    DISABLED
}
