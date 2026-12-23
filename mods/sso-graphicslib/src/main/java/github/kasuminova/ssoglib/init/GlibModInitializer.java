package github.kasuminova.ssoglib.init;

import github.kasuminova.ssoptimizer.api.mod.SsoModContext;
import github.kasuminova.ssoptimizer.api.mod.SsoModInitializer;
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

    public static Path configDir() {
        return configDir;
    }

    public static Path gameRootDir() {
        return gameRootDir;
    }
}
