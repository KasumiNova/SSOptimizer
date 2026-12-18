package ssoptimizer.standalone.host;

import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridge;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridges;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/**
 * 两阶段独立启动的进程阶段判定与交接文件写入入口。
 * 供启动器与游戏进程的 Mixin 回调调用，所有写入操作采用同目录临时文件原子替换。
 */
public final class StandaloneStage {
    static final String STAGE_PROPERTY = "ssoptimizer.standalone.stage";
    static final String HANDOFF_PROPERTY = "ssoptimizer.standalone.handoff";
    static final String STAGE_LAUNCHER = "launcher";
    static final String STAGE_GAME = "game";

    private static final float DEFAULT_SCREEN_SCALE = 1.0f;
    private static final int DEFAULT_AA_SAMPLES = 0;

    private static final Logger LOG = LogManager.getLogger(StandaloneStage.class);

    private static volatile boolean launchPending;
    private static volatile DisplayPrefsSource displayPrefsSource;
    private static volatile boolean screenScaleRecorded;
    private static volatile boolean aaSamplesRecorded;
    private static volatile float cachedScreenScale = DEFAULT_SCREEN_SCALE;
    private static volatile int cachedAASamples = DEFAULT_AA_SAMPLES;

    private StandaloneStage() {}

    public static boolean isLauncherStage() {
        return STAGE_LAUNCHER.equalsIgnoreCase(currentStage());
    }

    public static boolean isGameStage() {
        return STAGE_GAME.equalsIgnoreCase(currentStage());
    }

    public static Path handoffPath() {
        String raw = System.getProperty(HANDOFF_PROPERTY);
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : Path.of(trimmed).toAbsolutePath().normalize();
    }

    public static void bindDisplayPrefsSource(DisplayPrefsSource source) {
        if (source != null) {
            displayPrefsSource = source;
        }
    }

    public static void recordDisplayPrefs(float screenScale, int aaSamples) {
        recordScreenScale(screenScale);
        recordAASamples(aaSamples);
    }

    public static void recordScreenScale(float screenScale) {
        if (!Float.isFinite(screenScale) || screenScale <= 0.0f) {
            LOG.warn("忽略非法的启动器缩放倍率: {}", screenScale);
            return;
        }
        cachedScreenScale = screenScale;
        screenScaleRecorded = true;
    }

    public static void recordAASamples(int aaSamples) {
        if (aaSamples < 0) {
            LOG.warn("忽略非法的启动器抗锯齿采样数: {}", aaSamples);
            return;
        }
        cachedAASamples = aaSamples;
        aaSamplesRecorded = true;
    }

    public static void markLaunchPending() {
        launchPending = true;
    }

    public static boolean isLaunchPending() {
        return launchPending;
    }

    public static void destroyWindowIfPresent() {
        WindowPlatformBridge bridge = WindowPlatformBridges.currentOrNull();
        if (bridge != null) {
            bridge.destroyWindow();
        }
    }

    public static void exitLauncher() {
        destroyWindowIfPresent();
        LOG.info("启动器已由用户关闭，退出启动器进程");
        System.exit(0);
    }

    public static void handoffLaunch(boolean fullscreen, boolean sound, String width, String height) {
        int parsedWidth = parsePositiveDimension("width", width);
        int parsedHeight = parsePositiveDimension("height", height);
        float screenScale = resolveScreenScale();
        int aaSamples = resolveAASamples();
        Properties properties = buildLaunchProperties(parsedWidth, parsedHeight, fullscreen, sound, aaSamples, screenScale);
        Path target = requireHandoffPath();
        writeHandoffOrThrow(target, properties);
        LOG.info("启动器已交接游戏启动参数: {}x{}, fullscreen={}, sound={}, aaSamples={}, screenScale={}, file={}",
                parsedWidth, parsedHeight, fullscreen, sound, aaSamples, screenScale, target);
        System.exit(0);
    }

    public static void handoffRestart() {
        Properties properties = buildActionProperties("restart");
        Path target = requireHandoffPath();
        writeHandoffOrThrow(target, properties);
        LOG.info("启动器请求重启，已写入交接文件: {}", target);
        System.exit(0);
    }

    public static void handoffUnactivated() {
        Properties properties = buildActionProperties("unactivated");
        Path target = requireHandoffPath();
        writeHandoffOrThrow(target, properties);
        LOG.warn("检测到游戏未激活，已写入交接文件等待返回启动器: {}", target);
    }

    static String currentStage() {
        String raw = System.getProperty(STAGE_PROPERTY);
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static int parsePositiveDimension(String fieldName, String rawValue) {
        if (rawValue == null || rawValue.isBlank()) {
            String message = "启动器分辨率字段为空: " + fieldName;
            LOG.error(message);
            throw new IllegalArgumentException(message);
        }
        String trimmed = rawValue.trim();
        final int parsed;
        try {
            parsed = Integer.parseInt(trimmed);
        } catch (NumberFormatException e) {
            String message = "启动器分辨率字段不是合法整数: " + fieldName + "=" + rawValue;
            LOG.error(message, e);
            throw new IllegalArgumentException(message, e);
        }
        if (parsed <= 0) {
            String message = "启动器分辨率字段必须为正整数: " + fieldName + "=" + parsed;
            LOG.error(message);
            throw new IllegalArgumentException(message);
        }
        return parsed;
    }

    static float resolveScreenScale() {
        if (screenScaleRecorded) {
            return cachedScreenScale;
        }
        DisplayPrefsSource source = displayPrefsSource;
        if (source != null) {
            float value = source.ssoptimizer$readScreenScale();
            if (Float.isFinite(value) && value > 0.0f) {
                return value;
            }
            LOG.warn("LauncherSettings 返回非法的缩放倍率: {}，回退为 {}", value, cachedScreenScale);
        }
        return cachedScreenScale;
    }

    static int resolveAASamples() {
        if (aaSamplesRecorded) {
            return cachedAASamples;
        }
        DisplayPrefsSource source = displayPrefsSource;
        if (source != null) {
            int value = source.ssoptimizer$readAASamples();
            if (value >= 0) {
                return value;
            }
            LOG.warn("LauncherSettings 返回非法的抗锯齿采样数: {}，回退为 {}", value, cachedAASamples);
        }
        return cachedAASamples;
    }

    static Properties buildLaunchProperties(int width, int height, boolean fullscreen, boolean sound,
                                            int aaSamples, float screenScale) {
        Properties properties = buildActionProperties("launch");
        properties.setProperty("width", Integer.toString(width));
        properties.setProperty("height", Integer.toString(height));
        properties.setProperty("fullscreen", Boolean.toString(fullscreen));
        properties.setProperty("sound", Boolean.toString(sound));
        properties.setProperty("aaSamples", Integer.toString(aaSamples));
        properties.setProperty("screenScale", Float.toString(screenScale));
        return properties;
    }

    static Properties buildActionProperties(String action) {
        Properties properties = new Properties();
        properties.setProperty("action", action);
        return properties;
    }

    static void writeHandoffFile(Path target, Properties properties) throws IOException {
        Path normalized = target.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tempDir = parent != null ? parent : Path.of(".").toAbsolutePath().normalize();
        Path tempFile = Files.createTempFile(tempDir, normalized.getFileName().toString() + ".", ".tmp");
        boolean moved = false;
        try {
            try (Writer writer = Files.newBufferedWriter(tempFile, StandardCharsets.UTF_8)) {
                properties.store(writer, null);
            }
            try {
                Files.move(tempFile, normalized, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                LOG.warn("文件系统不支持原子移动，回退普通替换写入交接文件: {}", normalized, unsupported);
                Files.move(tempFile, normalized, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException cleanupFailure) {
                    LOG.warn("清理交接临时文件失败: {}", tempFile, cleanupFailure);
                }
            }
        }
    }

    private static Path requireHandoffPath() {
        Path target = handoffPath();
        if (target == null) {
            String message = "缺少启动交接文件路径属性: " + HANDOFF_PROPERTY;
            LOG.error(message);
            throw new IllegalStateException(message);
        }
        return target;
    }

    private static void writeHandoffOrThrow(Path target, Properties properties) {
        try {
            writeHandoffFile(target, properties);
        } catch (IOException e) {
            LOG.error("写入启动交接文件失败: {}", target, e);
            throw new UncheckedIOException("写入启动交接文件失败: " + target, e);
        }
    }
}
