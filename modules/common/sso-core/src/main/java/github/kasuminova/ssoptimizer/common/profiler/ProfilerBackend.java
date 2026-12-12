package github.kasuminova.ssoptimizer.common.profiler;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * 性能采样后端抽象，用于将状态机与底层 Async Profiler 原生调用解耦。
 * 调用方需在外部串行化 {@link #start} 与 {@link #stop} 生命周期调用。
 */
public interface ProfilerBackend {
    /**
     * 后端可用性探测结果：可用时 {@code detail} 为版本号，不可用时为原因说明。
     */
    record Availability(boolean available, String detail) {
        public static Availability available(final String version) {
            return new Availability(true, version);
        }

        public static Availability unavailable(final String reason) {
            return new Availability(false, reason);
        }
    }

    /**
     * 返回当前平台与原生库是否可用。该方法不抛出受检异常。
     */
    Availability availability();

    /**
     * 启动一次采样会话。
     *
     * @param event       采样事件类型
     * @param intervalMs  采样间隔（毫秒）
     * @param format      输出报告格式
     * @param primaryFile 主输出文件路径
     * @throws IOException 目录创建或原生命令执行失败时抛出
     */
    void start(ProfileEvent event, int intervalMs, ProfileFormat format, Path primaryFile) throws IOException;

    /**
     * 停止当前采样会话并导出报告文件。
     *
     * @param format        输出报告格式
     * @param primaryFile   主输出文件路径
     * @param secondaryFile 附加输出文件路径（仅 {@link ProfileFormat#JFR_COLLAPSED} 时非空）
     * @return 实际导出的文件路径列表
     * @throws IOException 文件写入或停止命令失败时抛出
     */
    List<Path> stop(ProfileFormat format, Path primaryFile, Path secondaryFile) throws IOException;
}
