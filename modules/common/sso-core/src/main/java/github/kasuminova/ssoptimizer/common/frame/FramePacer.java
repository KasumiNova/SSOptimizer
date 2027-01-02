package github.kasuminova.ssoptimizer.common.frame;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import github.kasuminova.ssoptimizer.common.profiler.SsoJfrEvents;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridge;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridges;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

public final class FramePacer {

    private static final Logger  LOGGER     = Logger.getLogger(FramePacer.class);
    private static final boolean ENABLED    = Boolean.parseBoolean(System.getProperty("ssoptimizer.framePacer.enabled", "true"));
    private static final boolean IS_WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    private static final FramePacerState STATE = new FramePacerState();

    private static final FrameSleepPacer HIGH_RES_SLEEP_PACER = FrameSleepPacer.forPlatform(IS_WINDOWS, true);
    private static final FrameSleepPacer FALLBACK_SLEEP_PACER = FrameSleepPacer.forPlatform(IS_WINDOWS, false);

    private static volatile @Nullable Consumer<Boolean> hardwareVsyncActiveListener;
    private static FramePacerState.@Nullable Config     activeFrameConfig;

    private static boolean skipVanillaSleepThisFrame;
    private static boolean lastHardwareVsyncActive;
    private static long    logicSleepIdleNanos;
    private static boolean fallbackLogged;

    private FramePacer() {
    }

    public static void configureHardwareVsyncActiveListener(final @Nullable Consumer<Boolean> listener) {
        hardwareVsyncActiveListener = listener;
        notifyHardwareVsyncActive(lastHardwareVsyncActive);
    }

    public static void beginFrame() {
        skipVanillaSleepThisFrame = false;
        activeFrameConfig = null;
    }

    public static void reset() {
        STATE.reset();
        HIGH_RES_SLEEP_PACER.reset();
        FALLBACK_SLEEP_PACER.reset();
        activeFrameConfig = null;
        skipVanillaSleepThisFrame = false;
        updateHardwareVsyncActive(false);
    }

    public static void beforePresent(final boolean launcherMode) {
        skipVanillaSleepThisFrame = false;
        activeFrameConfig = null;
        if (!ENABLED || launcherMode) {
            updateHardwareVsyncActive(false);
            return;
        }
        final FramePacerState.Config config = readRuntimeConfig();
        if (config == null) {
            STATE.reset();
            updateHardwareVsyncActive(false);
            return;
        }
        activeFrameConfig = config;

        final long nowNs = System.nanoTime();
        final FramePacerState.Decision decision = STATE.beforePresent(nowNs, config);
        skipVanillaSleepThisFrame = decision.skipVanillaSleep();
        updateHardwareVsyncActive(decision.mode() == FramePacerState.Mode.HARDWARE_VSYNC);

        final long submitNs;
        if (decision.shouldWait() && decision.waitUntilNs() - nowNs > 0L) {
            final long waitedNs = waitUntilDeadline(nowNs, decision.waitUntilNs());
            logicSleepIdleNanos += waitedNs;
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
        if (nowFallback) {
            updateHardwareVsyncActive(false);
        }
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

    public static void recordVanillaSleepNanos(final long elapsedNanos) {
        if (elapsedNanos > 0L) {
            logicSleepIdleNanos += elapsedNanos;
        }
    }

    public static long logicSleepIdleNanos() {
        return logicSleepIdleNanos;
    }

    private static void updateHardwareVsyncActive(final boolean active) {
        if (lastHardwareVsyncActive != active) {
            lastHardwareVsyncActive = active;
            notifyHardwareVsyncActive(active);
        }
    }

    private static void notifyHardwareVsyncActive(final boolean active) {
        final Consumer<Boolean> listener = hardwareVsyncActiveListener;
        if (listener != null) {
            listener.accept(active);
        }
    }

    private static FramePacerState.@Nullable Config readRuntimeConfig() {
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

}
