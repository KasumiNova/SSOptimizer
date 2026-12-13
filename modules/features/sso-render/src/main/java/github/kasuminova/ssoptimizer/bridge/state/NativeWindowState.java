package github.kasuminova.ssoptimizer.bridge.state;

import github.kasuminova.ssoptimizer.common.runtime.NativeRuntime;
import org.apache.log4j.Logger;

import java.util.Locale;

/**
 * 借助 render 原生模块在渲染线程上实时探测当前 OpenGL 上下文关联窗口的操作系统级最小化状态。
 *
 * <p>在 Windows 上，{@code IsIconic} / {@code GetClientRect} 能先于 LWJGL2 消息泵反映窗口已被收缩为 0x0，
 * 避免渲染线程在收到 {@code WM_SIZE(SIZE_MINIMIZED)} 之前仍对最小化窗口调用 {@code SwapBuffers}。</p>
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
     * 非 Windows 平台或原生库不可用时返回 {@code false}，由调用方继续依赖 LWJGL 自身状态。
     */
    public static boolean isCurrentWindowMinimized() {
        if (!IS_WINDOWS || nativeProbeBroken) {
            return false;
        }
        if (!nativeLoaded) {
            if (!NativeRuntime.isLoaded()) {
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
