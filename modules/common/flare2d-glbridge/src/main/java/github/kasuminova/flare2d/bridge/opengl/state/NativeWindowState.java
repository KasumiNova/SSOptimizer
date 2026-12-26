package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.bridge.opengl.runtime.GlBridgeNativeRuntime;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridge;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridges;
import org.apache.log4j.Logger;

import java.util.Locale;

/**
 * 在渲染线程查询当前窗口的操作系统级最小化状态。
 *
 * <p>宿主已注册 {@link WindowPlatformBridge} 时直接通过桥接接口查询；未注册宿主桥时，
 * 在 Windows 上使用 render 原生模块的 {@code IsIconic} / {@code GetClientRect} 探测。</p>
 */
public final class NativeWindowState {
    private static final Logger LOGGER = Logger.getLogger(NativeWindowState.class);
    private static final boolean IS_WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    private static volatile boolean nativeLoaded;
    private static volatile boolean nativeProbeBroken;

    private NativeWindowState() {
    }

    /**
     * 仅在持有当前 OpenGL 上下文的渲染线程调用。
     * 宿主桥可用时直接返回其最小化状态；未注册宿主桥且原生探测不可用时返回 {@code false}。
     */
    public static boolean isCurrentWindowMinimized() {
        final WindowPlatformBridge bridge = WindowPlatformBridges.currentOrNull();
        if (bridge != null) {
            return bridge.isWindowMinimized();
        }
        if (!IS_WINDOWS || nativeProbeBroken) {
            return false;
        }
        if (!nativeLoaded) {
            if (!GlBridgeNativeRuntime.isLoaded()) {
                return false;
            }
            nativeLoaded = true;
        }
        try {
            return nativeIsCurrentWindowMinimized();
        } catch (UnsatisfiedLinkError e) {
            nativeProbeBroken = true;
            LOGGER.error("[SSOptimizer] 原生窗口最小化状态探测符号链接失败，退回 LWJGL 可见性判断", e);
            return false;
        }
    }

    private static native boolean nativeIsCurrentWindowMinimized();
}
