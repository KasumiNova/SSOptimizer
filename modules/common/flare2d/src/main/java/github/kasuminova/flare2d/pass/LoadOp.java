package github.kasuminova.flare2d.pass;

import github.kasuminova.flare2d.ExperimentalFlareApi;

/**
 * 渲染通道进入时对目标附件内容的加载策略。
 */
@ExperimentalFlareApi
public enum LoadOp {
    /**
     * 保留目标附件原有内容，不执行清除。
     */
    LOAD,
    /**
     * 进入通道时按描述符指定的清除值清除一次。
     */
    CLEAR,
    /**
     * 不关心进入时的原有内容，也不主动执行清除。
     */
    DONT_CARE
}
