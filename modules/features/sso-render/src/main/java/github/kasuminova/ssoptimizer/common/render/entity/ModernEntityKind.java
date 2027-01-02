package github.kasuminova.ssoptimizer.common.render.entity;

/**
 * 战斗图层渲染条目的调度分类。
 */
public enum ModernEntityKind {
    /**
     * 空实现或已确认本帧不可见，直接跳过不占输出槽位。
     */
    SKIP,
    /**
     * 重量级现代并行实体（如舰船），独占一个逻辑输出槽位与并行任务。
     */
    PARALLEL_HEAVY,
    /**
     * 轻量级现代并行实体（如弹丸、导弹、小行星），相邻同类可合并进同一微块槽位。
     */
    PARALLEL_LIGHT,
    /**
     * 无跨实体副作用的串行实体，在主线程捕获得到复合命令段并与并行任务重叠。
     */
    SAFE_SERIAL,
    /**
     * 不可信第三方插件或跨层系统渲染器，作为强屏障单独在主线程原位执行。
     */
    STRONG_BARRIER
}
