package github.kasuminova.ssoptimizer.util.window;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 宿主 {@link WindowPlatformBridge} 的全局注册表。
 *
 * <p>位于系统类加载器共享的 {@code sso-util} 模块中，使宿主与功能模块共享同一注册实例。</p>
 */
public final class WindowPlatformBridges {

    private static final System.Logger LOG = System.getLogger(WindowPlatformBridges.class.getName());

    private static final List<Runnable> WINDOW_DESTROYED_LISTENERS = new CopyOnWriteArrayList<>();

    private static volatile @Nullable WindowPlatformBridge current;

    private WindowPlatformBridges() {
    }

    /**
     * 注册或清除当前宿主平台桥接实现。
     */
    public static void register(final @Nullable WindowPlatformBridge bridge) {
        current = bridge;
    }

    /**
     * 返回已注册的平台桥接实现；未接入 SDL 宿主时返回 {@code null}。
     */
    public static @Nullable WindowPlatformBridge currentOrNull() {
        return current;
    }

    /**
     * 注册窗口与 OpenGL 上下文销毁监听，供不使用渲染线程分离的功能模块重置纹理缓存。
     */
    public static void registerWindowDestroyedListener(final @Nullable Runnable listener) {
        if (listener != null) {
            WINDOW_DESTROYED_LISTENERS.add(listener);
        }
    }

    /**
     * 通知所有已注册监听器：宿主已销毁当前窗口与主 OpenGL 上下文。
     */
    public static void notifyWindowDestroyed() {
        for (final Runnable listener : WINDOW_DESTROYED_LISTENERS) {
            try {
                listener.run();
            } catch (RuntimeException failure) {
                LOG.log(System.Logger.Level.WARNING, "窗口销毁监听器执行失败", failure);
            }
        }
    }

}
