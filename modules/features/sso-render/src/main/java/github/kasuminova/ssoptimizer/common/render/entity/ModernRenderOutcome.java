package github.kasuminova.ssoptimizer.common.render.entity;

/**
 * 现代并行实体单次编码的预期业务结果。
 */
public enum ModernRenderOutcome {
    /**
     * 已成功向目标 {@code CommandEncoder} 编码全部可见几何。
     */
    ENCODED,
    /**
     * 当前帧或当前图层无几何可绘制（例如被视口裁剪或透明度为 0）。
     */
    SKIPPED,
    /**
     * 遇到未驻留冷纹理、未重映射图集或当前未覆盖边界，需回退到主线程执行原版 {@code render}。
     */
    NEEDS_MAIN_FALLBACK
}
