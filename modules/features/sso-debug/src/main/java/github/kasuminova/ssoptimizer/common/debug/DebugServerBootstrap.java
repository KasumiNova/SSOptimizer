package github.kasuminova.ssoptimizer.common.debug;

import org.apache.log4j.Logger;

import java.util.Objects;

public final class DebugServerBootstrap {

    public static final String HOTSWAP_TRANSFORM_PROPERTY = "ssoptimizer.dev.hotswapTransform";

    private static final Logger LOGGER = Logger.getLogger(DebugServerBootstrap.class);

    private static volatile DebugServer server;

    private static volatile ClassLoader hotswapTargetLoader;

    private static volatile BytecodeTransformPipeline hotswapTransformPipeline;

    private DebugServerBootstrap() {
    }

    public static void registerHotswapTransformPipeline(final BytecodeTransformPipeline pipeline) {
        registerHotswapTransformPipeline(DebugServerBootstrap.class.getClassLoader(), pipeline);
    }

    public static void registerHotswapTransformPipeline(final ClassLoader targetLoader,
                                                        final BytecodeTransformPipeline pipeline) {
        hotswapTargetLoader = Objects.requireNonNull(targetLoader, "targetLoader");
        hotswapTransformPipeline = Objects.requireNonNull(pipeline, "pipeline");
    }

    public static synchronized void installHotswapTransformIfEnabled() {
        if (!Boolean.getBoolean(HOTSWAP_TRANSFORM_PROPERTY)) {
            return;
        }
        final BytecodeTransformPipeline pipeline = hotswapTransformPipeline;
        final ClassLoader targetLoader = hotswapTargetLoader;
        if (pipeline == null || targetLoader == null) {
            LOGGER.warn("[SSOptimizer] 已启用 " + HOTSWAP_TRANSFORM_PROPERTY
                    + "，但尚未注册字节码变换回调，跳过挂载");
            return;
        }
        if (!Boolean.getBoolean("jdk.attach.allowAttachSelf")) {
            LOGGER.warn("[SSOptimizer] 已启用 " + HOTSWAP_TRANSFORM_PROPERTY
                    + "，但缺少启动参数 -Djdk.attach.allowAttachSelf=true，无法挂载 HotSwap 重定义类变换器");
            return;
        }
        try {
            final DebugConfig config = DebugConfig.fromSystemProperties();
            HotswapSupport.installRedefineTransformer(targetLoader, pipeline, config.outputDir());
        } catch (final RuntimeException e) {
            LOGGER.warn("[SSOptimizer] 挂载 HotSwap 重定义类变换器失败，继续启动", e);
        }
    }

    public static synchronized DebugServer startIfEnabled() {
        installHotswapTransformIfEnabled();
        if (server != null) {
            return server;
        }
        final DebugConfig config = DebugConfig.fromSystemProperties();
        if (!config.enabled()) {
            return null;
        }
        final DebugRpcRouter router = DebugRpcRouter.createDefault();
        final ScriptRegistry scripts = new ScriptRegistry(config.outputDir());
        scripts.registerRpc(router);
        final DebugServer instance = new DebugServer(config, router);
        instance.start();
        server = instance;
        LOGGER.info("[SSOptimizer] Debug mode enabled");
        return instance;
    }

}
