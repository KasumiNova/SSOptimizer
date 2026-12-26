package github.kasuminova.ssoglib.init;

import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.ssoglib.render.GlibRuntimeBridge;
import github.kasuminova.ssoptimizer.api.concurrent.FrameRangeScheduler;
import github.kasuminova.ssoptimizer.api.geometry.PolygonTriangulator;
import github.kasuminova.ssoptimizer.api.mod.SsoModContext;
import github.kasuminova.ssoptimizer.api.mod.SsoModInitializer;
import github.kasuminova.ssoptimizer.api.render.RenderThreadExecutor;
import org.apache.log4j.Logger;

import java.nio.file.Path;

public final class GlibModInitializer implements SsoModInitializer {
    private static final Logger LOGGER = Logger.getLogger(GlibModInitializer.class);

    private static volatile boolean renderThreadEnabled;
    private static volatile String graphicsLibVersion = "";
    private static volatile Path configDir;
    private static volatile Path gameRootDir;

    @Override
    public void onBootstrap(SsoModContext context) {
        renderThreadEnabled = context.isRenderThreadEnabled();
        graphicsLibVersion = context.enabledGameMods().getOrDefault("shaderLib", "unknown");
        configDir = context.configDir();
        gameRootDir = context.gameRootDir();
        RenderThreadExecutor executor = context.findService(RenderThreadExecutor.class).orElse(null);
        GlibRuntimeBridge.setRenderThreadExecutor(executor);
        FrameRangeScheduler rangeScheduler = context.findService(FrameRangeScheduler.class).orElse(null);
        GlibRuntimeBridge.setFrameRangeScheduler(rangeScheduler);
        PolygonTriangulator triangulator = context.findService(PolygonTriangulator.class).orElse(null);
        GlibRuntimeBridge.setPolygonTriangulator(triangulator);
        FlareDevice flareDevice = renderThreadEnabled
                ? context.findService(FlareDevice.class).orElse(null)
                : null;
        GlibRuntimeBridge.setFlareDevice(flareDevice);
        FlareGlHost flareHost = renderThreadEnabled
                ? context.findService(FlareGlHost.class).orElse(null)
                : null;
        GlibRuntimeBridge.setFlareHost(flareHost);
        LOGGER.info("[SSO-GraphicsLib] 已激活专项加速模块 v" + context.self().version()
                + "（目标 shaderLib=" + graphicsLibVersion
                + ", sso=" + context.ssoVersion()
                + ", renderThread=" + renderThreadEnabled
                + ", directExecutor=" + (executor != null)
                + ", flareDevice=" + (flareDevice != null)
                + ", rangeWorkers=" + GlibRuntimeBridge.frameRangeScheduler().workerCount()
                + ", triangulator=" + (triangulator != null) + "）");
    }

    public static boolean isRenderThreadEnabled() {
        return renderThreadEnabled;
    }

    public static String graphicsLibVersion() {
        return graphicsLibVersion;
    }

    public static Path configDir() {
        return configDir;
    }

    public static Path gameRootDir() {
        return gameRootDir;
    }
}
