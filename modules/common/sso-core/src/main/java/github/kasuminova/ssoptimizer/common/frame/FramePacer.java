package github.kasuminova.ssoptimizer.common.frame;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import github.kasuminova.ssoptimizer.common.profiler.SsoJfrEvents;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridge;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridges;
import org.apache.log4j.Logger;

import java.util.Locale;

public final class FramePacer {
    private static final Logger LOGGER = Logger.getLogger(FramePacer.class);
    private static final boolean ENABLED =
            Boolean.parseBoolean(System.getProperty("ssoptimizer.framePacer.enabled", "true"));
    private static final boolean IS_WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    // Windows 11 的 Thread.sleep(ms) 实测 P99 过冲约 2.0 ms、最大约 2.5 ms，留出 3.0 ms 余量转自旋。
    private static final long COARSE_SLEEP_MARGIN_NS = IS_WINDOWS ? 3_000_000L : 1_000_000L;
    private static final long MIN_COARSE_SLEEP_THRESHOLD_NS = COARSE_SLEEP_MARGIN_NS + 1_000_000L;

    private static final FramePacerState STATE = new FramePacerState();
    private static FramePacerState.Config activeFrameConfig;
    private static boolean skipVanillaSleepThisFrame;
    private static boolean fallbackLogged;

    private FramePacer() {
    }

    public static void beginFrame() {
        skipVanillaSleepThisFrame = false;
        activeFrameConfig = null;
    }

    public static void reset() {
        STATE.reset();
        activeFrameConfig = null;
        skipVanillaSleepThisFrame = false;
    }

    public static void beforePresent(final boolean launcherMode) {
        skipVanillaSleepThisFrame = false;
        activeFrameConfig = null;
        if (!ENABLED || launcherMode) {
            return;
        }
        final FramePacerState.Config config = readRuntimeConfig();
        if (config == null) {
            STATE.reset();
            return;
        }
        activeFrameConfig = config;

        final long nowNs = System.nanoTime();
        final FramePacerState.Decision decision = STATE.beforePresent(nowNs, config);
        skipVanillaSleepThisFrame = decision.skipVanillaSleep();
        final long submitNs;
        if (decision.shouldWait() && decision.waitUntilNs() - nowNs > 0L) {
            waitUntilDeadline(nowNs, decision.waitUntilNs());
            submitNs = System.nanoTime();
        } else {
            submitNs = nowNs;
        }
        STATE.onPresentSubmit(submitNs, config);
    }

    public static void afterPresent() {
        final FramePacerState.Config config = activeFrameConfig;
        if (!ENABLED || config == null) {
            return;
        }
        final boolean wasFallback = STATE.isHardwareVsyncFallback();
        STATE.afterPresent(System.nanoTime(), config);
        final boolean nowFallback = STATE.isHardwareVsyncFallback();
        if (nowFallback && !wasFallback && !fallbackLogged) {
            fallbackLogged = true;
            LOGGER.info(String.format(Locale.ROOT,
                    "[SSOptimizer] 检测到开启垂直同步后实际呈递未受 %.2f Hz VSync 限速，切换为 %.1f FPS 高精度软件限帧",
                    config.refreshRateHz(), config.targetFps()));
        } else if (!nowFallback && fallbackLogged) {
            fallbackLogged = false;
        }
    }

    public static boolean shouldSkipVanillaSleep() {
        return skipVanillaSleepThisFrame;
    }

    private static FramePacerState.Config readRuntimeConfig() {
        final SettingsAPI settings = Global.getSettings();
        if (settings == null) {
            return null;
        }
        final double targetFps = settings.getFloat("fps");
        final WindowPlatformBridge bridge = WindowPlatformBridges.currentOrNull();
        if (bridge != null) {
            return new FramePacerState.Config(
                    targetFps,
                    bridge.isVSyncEnabled(),
                    bridge.displayRefreshRateHz(),
                    bridge.isWindowMinimized(),
                    bridge.displayPresentationEpoch()
            );
        }
        return new FramePacerState.Config(
                targetFps,
                settings.getBoolean("vsync"),
                0.0,
                false,
                0
        );
    }

    private static void waitUntilDeadline(final long startNs, final long deadlineNs) {
        final long frameId = GameFrameTelemetry.currentFrameId();
        final SsoJfrEvents.SsoWorkEvent work = GameFrameTelemetry.beginWork("FRAME_LIMIT_SLEEP");
        try {
            long remainingNs;
            while ((remainingNs = deadlineNs - System.nanoTime()) > 0L) {
                if (remainingNs > MIN_COARSE_SLEEP_THRESHOLD_NS) {
                    final long sleepMs = (remainingNs - COARSE_SLEEP_MARGIN_NS) / 1_000_000L;
                    if (sleepMs > 0L) {
                        try {
                            Thread.sleep(sleepMs);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                } else {
                    Thread.onSpinWait();
                }
            }
        } finally {
            final long elapsedNs = Math.max(0L, System.nanoTime() - startNs);
            GameFrameTelemetry.recordWaitTotal(
                    "FRAME", frameId, Thread.currentThread().threadId(), "FRAME_LIMIT", elapsedNs);
            GameFrameTelemetry.endWork(work, GameFrameTelemetry.MISSING_ID);
        }
    }
}
