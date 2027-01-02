package github.kasuminova.ssoptimizer.common.runtime;

import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;

/**
 * 跨模块字体目录查询、标签解析与实时预览接口，供设置面板枚举字体并实时预览未保存的草稿配置。
 * 由字体模块在启动阶段注册进 {@link github.kasuminova.ssoptimizer.bootstrap.ServiceRegistry}。
 */
public interface FontLibrary {

    /**
     * 枚举所有可用字体（含 fonts 目录与系统字体目录，展开 TTC 多字族与 Variable Font 命名实例）。
     *
     * @param  forceRefresh 为 {@code true} 时忽略缓存重新扫描磁盘目录
     * @return              不可变字体条目列表
     */
    List<FontChoice> listAvailableFonts(boolean forceRefresh);

    /**
     * 将配置项中保存的字体标识解析为面向界面的可读显示名。
     */
    String resolveDisplayLabel(@Nullable String fontId, String defaultLabel);

    /**
     * 根据字体标识查找已扫描或现场解析的 {@link FontChoice} 元数据，未命中返回 {@code null}。
     */
    @Nullable
    FontChoice resolveChoice(@Nullable String fontId);

    /**
     * 返回当前扫描的用户 fonts 目录列表，用于界面提示自定义字体放置路径。
     */
    List<Path> fontDirectories();

    /**
     * 仅在运行期热应用草稿字体配置用于设置页实时预览，不修改磁盘配置文件。
     * 需在游戏 UI 主线程调用。
     */
    void applyPreviewConfig(SsoConfigData draftConfig);

    /**
     * 退出实时预览，恢复为当前持久化的 {@link github.kasuminova.ssoptimizer.common.config.SsoConfig#current()}。
     * 需在游戏 UI 主线程调用。
     */
    void clearPreviewConfig();

}
