package github.kasuminova.flare2d.state;

import github.kasuminova.flare2d.ExperimentalFlareApi;

/**
 * 现代管线绘制期间对固定管线 Alpha Test 状态的要求。
 */
@ExperimentalFlareApi
public enum AlphaTestMode {
    /**
     * 沿用兼容域当前的 Alpha Test 开关与比较函数。
     */
    INHERIT,
    /**
     * 强制关闭 Alpha Test。
     */
    DISABLED,
    /**
     * 开启 Alpha Test 并使用 {@code GL_NOTEQUAL, 0.0f}。
     */
    NOT_EQUAL_ZERO
}
