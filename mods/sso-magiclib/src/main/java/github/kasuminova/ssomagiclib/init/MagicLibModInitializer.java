package github.kasuminova.ssomagiclib.init;

import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.ssomagiclib.render.MagicLibRuntimeBridge;
import github.kasuminova.ssoptimizer.api.concurrent.FrameRangeScheduler;
import github.kasuminova.ssoptimizer.api.mod.SsoModContext;
import github.kasuminova.ssoptimizer.api.mod.SsoModInitializer;
import github.kasuminova.ssoptimizer.api.render.RenderThreadExecutor;
import org.apache.log4j.Logger;

public final class MagicLibModInitializer implements SsoModInitializer {
    private static final Logger LOGGER = Logger.getLogger(MagicLibModInitializer.class);

    private static volatile boolean renderThreadEnabled;
    private static volatile String magicLibVersion = "";

    @Override
    public void onBootstrap(SsoModContext context) {
        renderThreadEnabled = context.isRenderThreadEnabled();
        magicLibVersion = context.enabledGameMods().getOrDefault("MagicLib", "unknown");

        RenderThreadExecutor executor = context.findService(RenderThreadExecutor.class).orElse(null);
        MagicLibRuntimeBridge.setRenderThreadExecutor(executor);

        FrameRangeScheduler rangeScheduler = context.findService(FrameRangeScheduler.class).orElse(null);
        MagicLibRuntimeBridge.setFrameRangeScheduler(rangeScheduler);

        FlareDevice flareDevice = renderThreadEnabled
                ? context.findService(FlareDevice.class).orElse(null)
                : null;
        MagicLibRuntimeBridge.setFlareDevice(flareDevice);
        FlareGlHost flareHost = renderThreadEnabled
                ? context.findService(FlareGlHost.class).orElse(null)
                : null;
        MagicLibRuntimeBridge.setFlareHost(flareHost);

        LOGGER.info("[SSO-MagicLib] 已激活专项加速模块 v" + context.self().version()
                + "（目标 MagicLib=" + magicLibVersion
                + ", sso=" + context.ssoVersion()
                + ", renderThread=" + renderThreadEnabled
                + ", directExecutor=" + (executor != null)
                + ", flareDevice=" + (flareDevice != null)
                + ", rangeWorkers=" + MagicLibRuntimeBridge.frameRangeScheduler().workerCount() + "）");
    }

    public static boolean isRenderThreadEnabled() {
        return renderThreadEnabled;
    }

    public static String magicLibVersion() {
        return magicLibVersion;
    }
}
