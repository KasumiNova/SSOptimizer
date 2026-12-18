package github.kasuminova.ssoptimizer.util.window;

/**
 * 宿主 {@link WindowPlatformBridge} 的全局注册表。
 *
 * <p>位于系统类加载器共享的 {@code sso-util} 模块中，使宿主与功能模块共享同一注册实例。</p>
 */
public final class WindowPlatformBridges {
    private static volatile WindowPlatformBridge current;

    private WindowPlatformBridges() {
    }

    /**
     * 注册或清除当前宿主平台桥接实现。
     */
    public static void register(final WindowPlatformBridge bridge) {
        current = bridge;
    }

    /**
     * 返回已注册的平台桥接实现；未接入 SDL 宿主时返回 {@code null}。
     */
    public static WindowPlatformBridge currentOrNull() {
        return current;
    }
}
