package github.kasuminova.flare2d.pass;

import github.kasuminova.flare2d.ExperimentalFlareApi;

/**
 * 渲染通道退出时对目标附件内容的保留策略。
 */
@ExperimentalFlareApi
public enum StoreOp {
    /**
     * 保留本通道写入的结果供后续通道或采样使用。
     */
    STORE,
    /**
     * 本通道结束后不再需要该附件内容。
     */
    DONT_CARE
}
