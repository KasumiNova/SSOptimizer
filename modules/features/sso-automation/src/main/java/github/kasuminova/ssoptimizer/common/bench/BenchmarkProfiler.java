package github.kasuminova.ssoptimizer.common.bench;

import github.kasuminova.ssoptimizer.common.profiler.AsyncProfilerLoader;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * async-profiler 采样器，复用 sso-core 统一原生库加载器并输出 JFR 与 collapsed 报告。
 */
public final class BenchmarkProfiler {

    private static final Logger LOGGER = Logger.getLogger(BenchmarkProfiler.class);

    private final Path jfrPath;
    private final Path collapsedPath;

    private AsyncProfilerLoader.@Nullable Capture capture;

    private BenchmarkProfiler(final Path jfrPath, final Path collapsedPath) {
        this.jfrPath = jfrPath;
        this.collapsedPath = collapsedPath;
    }

    /**
     * 通过共享加载器获取 Async Profiler 实例并创建基准采样器。
     *
     * @param  outputDir 输出目录
     * @return           可用时返回采样器实例；平台不支持或加载失败时返回 {@code null}（已记日志）
     */
    public static @Nullable BenchmarkProfiler create(final Path outputDir) {
        final AsyncProfilerLoader.LoadResult loadResult = AsyncProfilerLoader.load();
        if (!loadResult.available()) {
            LOGGER.warn("[SSO-Bench] async-profiler 不可用，已禁用基准采样: " + loadResult.unavailableReason());
            return null;
        }
        return new BenchmarkProfiler(
                outputDir.resolve("bench-profile.jfr"),
                outputDir.resolve("bench-profile.collapsed.txt")
        );
    }

    public boolean start(final String event) {
        try {
            final Path parent = jfrPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            capture = AsyncProfilerLoader.startBenchmark(event, jfrPath);
            LOGGER.info("[SSO-Bench] profiler started: event=" + event + " -> " + jfrPath.toAbsolutePath());
            return true;
        } catch (IOException | LinkageError | RuntimeException e) {
            LOGGER.warn("[SSO-Bench] failed to start profiler", e);
            return false;
        }
    }

    public void stopAndDump() {
        final var current = capture;
        if (current == null) {
            return;
        }
        capture = null;
        try {
            Files.writeString(collapsedPath, current.collapsed());
            LOGGER.info("[SSO-Bench] collapsed profile written: " + collapsedPath.toAbsolutePath());
        } catch (IOException | LinkageError | RuntimeException e) {
            LOGGER.warn("[SSO-Bench] failed to dump collapsed profile", e);
        }
        try {
            current.close();
            LOGGER.info("[SSO-Bench] jfr profile written: " + jfrPath.toAbsolutePath());
        } catch (LinkageError | RuntimeException e) {
            LOGGER.warn("[SSO-Bench] failed to stop profiler", e);
        }
    }

}
