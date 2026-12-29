package github.kasuminova.ssoptimizer.common.frame;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import github.kasuminova.ssoptimizer.common.profiler.SsoJfrEvents;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridge;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridges;
import org.apache.log4j.Logger;

import java.util.Locale;
import java.util.concurrent.locks.LockSupport;

public final class FramePacer {
    private static final Logger LOGGER = Logger.getLogger(FramePacer.class);
    private static final boolean ENABLED =
            Boolean.parseBoolean(System.getProperty("ssoptimizer.framePacer.enabled", "true"));
    private static final boolean IS_WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    private static final FramePacerState STATE = new FramePacerState();
    private static final FrameSleepPacer HIGH_RES_SLEEP_PACER = FrameSleepPacer.forPlatform(IS_WINDOWS, true);
    private static final FrameSleepPacer FALLBACK_SLEEP_PACER = FrameSleepPacer.forPlatform(IS_WINDOWS, false);

    private static FramePacerState.Config activeFrameConfig;
    private static boolean skipVanillaSleepThisFrame;
    private static boolean lastFrameSoftwarePaced;
    private static boolean lastVanillaVsyncSetting;
    private static long lastWaitNs;
    private static boolean fallbackLogged;

    private FramePacer() {
    }

    public static void beginFrame() {
        skipVanillaSleepThisFrame = false;
        activeFrameConfig = null;
        lastFrameSoftwarePaced = false;
        lastVanillaVsyncSetting = false;
        lastWaitNs = 0L;
    }

    public static void reset() {
        STATE.reset();
        HIGH_RES_SLEEP_PACER.reset();
        FALLBACK_SLEEP_PACER.reset();
        activeFrameConfig = null;
        skipVanillaSleepThisFrame = false;
        lastFrameSoftwarePaced = false;
        lastVanillaVsyncSetting = false;
        lastWaitNs = 0L;
    }

    public static void beforePresent(final boolean launcherMode) {
        skipVanillaSleepThisFrame = false;
        activeFrameConfig = null;
        lastFrameSoftwarePaced = false;
        lastVanillaVsyncSetting = false;
        lastWaitNs = 0L;
        if (!ENABLED || launcherMode) {
            return;
        }
        final RuntimeSnapshot snapshot = readRuntimeConfig();
        if (snapshot == null) {
            STATE.reset();
            return;
        }
        final FramePacerState.Config config = snapshot.config();
        activeFrameConfig = config;
        lastVanillaVsyncSetting = snapshot.vanillaVsyncSetting();

        final long nowNs = System.nanoTime();
        final FramePacerState.Decision decision = STATE.beforePresent(nowNs, config);
        skipVanillaSleepThisFrame = decision.skipVanillaSleep();
        lastFrameSoftwarePaced = decision.mode() == FramePacerState.Mode.SOFTWARE_PACER;

        final long submitNs;
        if (decision.shouldWait() && decision.waitUntilNs() - nowNs > 0L) {
            final long waitedNs = waitUntilDeadline(nowNs, decision.waitUntilNs());
            lastWaitNs = waitedNs;
            submitNs = nowNs + waitedNs;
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

    public static float adjustBaseGameStateIdleSeconds(final float vanillaIdleSeconds) {
        return resolveBaseGameStateIdleSeconds(
                lastFrameSoftwarePaced, lastVanillaVsyncSetting, lastWaitNs, vanillaIdleSeconds);
    }

    static float resolveBaseGameStateIdleSeconds(final boolean softwarePaced,
                                                 final boolean vanillaVsyncEnabled,
                                                 final long waitedNs,
                                                 final float vanillaIdleSeconds) {
        if (!softwarePaced || vanillaVsyncEnabled) {
            return vanillaIdleSeconds;
        }
        return waitedNs > 0L ? (float) (waitedNs * 1.0e-9) : 0.0f;
    }

    private static RuntimeSnapshot readRuntimeConfig() {
        final SettingsAPI settings = Global.getSettings();
        if (settings == null) {
            return null;
        }
        final double targetFps = settings.getFloat("fps");
        final boolean vanillaVsync = settings.getBoolean("vsync");
        final WindowPlatformBridge bridge = WindowPlatformBridges.currentOrNull();
        if (bridge != null) {
            return new RuntimeSnapshot(
                    new FramePacerState.Config(
                            targetFps,
                            bridge.isVSyncEnabled(),
                            bridge.displayRefreshRateHz(),
                            bridge.isWindowMinimized(),
                            bridge.displayPresentationEpoch()
                    ),
                    vanillaVsync
            );
        }
        return new RuntimeSnapshot(
                new FramePacerState.Config(
                        targetFps,
                        vanillaVsync,
                        0.0,
                        false,
                        0
                ),
                vanillaVsync
        );
    }

    private static long waitUntilDeadline(final long startNs, final long deadlineNs) {
        final long frameId = GameFrameTelemetry.currentFrameId();
        final SsoJfrEvents.SsoWorkEvent work = GameFrameTelemetry.beginWork("FRAME_LIMIT_SLEEP");
        long elapsedNs = 0L;
        try {
            if (sleepUntilSpinWindow(deadlineNs)) {
                spinUntilDeadline(deadlineNs);
            }
        } finally {
            elapsedNs = Math.max(0L, System.nanoTime() - startNs);
            GameFrameTelemetry.recordWaitTotal(
                    "FRAME", frameId, Thread.currentThread().threadId(), "FRAME_LIMIT", elapsedNs);
            GameFrameTelemetry.endWork(work, GameFrameTelemetry.MISSING_ID);
        }
        return elapsedNs;
    }

    private static boolean sleepUntilSpinWindow(final long deadlineNs) {
        final WindowPlatformBridge bridge = WindowPlatformBridges.currentOrNull();
        while (true) {
            if (Thread.currentThread().isInterrupted()) {
                return false;
            }
            final long nowNs = System.nanoTime();
            final long remainingNs = deadlineNs - nowNs;
            if (remainingNs <= 0L) {
                return false;
            }
            if (bridge != null) {
                final long highResSleepNs = HIGH_RES_SLEEP_PACER.nextSleepNanos(remainingNs);
                if (highResSleepNs <= 0L) {
                    return true;
                }
                if (bridge.sleepNanos(highResSleepNs)) {
                    final long actualNs = Math.max(0L, System.nanoTime() - nowNs);
                    HIGH_RES_SLEEP_PACER.recordSleepSample(highResSleepNs, actualNs);
                    continue;
                }
            }
            final long fallbackSleepNs = FALLBACK_SLEEP_PACER.nextSleepNanos(remainingNs);
            if (fallbackSleepNs <= 0L) {
                return true;
            }
            LockSupport.parkNanos(fallbackSleepNs);
            final long actualNs = Math.max(0L, System.nanoTime() - nowNs);
            FALLBACK_SLEEP_PACER.recordSleepSample(fallbackSleepNs, actualNs);
        }
    }

    // 拆分为独立方法，避免自旋循环的无 Safepoint 采样与入口遥测调用混淆。
    private static void spinUntilDeadline(final long deadlineNs) {
        while (deadlineNs - System.nanoTime() > 0L) {
            Thread.onSpinWait();
        }
    }

    private record RuntimeSnapshot(FramePacerState.Config config, boolean vanillaVsyncSetting) {
    }
}
