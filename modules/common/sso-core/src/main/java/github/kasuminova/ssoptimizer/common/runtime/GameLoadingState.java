package github.kasuminova.ssoptimizer.common.runtime;

import org.apache.log4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 标记游戏资源加载与主菜单首帧就绪状态，并为需要在图鉴与首帧渲染完成后释放的启动期缓存提供一次性回调。
 */
public final class GameLoadingState {

    private static final Logger LOGGER     = Logger.getLogger(GameLoadingState.class);
    private static final Object READY_LOCK = new Object();

    private static final List<Runnable> TITLE_SCREEN_READY_HOOKS = new ArrayList<>();

    private static volatile boolean loadingFinished;
    private static volatile boolean awaitingFirstTitleFrame;
    private static volatile boolean titleScreenReady;

    private GameLoadingState() {
    }

    public static void markLoadingFinished() {
        loadingFinished = true;
    }

    public static boolean isLoadingFinished() {
        return loadingFinished;
    }

    public static void onEnterTitleScreen() {
        synchronized (READY_LOCK) {
            if (loadingFinished && !titleScreenReady) {
                awaitingFirstTitleFrame = true;
            }
        }
    }

    public static boolean isAwaitingFirstTitleFrame() {
        return awaitingFirstTitleFrame;
    }

    public static boolean isTitleScreenReady() {
        return titleScreenReady;
    }

    public static void addTitleScreenReadyHook(final Runnable hook) {
        Objects.requireNonNull(hook, "hook");
        final boolean runImmediately;
        synchronized (READY_LOCK) {
            if (titleScreenReady) {
                runImmediately = true;
            } else {
                if (!TITLE_SCREEN_READY_HOOKS.contains(hook)) {
                    TITLE_SCREEN_READY_HOOKS.add(hook);
                }
                runImmediately = false;
            }
        }
        if (runImmediately) {
            runHookSafely(hook);
        }
    }

    public static void markTitleScreenReady() {
        if (!loadingFinished || titleScreenReady) {
            return;
        }
        final List<Runnable> hooks;
        synchronized (READY_LOCK) {
            if (!loadingFinished || titleScreenReady) {
                return;
            }
            awaitingFirstTitleFrame = false;
            titleScreenReady = true;
            hooks = new ArrayList<>(TITLE_SCREEN_READY_HOOKS);
            TITLE_SCREEN_READY_HOOKS.clear();
        }
        for (final Runnable hook : hooks) {
            runHookSafely(hook);
        }
    }

    private static void runHookSafely(final Runnable hook) {
        try {
            hook.run();
        } catch (final RuntimeException e) {
            LOGGER.warn("[SSOptimizer] 主菜单首帧就绪回调执行失败", e);
        }
    }

    public static void resetLoadingFinishedForTesting() {
        synchronized (READY_LOCK) {
            loadingFinished = false;
            awaitingFirstTitleFrame = false;
            titleScreenReady = false;
            TITLE_SCREEN_READY_HOOKS.clear();
        }
    }

}
