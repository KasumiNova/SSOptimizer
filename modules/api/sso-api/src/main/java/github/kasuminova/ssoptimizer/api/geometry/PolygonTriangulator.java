package github.kasuminova.ssoptimizer.api.geometry;

import org.jspecify.annotations.Nullable;

/**
 * 二维简单多边形三角剖分服务，供核心模块与 SSOMod 共同复用。
 */
@FunctionalInterface
public interface PolygonTriangulator {

    /**
     * 对交错排列的二维顶点序列 {@code [x0, y0, x1, y1, ...]} 进行三角剖分，返回三角形顶点坐标数组。
     * 有效顶点数不足 3 时返回空数组；遇到自交轮廓、退化零面积或无法完成剖分时返回 {@code null}。
     *
     * @param  xy          交错排列的顶点坐标数组，长度至少为 {@code vertexCount * 2}
     * @param  vertexCount 顶点数量
     * @return             三角形顶点坐标数组（长度为 {@code triCount * 6}），或无法剖分时返回 {@code null}
     */
    float @Nullable [] triangulate(float[] xy, int vertexCount);

}
