package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.queue.RenderQueue;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.UniformLookup;
import org.jspecify.annotations.Nullable;
import org.lwjgl.LWJGLException;
import org.lwjgl.opengl.ContextCapabilities;

/**
 * 桥接上下文能力查询；能力表在同一上下文生命周期内缓存。
 */
public final class GLContext {

    private static volatile @Nullable ContextCapabilities capabilities;

    private static volatile boolean capabilitiesFetched;

    private GLContext() {
    }

    public static void install(RenderQueue renderQueue) {
        BridgeSupport.install(renderQueue);
    }

    public static void uninstall() {
        BridgeSupport.uninstall();
        capabilities = null;
        capabilitiesFetched = false;
    }

    /**
     * 上下文重建后清空能力缓存；销毁期间保留旧缓存，避免无上下文时重新查询。
     */
    public static void invalidateCapabilities() {
        capabilities = null;
        capabilitiesFetched = false;
    }

    /**
     * 首次调用在渲染线程阻塞取回并缓存，后续读取缓存。
     */
    public static @Nullable ContextCapabilities getCapabilities() {
        if (!capabilitiesFetched) {
            synchronized (GLContext.class) {
                if (!capabilitiesFetched) {
                    capabilities = BridgeSupport.blockingGet(org.lwjgl.opengl.GLContext::getCapabilities);
                    capabilitiesFetched = true;
                }
            }
        }
        return capabilities;
    }

    /**
     * 返回当前上下文的身份令牌对象，可用于跨帧判断 OpenGL 上下文是否发生了重建。
     */
    public static @Nullable Object currentContextToken() {
        if (BridgeSupport.installedQueue() != null) {
            return getCapabilities();
        }
        return org.lwjgl.opengl.GLContext.getCapabilities();
    }

    @SuppressWarnings("NullAway") // LWJGL 2 允许传 null 解除当前上下文绑定，底层兼容层签名未标注 @Nullable。
    public static void useContext(@Nullable Object context) throws LWJGLException {
        BridgeSupport.blockingWaitLwjgl(() -> {
            UniformLookup.clear();
            org.lwjgl.opengl.GLContext.useContext(context);
        });
    }

    @SuppressWarnings("NullAway") // LWJGL 2 允许传 null 解除当前上下文绑定，底层兼容层签名未标注 @Nullable。
    public static void useContext(@Nullable Object context, boolean isSurfaceless)
            throws LWJGLException {
        BridgeSupport.blockingWaitLwjgl(() -> {
            UniformLookup.clear();
            org.lwjgl.opengl.GLContext.useContext(context, isSurfaceless);
        });
    }

    public static void loadOpenGLLibrary() throws LWJGLException {
        BridgeSupport.blockingWaitLwjgl(org.lwjgl.opengl.GLContext::loadOpenGLLibrary);
    }

    public static void unloadOpenGLLibrary() {
        BridgeSupport.blockingWait(() -> {
            UniformLookup.clear();
            org.lwjgl.opengl.GLContext.unloadOpenGLLibrary();
        });
    }

}
