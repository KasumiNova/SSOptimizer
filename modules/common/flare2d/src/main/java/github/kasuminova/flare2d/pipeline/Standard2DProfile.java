package github.kasuminova.flare2d.pipeline;

import github.kasuminova.flare2d.ExperimentalFlareApi;

/**
 * 标记管线的标准 2D 固定语义类别，供 Flare2D 后端在 Tier 2A 兼容加速路径下
 * 直接使用非持久 VBO 与共享 EBO 回放同一份 {@code CommandSegment}。
 *
 * <p>自定义着色器管线应保持 {@link #NONE}，在非 Tier 1 环境下按需走 Tier 2B 兼容着色器路径。
 */
@ExperimentalFlareApi
public enum Standard2DProfile {
    /**
     * 非标准 2D 自定义着色器管线。
     */
    NONE,
    /**
     * 纯色 2D 几何（顶点位置 + 归一化 RGBA 颜色，不采样纹理）。
     */
    SOLID_COLOR,
    /**
     * 单纹理 2D 几何（顶点位置 + 纹理坐标 + 归一化 RGBA 颜色）。
     */
    TEXTURED_COLOR,
    /**
     * 单纹理 2D 几何且丢弃 {@code alpha == 0} 片元（用于模板轮廓写入）。
     */
    TEXTURED_COLOR_ALPHA_DISCARD
}
