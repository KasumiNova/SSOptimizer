package github.kasuminova.ssoptimizer.common.profiler;

import one.profiler.AsyncProfiler;
import org.apache.log4j.Logger;

import java.util.Locale;

/**
 * 进程级 Async Profiler 原生库统一加载入口，避免多处重复提取和加载共享库。
 * 线程安全：首次加载通过类锁串行化并缓存结果，后续调用无锁返回。
 */
public final class AsyncProfilerLoader {
    private static final Logger LOGGER = Logger.getLogger(AsyncProfilerLoader.class);

    private static volatile LoadResult cachedResult;

    private AsyncProfilerLoader() {
    }

    /**
     * Async Profiler 原生库加载结果。
     */
    public record LoadResult(boolean available,
                             AsyncProfiler profiler,
                             String version,
                             String unavailableReason) {
        static LoadResult available(final AsyncProfiler profiler, final String version) {
            return new LoadResult(true, profiler, version, null);
        }

        static LoadResult unavailable(final String reason) {
            return new LoadResult(false, null, null, reason);
        }
    }

    /**
     * 加载并返回当前进程的 Async Profiler 单例；不支持的平台或加载失败时返回不可用结果而不抛异常。
     */
    public static LoadResult load() {
        final LoadResult existing = cachedResult;
        if (existing != null) {
            return existing;
        }
        synchronized (AsyncProfilerLoader.class) {
            if (cachedResult != null) {
                return cachedResult;
            }
            cachedResult = loadInternal();
            return cachedResult;
        }
    }

    /**
     * 按操作系统与 CPU 架构判断内嵌原生库目录标签；不支持的平台返回 {@code null}。
     */
    public static String detectPlatformTag(final String osName, final String osArch) {
        final String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        final String arch = osArch == null ? "" : osArch.toLowerCase(Locale.ROOT);
        if (os.contains("linux")) {
            if (arch.contains("aarch64") || arch.contains("arm64")) {
                return "linux-arm64";
            }
            if (arch.contains("amd64") || arch.contains("x86_64") || arch.equals("x64")) {
                return "linux-x64";
            }
            return null;
        }
        if (os.contains("mac")) {
            return "macos";
        }
        return null;
    }

    private static LoadResult loadInternal() {
        final String osName = System.getProperty("os.name", "");
        final String osArch = System.getProperty("os.arch", "");
        final String platformTag = detectPlatformTag(osName, osArch);
        if (platformTag == null) {
            final String reason = "当前平台不支持内置性能分析 (" + osName + " / " + osArch + ")，仅支持 Linux x64/arm64 与 macOS";
            LOGGER.info("[SSO-Profiler] " + reason);
            return LoadResult.unavailable(reason);
        }

        try {
            final AsyncProfiler profiler = AsyncProfiler.getInstance();
            final String version = profiler.getVersion();
            LOGGER.info("[SSO-Profiler] Async Profiler 已加载: version=" + version + ", platform=" + platformTag);
            return LoadResult.available(profiler, version);
        } catch (final LinkageError | RuntimeException e) {
            final String detail = e.getMessage() != null && !e.getMessage().isBlank()
                    ? e.getMessage()
                    : e.getClass().getSimpleName();
            final String reason = "加载 Async Profiler 原生库失败: " + detail;
            LOGGER.warn("[SSO-Profiler] " + reason, e);
            return LoadResult.unavailable(reason);
        }
    }
}
