package github.kasuminova.ssoptimizer.common.runtime;

import java.nio.file.Path;
import java.util.List;

/**
 * 跨模块只读字体目录与标签解析接口，供设置界面枚举 fonts 目录及操作系统字体。
 * <p>
 * 由字体模块在启动阶段注册进 {@link github.kasuminova.ssoptimizer.bootstrap.ServiceRegistry}；
 * 未注册表示当前环境未启用动态字体模块，调用方应优雅降级为仅显示当前配置值。
 * 所有方法线程安全，但首次扫描系统字体可能涉及磁盘 I/O，可在 UI 打开时按需调用并缓存结果。
 */
public interface FontLibrary {

    /**
     * 枚举所有可用字体（含 fonts 目录与系统字体目录），按 fonts 目录优先、名称有序排列。
     *
     * @param forceRefresh 为 {@code true} 时忽略缓存重新扫描磁盘目录
     * @return 不可变字体条目列表
     */
    List<FontChoice> listAvailableFonts(boolean forceRefresh);

    /**
     * 将配置项中保存的字体标识解析为面向界面的可读显示名。
     *
     * @param fontId       配置中的字体标识，可为 {@code null} 或 {@code default}
     * @param defaultLabel 当 {@code fontId} 表示默认字体时返回的展示文案
     * @return 适合按钮显示的简洁名称
     */
    String resolveDisplayLabel(String fontId, String defaultLabel);

    /**
     * 返回当前扫描的用户 fonts 目录列表，用于界面提示自定义字体放置路径。
     *
     * @return 不可变目录列表
     */
    List<Path> fontDirectories();
}
