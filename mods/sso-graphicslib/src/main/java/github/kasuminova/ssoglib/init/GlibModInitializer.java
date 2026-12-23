package github.kasuminova.ssoglib.init;

import github.kasuminova.ssoptimizer.api.mod.SsoModContext;
import github.kasuminova.ssoptimizer.api.mod.SsoModInitializer;
import org.apache.log4j.Logger;

public final class GlibModInitializer implements SsoModInitializer {
    private static final Logger LOGGER = Logger.getLogger(GlibModInitializer.class);

    private static volatile boolean renderThreadEnabled;
    private static volatile String graphicsLibVersion = "";

    @Override
    public void onBootstrap(SsoModContext context) {
        renderThreadEnabled = context.isRenderThreadEnabled();
        graphicsLibVersion = context.enabledGameMods().getOrDefault("shaderLib", "unknown");
        LOGGER.info("[SSO-GraphicsLib] 已激活专项加速模块 v" + context.self().version()
                + "（目标 shaderLib=" + graphicsLibVersion
                + ", sso=" + context.ssoVersion()
                + ", renderThread=" + renderThreadEnabled + "）");
    }

    public static boolean isRenderThreadEnabled() {
        return renderThreadEnabled;
    }

    public static String graphicsLibVersion() {
        return graphicsLibVersion;
    }
}
