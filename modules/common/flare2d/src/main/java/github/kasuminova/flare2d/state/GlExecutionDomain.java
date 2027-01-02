package github.kasuminova.flare2d.state;

import github.kasuminova.flare2d.ExperimentalFlareApi;

/**
 * OpenGL 渲染线程当前所处的执行域。
 */
@ExperimentalFlareApi
public enum GlExecutionDomain {
    /**
     * 固定管线或外部兼容代码直接驱动的 OpenGL 状态域。
     */
    LEGACY,
    /**
     * 由 Flare2D 现代管线管理的着色器与 VAO 状态域。
     */
    MODERN
}
