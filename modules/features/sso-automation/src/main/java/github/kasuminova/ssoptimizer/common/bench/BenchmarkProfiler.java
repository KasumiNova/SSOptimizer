package github.kasuminova.ssoptimizer.common.bench;

import github.kasuminova.ssoptimizer.common.profiler.AsyncProfilerLoader;
import one.profiler.AsyncProfiler;
import one.profiler.Counter;
import org.apache.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** async-profiler 采样器，复用 sso-core 统一原生库加载器并输出 JFR 与 collapsed 报告。 */
public final class BenchmarkProfiler {
    private static final Logger LOGGER = Logger.getLogger(BenchmarkProfiler.class);

    private final AsyncProfiler profiler;
    private final Path jfrPath;
    private final Path collapsedPath;
    private boolean running;

    private BenchmarkProfiler(final AsyncProfiler profiler, final Path jfrPath, final Path collapsedPath) {
        this.profiler = profiler;
        this.jfrPath = jfrPath;
        this.collapsedPath = collapsedPath;
    }

    /**
     * 通过共享加载器获取 Async Profiler 实例并创建基准采样器。
     *
     * @param outputDir 输出目录
     * @return 可用时返回采样器实例；平台不支持或加载失败时返回 {@code null}（已记日志）
     */
    public static BenchmarkProfiler create(final Path outputDir) {
        final AsyncProfilerLoader.LoadResult loadResult = AsyncProfilerLoader.load();
        if (!loadResult.available() || loadResult.profiler() == null) {
            LOGGER.warn("[SSO-Bench] async-profiler 不可用，已禁用基准采样: " + loadResult.unavailableReason());
            return null;
        }
        return new BenchmarkProfiler(
                loadResult.profiler(),
                outputDir.resolve("bench-profile.jfr"),
                outputDir.resolve("bench-profile.collapsed.txt")
        );
    }

    public void start(final String event) {
        try {
            Files.createDirectories(jfrPath.getParent());
            profiler.execute("start,event=" + event + ",interval=2ms,jfr,file=" + jfrPath.toAbsolutePath());
            running = true;
            LOGGER.info("[SSO-Bench] profiler started: event=" + event + " -> " + jfrPath.toAbsolutePath());
        } catch (IOException | IllegalArgumentException | IllegalStateException e) {
            LOGGER.warn("[SSO-Bench] failed to start profiler", e);
        }
    }

    public void stopAndDump() {
        if (!running) {
            return;
        }
        running = false;
        try {
            Files.writeString(collapsedPath, profiler.dumpCollapsed(Counter.SAMPLES));
            LOGGER.info("[SSO-Bench] collapsed profile written: " + collapsedPath.toAbsolutePath());
        } catch (IOException | IllegalStateException e) {
            LOGGER.warn("[SSO-Bench] failed to dump collapsed profile", e);
        }
        try {
            profiler.stop();
            LOGGER.info("[SSO-Bench] jfr profile written: " + jfrPath.toAbsolutePath());
        } catch (IllegalStateException e) {
            LOGGER.warn("[SSO-Bench] failed to stop profiler", e);
        }
    }
}
