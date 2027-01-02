package github.kasuminova.ssoptimizer.common.runtime;

import org.jspecify.annotations.Nullable;

/**
 * 查询 TTF 字体覆盖表与开关状态，使资源加载模块无需依赖字体模块。
 * <p>
 * 方法可由资源加载线程并发调用，实现须保证查询线程安全。
 * 未注册时表示无字体覆盖。
 */
public interface FontResourceOverride {

    /**
     * 将资源路径转换为覆盖表使用的规范化形式。
     *
     * @param  resourcePath 原始资源路径，可为 {@code null}
     * @return              规范化路径；{@code null} 输入返回空字符串
     */
    String normalize(@Nullable String resourcePath);

    /**
     * 查询 TTF 字体覆盖总开关。
     *
     * @return 启用时返回 {@code true}
     */
    boolean isEnabled();

    /**
     * 判定规范化路径是否属于覆盖表，不检查总开关。
     *
     * @param  normalizedPath 经 {@link #normalize(String)} 处理的资源路径
     * @return                属于覆盖表时返回 {@code true}；空白路径返回 {@code false}
     */
    boolean isOverriddenPath(@Nullable String normalizedPath);

}
