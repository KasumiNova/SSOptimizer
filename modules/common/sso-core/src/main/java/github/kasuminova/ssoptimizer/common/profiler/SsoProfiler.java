package github.kasuminova.ssoptimizer.common.profiler;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import org.apache.log4j.Logger;

import java.nio.file.Path;
import java.time.Clock;

/**
 * SSOptimizer 内置 JFR 性能分析器的全局入口，绑定配置热更新监听与 JVM 退出钩子。
 */
public final class SsoProfiler {

    private static final Logger LOGGER = Logger.getLogger(SsoProfiler.class);

    private static final String PROFILES_DIR_NAME = "profiles";

    private static final ProfilerRecorder RECORDER = new ProfilerRecorder(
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

    public static boolean isAwaitingTitleScreenReady() {
        return RECORDER.isAwaitingTitleScreenReady();
    }

    public static void onTitleScreenFirstFrameRendered() {
        RECORDER.onTitleScreenFirstFrameRendered();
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

    public static ProfilerRecorder.ActionResult startManual(final ProfilerSettings settings) {
        return RECORDER.startManual(settings);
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

}
