package github.kasuminova.ssoptimizer.common.runtime;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;

/**
 * 渲染线程分离模式的全局开关，状态由 {@link SsoConfigSchema#RENDER_THREAD_SEPARATION} 决定。
 * 默认启用；在配置文件中关闭时停用相关字节码改写与桥接。
 */
public final class RenderThreadMode {
    /** 加载期的阻塞式 GL 调用不参与稳态回读熔断。 */
    private static volatile boolean loadingFinished;

    private RenderThreadMode() {
    }

    private static final String STANDALONE_STAGE_PROPERTY = "ssoptimizer.standalone.stage";
    private static final String LAUNCHER_STAGE = "launcher";

    public static boolean isEnabled() {
        if (LAUNCHER_STAGE.equals(System.getProperty(STANDALONE_STAGE_PROPERTY))) {
            return false;
        }
        return SsoConfig.getBoolean(SsoConfigSchema.RENDER_THREAD_SEPARATION);
    }

    public static void markLoadingFinished() {
        loadingFinished = true;
    }

    public static boolean isLoadingFinished() {
        return loadingFinished;
    }

    public static void resetLoadingFinishedForTesting() {
        loadingFinished = false;
    }
}
