package github.kasuminova.ssoptimizer.common.profiler;

import one.profiler.AsyncProfiler;
import one.profiler.Counter;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 进程级 Async Profiler 原生库统一加载入口，避免多处重复提取和加载共享库。
 * 线程安全：首次加载通过类锁串行化并缓存结果，后续调用无锁返回。
 */
public final class AsyncProfilerLoader {

    private static final Logger LOGGER = Logger.getLogger(AsyncProfilerLoader.class);

    public static final @Nullable String PLATFORM = detectPlatformTag(System.getProperty("os.name"), System.getProperty("os.arch"));

    private static volatile @Nullable LoadResult cachedResult;

    private static @Nullable Capture active;

    private AsyncProfilerLoader() {
    }

    /**
     * Async Profiler 原生库加载结果。
     */
    public record LoadResult(
            boolean available,
            @Nullable AsyncProfiler profiler,
            @Nullable String version,
            @Nullable String unavailableReason
    ) {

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
     * 进程内仅允许持有本次录制凭据的一方导出或停止原生采集。
     */
    public static final class Capture implements AutoCloseable {

        private final String        owner;
        private final AsyncProfiler profiler;

        private Capture(final String owner, final AsyncProfiler profiler) {
            this.owner = owner;
            this.profiler = profiler;
        }

        public String collapsed() {
            synchronized (AsyncProfilerLoader.class) {
                if (active != this) {
                    throw new IllegalStateException("录制已结束");
                }
                return profiler.dumpCollapsed(Counter.SAMPLES);
            }
        }

        @Override
        public void close() {
            synchronized (AsyncProfilerLoader.class) {
                if (active == this) {
                    try {
                        profiler.stop();
                    } finally {
                        active = null;
                    }
                }
            }
        }

    }

    public static Capture startBenchmark(final String event, final Path output) throws IOException {
        if (!event.matches("[a-zA-Z0-9_-]+")) {
            throw new IllegalArgumentException("基准采集必须指定单一事件名");
        }
        return start("基准测试", "event=" + event + ",interval=2ms,jfr", output);
    }

    static Capture startGame(final ProfilerSettings settings, final Path output,
                             final Map<String, String> jfrSettings)
            throws IOException {
        final String options = settings.asyncOptions(PLATFORM);
        final Path parent = output.getParent();
        final Path jfc = parent != null
                ? Files.createTempFile(parent, ".sso-", ".jfc")
                : Files.createTempFile(".sso-", ".jfc");
        try {
            Files.writeString(jfc, toJfc(jfrSettings));
            return start("游戏内录制", options + ",cstack=vm,jfrsync=" + checkedPath(jfc), output);
        } finally {
            // JfrSync 在 execute 返回前已读取配置。清理失败不能丢失正在运行的采集句柄。
            try {
                Files.delete(jfc);
            } catch (final IOException | SecurityException e) {
                LOGGER.warn("[SSO-Profiler] 无法清理临时采集配置 " + jfc, e);
            }
        }
    }

    private static synchronized Capture start(final String owner, final String options, final Path output) throws IOException {
        if (active != null) {
            throw new IllegalStateException("async-profiler 正由" + active.owner + "使用");
        }
        final LoadResult loaded = load();
        final AsyncProfiler profiler = loaded.profiler();
        if (!loaded.available() || profiler == null) {
            throw new IllegalStateException(loaded.unavailableReason());
        }
        final String command = "start," + options + ",file=" + checkedPath(output);
        profiler.execute(command);
        active = new Capture(owner, profiler);
        return active;
    }

    private static String checkedPath(final Path path) {
        final String value = path.toAbsolutePath().normalize().toString();
        // AP 以逗号拆分指令，并在输出文件名中展开 %p、%t 和 %{ENV}。
        if (value.indexOf(',') >= 0 || value.indexOf('%') >= 0) {
            throw new IllegalArgumentException("async-profiler 的目录名不能包含逗号或百分号");
        }
        return value;
    }

    /**
     * 从 JDK 录制配置生成同一份 JFC。设置来自内部事件名与数值，不写入用户提供的路径或方法名。
     */
    static String toJfc(final Map<String, String> settings) {
        final StringBuilder xml = new StringBuilder("<configuration version=\"2.0\" label=\"SSOptimizer\">\n");
        String previous = null;
        for (final var entry : new TreeMap<>(settings).entrySet()) {
            final String key = entry.getKey();
            final int marker = key.indexOf('#');
            final String event = key.substring(0, marker);
            if (!event.equals(previous)) {
                if (previous != null) {
                    xml.append("</event>\n");
                }
                xml.append("<event name=\"").append(event).append("\">\n");
                previous = event;
            }
            xml.append("<setting name=\"").append(key.substring(marker + 1)).append("\">")
                    .append(entry.getValue()).append("</setting>\n");
        }
        return xml.append("</event>\n</configuration>\n").toString();
    }

    /**
     * 按操作系统与 CPU 架构判断内嵌原生库目录标签；不支持的平台返回 {@code null}。
     */
    public static @Nullable String detectPlatformTag(final @Nullable String osName, final @Nullable String osArch) {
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
        final String platformTag = PLATFORM;
        if (platformTag == null) {
            final String reason = "当前平台不支持内置 async-profiler (" + osName + " / " + osArch + ")，仅支持 Linux x64/arm64 与 macOS";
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
