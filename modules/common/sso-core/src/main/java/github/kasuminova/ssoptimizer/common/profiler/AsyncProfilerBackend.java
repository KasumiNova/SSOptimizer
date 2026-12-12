package github.kasuminova.ssoptimizer.common.profiler;

import one.profiler.AsyncProfiler;
import one.profiler.Counter;
import org.apache.log4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 基于 {@link AsyncProfiler} 内嵌原生库的性能采样后端实现。
 * 线程模型：不自带互斥锁，由 {@link ProfilerRecorder} 串行调用。
 */
public final class AsyncProfilerBackend implements ProfilerBackend {
    private static final Logger LOGGER = Logger.getLogger(AsyncProfilerBackend.class);

    @Override
    public Availability availability() {
        final AsyncProfilerLoader.LoadResult loadResult = AsyncProfilerLoader.load();
        if (loadResult.available()) {
            final String version = loadResult.version();
            final String label = version != null && !version.isBlank()
                    ? "Async Profiler " + version
                    : "Async Profiler";
            return Availability.available(label);
        }
        return Availability.unavailable(loadResult.unavailableReason());
    }

    @Override
    public void start(final ProfileEvent event,
                      final int intervalMs,
                      final ProfileFormat format,
                      final Path primaryFile) throws IOException {
        Objects.requireNonNull(event, "event");
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(primaryFile, "primaryFile");

        final AsyncProfiler profiler = requireProfiler();
        final Path normalizedPrimary = primaryFile.toAbsolutePath().normalize();
        final Path parent = normalizedPrimary.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        final String command = buildStartCommand(event, intervalMs, format, normalizedPrimary);
        profiler.execute(command);
    }

    @Override
    public List<Path> stop(final ProfileFormat format,
                           final Path primaryFile,
                           final Path secondaryFile) throws IOException {
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(primaryFile, "primaryFile");

        final AsyncProfiler profiler = requireProfiler();
        final Path normalizedPrimary = primaryFile.toAbsolutePath().normalize();
        final Path primaryParent = normalizedPrimary.getParent();
        if (primaryParent != null) {
            Files.createDirectories(primaryParent);
        }

        final List<Path> exported = new ArrayList<>(2);
        IOException collapsedFailure = null;
        Path normalizedSecondary = null;
        if (format == ProfileFormat.JFR_COLLAPSED && secondaryFile != null) {
            normalizedSecondary = secondaryFile.toAbsolutePath().normalize();
            try {
                final Path secondaryParent = normalizedSecondary.getParent();
                if (secondaryParent != null) {
                    Files.createDirectories(secondaryParent);
                }
                final String collapsed = profiler.dumpCollapsed(Counter.SAMPLES);
                Files.writeString(normalizedSecondary, collapsed, StandardCharsets.UTF_8);
            } catch (final IOException | RuntimeException e) {
                LOGGER.warn("[SSO-Profiler] 导出折叠栈文本失败，将继续停止并刷新主 JFR 文件: " + normalizedSecondary, e);
                collapsedFailure = e instanceof IOException io ? io : new IOException("导出折叠栈文本失败: " + e.getMessage(), e);
                normalizedSecondary = null;
            }
        }

        final String stopCommand = buildStopCommand(format, normalizedPrimary);
        profiler.execute(stopCommand);
        exported.add(normalizedPrimary);
        if (normalizedSecondary != null) {
            exported.add(normalizedSecondary);
        }

        if (collapsedFailure != null) {
            final String reason = collapsedFailure.getMessage() != null && !collapsedFailure.getMessage().isBlank()
                    ? collapsedFailure.getMessage()
                    : collapsedFailure.getClass().getSimpleName();
            throw new IOException("导出折叠栈文本失败: " + reason
                    + "（主 JFR 文件已保存: " + normalizedPrimary.getFileName() + "）", collapsedFailure);
        }
        return List.copyOf(exported);
    }

    /**
     * 构造 async-profiler 启动命令。
     * 注意：async-profiler 命令参数使用英文逗号分隔，因此输出路径中不能包含英文逗号或换行符。
     */
    static String buildStartCommand(final ProfileEvent event,
                                    final int intervalMs,
                                    final ProfileFormat format,
                                    final Path primaryFile) {
        Objects.requireNonNull(event, "event");
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(primaryFile, "primaryFile");
        if (intervalMs <= 0) {
            throw new IllegalArgumentException("采样间隔必须大于 0 ms，实际: " + intervalMs);
        }

        final String safePath = validateCommandPath(primaryFile);
        final StringBuilder command = new StringBuilder(96);
        command.append("start,event=").append(event.configValue())
                .append(",interval=").append(intervalMs).append("ms,threads");
        if (format == ProfileFormat.JFR || format == ProfileFormat.JFR_COLLAPSED) {
            command.append(",jfr,file=").append(safePath);
        }
        return command.toString();
    }

    /**
     * 构造 async-profiler 停止与导出命令。
     * 注意：async-profiler 命令参数使用英文逗号分隔，因此输出路径中不能包含英文逗号或换行符。
     */
    static String buildStopCommand(final ProfileFormat format, final Path primaryFile) {
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(primaryFile, "primaryFile");

        final String safePath = validateCommandPath(primaryFile);
        return switch (format) {
            case JFR, JFR_COLLAPSED -> "stop,file=" + safePath;
            case HTML -> "stop,flamegraph,file=" + safePath;
        };
    }

    static String validateCommandPath(final Path path) {
        final String normalized = path.toAbsolutePath().normalize().toString();
        if (normalized.indexOf(',') >= 0 || normalized.indexOf('\n') >= 0 || normalized.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("性能分析输出路径包含 async-profiler 命令保留字符（逗号或换行符）: " + normalized);
        }
        return normalized;
    }

    private static AsyncProfiler requireProfiler() {
        final AsyncProfilerLoader.LoadResult loadResult = AsyncProfilerLoader.load();
        if (!loadResult.available() || loadResult.profiler() == null) {
            throw new IllegalStateException(loadResult.unavailableReason());
        }
        return loadResult.profiler();
    }
}
