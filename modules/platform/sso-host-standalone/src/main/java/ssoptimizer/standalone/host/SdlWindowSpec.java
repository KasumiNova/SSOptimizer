package ssoptimizer.standalone.host;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

record SdlWindowSpec(
        int width,
        int height,
        boolean fullscreen,
        int aaSamples,
        boolean undecorated,
        String videoDriver
) {
    static final String PROP_WIDTH = "ssoptimizer.window.width";
    static final String PROP_HEIGHT = "ssoptimizer.window.height";
    static final String PROP_FULLSCREEN = "ssoptimizer.window.fullscreen";
    static final String PROP_AA_SAMPLES = "ssoptimizer.window.aaSamples";
    static final String PROP_UNDECORATED = "ssoptimizer.window.undecorated";
    static final String PROP_VIDEO_DRIVER = "ssoptimizer.sdl.videoDriver";

    private static final int LAUNCHER_DEFAULT_WIDTH = 800;
    private static final int LAUNCHER_DEFAULT_HEIGHT = 600;
    private static final int GAME_DEFAULT_WIDTH = 1280;
    private static final int GAME_DEFAULT_HEIGHT = 720;

    private static final Logger LOG = LogManager.getLogger(SdlWindowSpec.class);

    static SdlWindowSpec fromSystemProperties() {
        boolean launcher = StandaloneStage.isLauncherStage();
        int defaultWidth = launcher ? LAUNCHER_DEFAULT_WIDTH : GAME_DEFAULT_WIDTH;
        int defaultHeight = launcher ? LAUNCHER_DEFAULT_HEIGHT : GAME_DEFAULT_HEIGHT;
        int width = readPositiveInt(PROP_WIDTH, defaultWidth);
        int height = readPositiveInt(PROP_HEIGHT, defaultHeight);
        boolean fullscreen = readBoolean(PROP_FULLSCREEN, false);
        int aaSamples = readNonNegativeInt(PROP_AA_SAMPLES, 0);
        boolean undecorated = readBoolean(PROP_UNDECORATED, launcher);
        String videoDriver = readVideoDriver(PROP_VIDEO_DRIVER);
        return new SdlWindowSpec(width, height, fullscreen, aaSamples, undecorated, videoDriver);
    }

    private static int readPositiveInt(String key, int fallback) {
        String raw = System.getProperty(key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            if (parsed > 0) {
                return parsed;
            }
            LOG.warn("忽略非正整数窗口属性 {}={}，使用默认值 {}", key, raw, fallback);
        } catch (NumberFormatException e) {
            LOG.warn("无法解析整数窗口属性 {}={}，使用默认值 {}", key, raw, fallback, e);
        }
        return fallback;
    }

    private static int readNonNegativeInt(String key, int fallback) {
        String raw = System.getProperty(key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            if (parsed >= 0) {
                return parsed;
            }
            LOG.warn("忽略负数窗口属性 {}={}，使用默认值 {}", key, raw, fallback);
        } catch (NumberFormatException e) {
            LOG.warn("无法解析整数窗口属性 {}={}，使用默认值 {}", key, raw, fallback, e);
        }
        return fallback;
    }

    private static boolean readBoolean(String key, boolean fallback) {
        String raw = System.getProperty(key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim();
        if ("true".equalsIgnoreCase(trimmed)) {
            return true;
        }
        if ("false".equalsIgnoreCase(trimmed)) {
            return false;
        }
        LOG.warn("忽略非法布尔窗口属性 {}={}，使用默认值 {}", key, raw, fallback);
        return fallback;
    }

    private static String readVideoDriver(String key) {
        String raw = System.getProperty(key);
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || "auto".equalsIgnoreCase(trimmed)) {
            return null;
        }
        return trimmed;
    }
}
