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
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.DoubleSupplier;

/**
 * 独立启动的进程阶段判定、模组变更检测与交接文件写入入口。
 * 供启动器与游戏进程的 Mixin 回调调用，所有写入操作采用同目录临时文件原子替换。
 */
public final class StandaloneStage {
    static final String STAGE_PROPERTY = "ssoptimizer.standalone.stage";
    static final String HANDOFF_PROPERTY = "ssoptimizer.standalone.handoff";
    static final String STAGE_LAUNCHER = "launcher";
    static final String STAGE_GAME = "game";
    static final String STAGE_UNIFIED = "unified";

    private static final float DEFAULT_SCREEN_SCALE = 1.0f;
    private static final int DEFAULT_AA_SAMPLES = 0;
    private static final float FALLBACK_DESKTOP_ASPECT_RATIO = 16.0f / 9.0f;

    private static final Logger LOG = LogManager.getLogger(StandaloneStage.class);

    private static volatile boolean launchPending;
    private static volatile boolean inProcessGameStarted;
    private static volatile boolean renderThreadEnabled;
    private static final AtomicBoolean launcherRestartPending = new AtomicBoolean();
    private static volatile Set<String> initialEnabledModIds = Set.of();
    private static volatile EnabledModListSource enabledModListSource;
    private static volatile DisplayPrefsSource displayPrefsSource;
    private static volatile DoubleSupplier desktopAspectSource;
    private static volatile boolean screenScaleRecorded;
    private static volatile boolean aaSamplesRecorded;
    private static volatile float cachedScreenScale = DEFAULT_SCREEN_SCALE;
    private static volatile int cachedAASamples = DEFAULT_AA_SAMPLES;
    private static volatile float cachedForceAspectRatio;
    private static volatile boolean aspectRatioBackfillLogged;

    private StandaloneStage() {}

    public static boolean isLauncherStage() {
        return STAGE_LAUNCHER.equalsIgnoreCase(currentStage());
    }

    public static boolean isGameStage() {
        return STAGE_GAME.equalsIgnoreCase(currentStage());
    }

    public static boolean isUnifiedStage() {
        return STAGE_UNIFIED.equalsIgnoreCase(currentStage());
    }

    /**
     * 当前是否处于启动器界面活动期（独立启动器进程，或统一进程中尚未切换到游戏本体前）。
     */
    public static boolean isLauncherActive() {
        return isLauncherStage() || (isUnifiedStage() && !inProcessGameStarted);
    }

    static void setRenderThreadEnabled(boolean enabled) {
        renderThreadEnabled = enabled;
    }

    public static boolean isRenderThreadEnabled() {
        return renderThreadEnabled;
    }

    static void recordInitialEnabledMods(Collection<String> modIds) {
        initialEnabledModIds = normalizeModIds(modIds);
    }

    public static void bindEnabledModListSource(EnabledModListSource source) {
        if (source != null) {
            enabledModListSource = source;
        }
    }

    public static boolean shouldRestartForModChange() {
        EnabledModListSource source = enabledModListSource;
        if (source == null) {
            LOG.warn("尚未绑定 ModManager 启用模组来源，按模组列表已变化处理并重启进程");
            return true;
        }
        List<?> enabledMods = source.ssoptimizer$getEnabledMods();
        if (enabledMods == null) {
            LOG.warn("ModManager 返回的启用模组列表为 null，重启进程以重新挂载归档");
            return true;
        }
        Set<String> currentIds = new LinkedHashSet<>();
        for (Object item : enabledMods) {
            if (!(item instanceof EnabledModIdSource idSource)) {
                LOG.warn("启用模组条目未实现 EnabledModIdSource ({})，重启进程以重新挂载归档",
                        item == null ? "null" : item.getClass().getName());
                return true;
            }
            String id = idSource.ssoptimizer$getModId();
            if (id != null && !id.isBlank()) {
                currentIds.add(id.trim());
            }
        }
        Set<String> initial = initialEnabledModIds;
        if (!hasEnabledModsChanged(initial, currentIds)) {
            LOG.info("启用模组列表未变化（共 {} 个），同进程直接进入游戏", currentIds.size());
            return false;
        }
        Set<String> added = new LinkedHashSet<>(currentIds);
        added.removeAll(initial);
        Set<String> removed = new LinkedHashSet<>(initial);
        removed.removeAll(currentIds);
        LOG.info("检测到启用模组变化（新增 {}，移除 {}），重启游戏进程重新挂载归档", added, removed);
        return true;
    }

    static boolean hasEnabledModsChanged(Set<String> initialIds, Collection<String> currentIds) {
        return !normalizeModIds(initialIds).equals(normalizeModIds(currentIds));
    }

    private static Set<String> normalizeModIds(Collection<String> rawIds) {
        if (rawIds == null || rawIds.isEmpty()) {
            return Set.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String id : rawIds) {
            if (id != null && !id.isBlank()) {
                normalized.add(id.trim());
            }
        }
        return Set.copyOf(normalized);
    }

    public static void enterInProcessGame() {
        inProcessGameStarted = true;
        launchPending = false;
        launcherRestartPending.set(false);
    }

    public static void markLauncherRestartPending() {
        launcherRestartPending.set(true);
    }

    public static boolean consumeLauncherRestartPending() {
        return launcherRestartPending.getAndSet(false);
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

    static void bindDesktopAspectSource(DoubleSupplier source) {
        if (source != null) {
            desktopAspectSource = source;
        }
    }

    public static void recordForceAspectRatio(float ratio) {
        if (Float.isFinite(ratio) && ratio > 0.0f) {
            cachedForceAspectRatio = ratio;
        } else {
            cachedForceAspectRatio = 0.0f;
        }
    }

    /**
     * 当游戏进程跳过启动器 UI 时，补全 {@code DisplaySettings} 中未初始化的桌面宽高比。
     * 优先使用 settings.json 的 {@code forceAspectRatio}，其次使用 SDL 当前显示器的桌面分辨率比例，
     * 否则退回当前游戏窗口的像素比例。
     */
    public static float resolveDesktopAspectRatio(float screenWidthPixels, float screenHeightPixels) {
        float forced = cachedForceAspectRatio;
        if (Float.isFinite(forced) && forced > 0.0f) {
            logDesktopAspectBackfill(forced, "forceAspectRatio");
            return forced;
        }
        DoubleSupplier source = desktopAspectSource;
        if (source != null) {
            float desktop = (float) source.getAsDouble();
            if (Float.isFinite(desktop) && desktop > 0.0f) {
                logDesktopAspectBackfill(desktop, "SDL桌面模式");
                return desktop;
            }
        }
        if (Float.isFinite(screenWidthPixels) && Float.isFinite(screenHeightPixels)
                && screenWidthPixels > 0.0f && screenHeightPixels > 0.0f) {
            float windowAspect = screenWidthPixels / screenHeightPixels;
            if (!aspectRatioBackfillLogged) {
                aspectRatioBackfillLogged = true;
                LOG.warn("SDL 桌面宽高比不可用，使用当前游戏窗口像素比例补全 DisplaySettings: {}", windowAspect);
            }
            return windowAspect;
        }
        if (!aspectRatioBackfillLogged) {
            aspectRatioBackfillLogged = true;
            LOG.warn("无法读取桌面与窗口分辨率，使用默认 16:9 宽高比补全 DisplaySettings");
        }
        return FALLBACK_DESKTOP_ASPECT_RATIO;
    }

    private static void logDesktopAspectBackfill(float ratio, String source) {
        if (!aspectRatioBackfillLogged) {
            aspectRatioBackfillLogged = true;
            LOG.info("已补全游戏进程桌面宽高比: {} (来源={})", ratio, source);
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
