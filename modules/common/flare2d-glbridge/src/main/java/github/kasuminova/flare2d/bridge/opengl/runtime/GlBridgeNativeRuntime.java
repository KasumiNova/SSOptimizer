package github.kasuminova.flare2d.bridge.opengl.runtime;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;

/**
 * 加载 {@code flare2d-glbridge} 原生同步与窗口状态库（{@code ssoptimizer_render}）并初始化渲染线程 glad 函数指针。
 * 由与 {@code NativeSyncOpsImpl}、{@code NativeWindowState} 相同的类加载器执行 {@link System#load(String)}，
 * 保证 JNI 符号解析与调用类处于同一类加载域。
 */
public final class GlBridgeNativeRuntime {

    private static final Logger LOGGER = Logger.getLogger(GlBridgeNativeRuntime.class);

    public static final int NATIVE_ABI_VERSION = 1;

    private static volatile @Nullable Boolean loadState;

    /**
     * 渲染线程 glad 状态：0 表示未探测，1 表示就绪，-1 表示不可用。
     */
    private static volatile int queueGlReadyState;

    private GlBridgeNativeRuntime() {
    }

    public static boolean isLoaded() {
        return ensureLoaded();
    }

    public static synchronized boolean ensureLoaded() {
        final Boolean cached = loadState;
        if (cached != null) {
            return cached;
        }
        final boolean result = attemptLoad();
        loadState = result;
        return result;
    }

    /**
     * 仅限持有真实 GL context 的渲染线程调用；初始化结果在进程内缓存。
     */
    public static boolean ensureQueueGlReady() {
        final int state = queueGlReadyState;
        if (state != 0) {
            return state > 0;
        }
        return initQueueGl();
    }

    private static synchronized boolean initQueueGl() {
        if (queueGlReadyState != 0) {
            return queueGlReadyState > 0;
        }
        final boolean ready;
        try {
            ready = ensureLoaded() && nativeInitGl();
        } catch (UnsatisfiedLinkError e) {
            queueGlReadyState = -1;
            LOGGER.error("[SSOptimizer] 渲染线程 native GL 初始化符号链接失败，回退 LWJGL/Java 录制路径", e);
            return false;
        }
        queueGlReadyState = ready ? 1 : -1;
        if (!ready) {
            LOGGER.warn("[SSOptimizer] 渲染线程 glad 初始化失败，native GL 同步通道不可用，回退 LWJGL/Java 录制路径");
        }
        return ready;
    }

    private static boolean attemptLoad() {
        try {
            final Path nativePath = GlBridgeRuntime.resolveNativeLibrary();
            if (nativePath == null) {
                LOGGER.warn("[SSOptimizer] Native module 'render' not found; using Java fallbacks.");
                return false;
            }
            System.load(nativePath.toString());
            final int actualVersion = nativeRenderAbiVersion();
            if (actualVersion != NATIVE_ABI_VERSION) {
                LOGGER.error("[SSOptimizer] Native module 'render' ABI mismatch: expected="
                        + NATIVE_ABI_VERSION + ", actual=" + actualVersion + "; module disabled.");
                return false;
            }
            LOGGER.debug("[SSOptimizer] Native library loaded: " + nativePath);
            return true;
        } catch (UnsatisfiedLinkError e) {
            LOGGER.error("[SSOptimizer] Failed to link native module 'render'", e);
            return false;
        } catch (Throwable t) {
            LOGGER.warn("[SSOptimizer] Failed to load native module 'render': " + t.getMessage());
            return false;
        }
    }

    private static native int nativeRenderAbiVersion();

    private static native boolean nativeInitGl();

}
