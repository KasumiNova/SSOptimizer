package github.kasuminova.ssoptimizer.common.profiler;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import org.apache.log4j.Logger;

import java.nio.file.Path;
import java.time.Clock;
import java.util.function.Supplier;

/**
 * SSOptimizer 内置性能分析器的全局入口。
 * 封装单例 {@link ProfilerRecorder}，按平台自动选择采样后端并绑定配置热更新监听与 JVM 退出钩子。
 */
public final class SsoProfiler {
    private static final Logger LOGGER = Logger.getLogger(SsoProfiler.class);
    private static final String PROFILES_DIR_NAME = "profiles";

    private static final ProfilerRecorder RECORDER = new ProfilerRecorder(
            selectDefaultBackend(),
            Clock.systemDefaultZone(),
            System::nanoTime,
            SsoProfiler::resolveOutputDirectory,
            () -> ProfilerSettings.fromConfig(SsoConfig.current())
    );

    static {
        SsoConfig.addChangeListener(cfg -> RECORDER.onConfigChanged(ProfilerSettings.fromConfig(cfg)));
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(SsoProfiler::onExitGame, "SSOptimizer-Profiler-Shutdown"));
        } catch (final IllegalStateException | SecurityException e) {
            LOGGER.warn("[SSO-Profiler] 注册 JVM 退出钩子失败", e);
        }
    }

    private SsoProfiler() {
    }

    public static void onAppDriverBegin() {
        RECORDER.onAppDriverBegin();
    }

    public static void onEnterState(final GameFlowPhase phase) {
        RECORDER.onEnterState(phase);
    }

    public static void onBeginSaveLoad(final GameFlowPhase phase) {
        RECORDER.onBeginSaveLoad(phase);
    }

    public static void onEndSaveLoad(final GameFlowPhase phase) {
        RECORDER.onEndSaveLoad(phase);
    }

    public static void onExitGame() {
        RECORDER.onExitGame();
    }

    public static ProfilerRecorder.ActionResult startManual() {
        return RECORDER.startManual();
    }

    public static ProfilerRecorder.ActionResult stopAndExport() {
        return RECORDER.stopAndExport();
    }

    public static ProfilerRecorder.Snapshot snapshot() {
        return RECORDER.snapshot();
    }

    public static Path resolveOutputDirectory() {
        final Path configFile = SsoConfig.configFile();
        final Path parent = configFile != null ? configFile.getParent() : null;
        final Path baseDir = parent != null ? parent : Path.of(".");
        return baseDir.resolve(PROFILES_DIR_NAME).toAbsolutePath().normalize();
    }

    private static ProfilerBackend selectDefaultBackend() {
        return selectBackend(
                System.getProperty("os.name", ""),
                System.getProperty("os.arch", ""),
                AsyncProfilerBackend::new,
                JfrProfilerBackend::new
        );
    }

    /**
     * 按运行平台自动选择性能分析后端：
     * Linux/macOS 优先使用 Async Profiler，不可用时回退至 JDK Flight Recorder；
     * Windows 及其他未提供 Async Profiler 原生库的平台直接使用 JDK Flight Recorder。
     */
    static ProfilerBackend selectBackend(final String osName,
                                         final String osArch,
                                         final Supplier<ProfilerBackend> asyncSupplier,
                                         final Supplier<ProfilerBackend> jfrSupplier) {
        if (AsyncProfilerLoader.detectPlatformTag(osName, osArch) != null) {
            final ProfilerBackend asyncBackend = asyncSupplier.get();
            final ProfilerBackend.Availability asyncAvailability = asyncBackend.availability();
            if (asyncAvailability.available()) {
                LOGGER.info("[SSO-Profiler] 自动选择采样后端: " + asyncAvailability.detail());
                return asyncBackend;
            }
            final ProfilerBackend jfrBackend = jfrSupplier.get();
            final ProfilerBackend.Availability jfrAvailability = jfrBackend.availability();
            if (jfrAvailability.available()) {
                LOGGER.warn("[SSO-Profiler] Async Profiler 不可用 (" + asyncAvailability.detail()
                        + ")，自动切换至 " + jfrAvailability.detail());
                return jfrBackend;
            }
            return asyncBackend;
        }

        final ProfilerBackend jfrBackend = jfrSupplier.get();
        final ProfilerBackend.Availability jfrAvailability = jfrBackend.availability();
        if (jfrAvailability.available()) {
            LOGGER.info("[SSO-Profiler] 当前平台 (" + osName + " / " + osArch
                    + ") 自动选择采样后端: " + jfrAvailability.detail());
        } else {
            LOGGER.warn("[SSO-Profiler] 当前平台 (" + osName + " / " + osArch
                    + ") 无可用采样后端: " + jfrAvailability.detail());
        }
        return jfrBackend;
    }
}
