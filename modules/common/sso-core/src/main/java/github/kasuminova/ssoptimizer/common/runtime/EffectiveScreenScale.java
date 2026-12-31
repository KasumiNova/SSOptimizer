package github.kasuminova.ssoptimizer.common.runtime;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import org.apache.log4j.Logger;

import java.awt.AWTError;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.HeadlessException;
import java.awt.geom.AffineTransform;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

/** 解析字体图集光栅化使用的有效屏幕缩放值。 */
public final class EffectiveScreenScale {
    private static final String JAVA2D_UI_SCALE_PROPERTY = "sun.java2d.uiScale";
    private static final String MODS_DIR_PROPERTY = "com.fs.starfarer.settings.paths.mods";
    private static final String SCREEN_SCALE_OVERRIDE_KEY = "\"screenScaleOverride\"";
    private static final String GAME_PREFS_NODE = "/com/fs/starfarer";
    private static final String GAME_PREFS_SCREEN_SCALE = "screenScale";
    private static final long CACHE_TTL_NANOS = 1_000_000_000L;
    private static final long WARN_INTERVAL_NANOS = 60_000_000_000L;
    private static final Object SCALE_LOCK = new Object();
    private static final Logger LOGGER = Logger.getLogger(EffectiveScreenScale.class);
    private static final ConcurrentHashMap<String, Long> LAST_WARNINGS = new ConcurrentHashMap<>();

    private static volatile long cacheExpiresAtNanos = Long.MIN_VALUE;
    private static volatile float cachedScale = 1.0f;
    private static volatile float testOverrideScale = 0.0f;
    private static final ThreadLocal<Float> PREVIEW_SCALE_OVERRIDE = new ThreadLocal<>();

    private EffectiveScreenScale() {
    }

    public static float current() {
        final Float preview = PREVIEW_SCALE_OVERRIDE.get();
        if (preview != null && preview > 0.0f) {
            return preview;
        }
        final float override = testOverrideScale;
        if (override > 0.0f) {
            return override;
        }
        final long now = System.nanoTime();
        if (now < cacheExpiresAtNanos) {
            return cachedScale;
        }
        synchronized (SCALE_LOCK) {
            final long refreshedNow = System.nanoTime();
            if (refreshedNow < cacheExpiresAtNanos) {
                return cachedScale;
            }
            final float resolved = computeCurrentScale();
            cachedScale = resolved;
            cacheExpiresAtNanos = refreshedNow + CACHE_TTL_NANOS;
            return resolved;
        }
    }

    public static float pushPreviewScale(final float scale) {
        final Float previous = PREVIEW_SCALE_OVERRIDE.get();
        PREVIEW_SCALE_OVERRIDE.set(normalize(scale));
        return previous != null ? previous : 0.0f;
    }

    public static void popPreviewScale(final float previous) {
        if (previous > 0.0f) {
            PREVIEW_SCALE_OVERRIDE.set(previous);
        } else {
            PREVIEW_SCALE_OVERRIDE.remove();
        }
    }

    public static void setOverrideForTesting(final float scale) {
        testOverrideScale = normalize(scale);
    }

    public static void clearOverrideForTesting() {
        testOverrideScale = 0.0f;
        synchronized (SCALE_LOCK) {
            cachedScale = 1.0f;
            cacheExpiresAtNanos = Long.MIN_VALUE;
        }
    }

    private static float computeCurrentScale() {
        final float desktopScale = normalize(Math.max(
                parseScale(System.getProperty(JAVA2D_UI_SCALE_PROPERTY)),
                detectDefaultTransformScale()
        ));
        final SettingsAPI settings = fetchGameSettings();
        if (settings != null) {
            try {
                return normalize(Math.max(normalize(settings.getScreenScaleMult()), desktopScale));
            } catch (RuntimeException | LinkageError e) {
                warnThrottled("game-scale", "游戏屏幕缩放读取失败，使用 1.0", e);
                return desktopScale;
            }
        }
        final float prefsScale = readGamePreferencesScreenScale();
        if (prefsScale > 0.0f) {
            return normalize(Math.max(normalize(prefsScale), desktopScale));
        }
        final float configuredOverride = readConfiguredOverrideScale(resolveSettingsFile());
        if (configuredOverride > 0.0f) {
            return normalize(configuredOverride);
        }
        return desktopScale;
    }

    private static SettingsAPI fetchGameSettings() {
        try {
            return Global.getSettings();
        } catch (RuntimeException | LinkageError e) {
            warnThrottled("game-settings", "游戏设置可用性检查失败，按尚未初始化处理", e);
            return null;
        }
    }

    private static float readGamePreferencesScreenScale() {
        try {
            final Preferences root = Preferences.userRoot();
            if (!root.nodeExists(GAME_PREFS_NODE)) {
                return 0.0f;
            }
            return parseScale(root.node(GAME_PREFS_NODE).get(GAME_PREFS_SCREEN_SCALE, null));
        } catch (BackingStoreException | RuntimeException e) {
            warnThrottled("game-preferences", "游戏偏好中的屏幕缩放读取失败，按未配置处理", e);
            return 0.0f;
        }
    }

    private static float readConfiguredOverrideScale(final Path settingsFile) {
        if (settingsFile == null || !Files.isRegularFile(settingsFile)) {
            return 0.0f;
        }
        try (BufferedReader reader = Files.newBufferedReader(settingsFile, StandardCharsets.UTF_8)) {
            String rawLine;
            while ((rawLine = reader.readLine()) != null) {
                final int keyStart = rawLine.indexOf(SCREEN_SCALE_OVERRIDE_KEY);
                if (keyStart < 0) {
                    continue;
                }
                final int colon = rawLine.indexOf(':', keyStart + SCREEN_SCALE_OVERRIDE_KEY.length());
                if (colon < 0) {
                    continue;
                }
                int valueEnd = rawLine.length();
                for (int i = colon + 1; i < rawLine.length(); i++) {
                    final char ch = rawLine.charAt(i);
                    if (ch == ',' || ch == '#' || ch == '}') {
                        valueEnd = i;
                        break;
                    }
                }
                final float parsed = parseScale(rawLine.substring(colon + 1, valueEnd));
                return parsed > 0.0f ? normalize(parsed) : 0.0f;
            }
        } catch (IOException e) {
            warnThrottled("settings-read:" + settingsFile,
                    "屏幕缩放配置读取失败，按未配置处理: path=" + settingsFile, e);
        }
        return 0.0f;
    }

    private static Path resolveSettingsFile() {
        final String configuredModsDir = System.getProperty(MODS_DIR_PROPERTY);
        if (configuredModsDir != null && !configuredModsDir.isBlank()) {
            final Path gameDir = Path.of(configuredModsDir).toAbsolutePath().normalize().getParent();
            if (gameDir != null) {
                final Path configured = gameDir.resolve("data/config/settings.json").normalize();
                if (Files.isRegularFile(configured)) {
                    return configured;
                }
            }
        }
        final Path cwdCandidate = Path.of("").toAbsolutePath().normalize()
                .resolve("data/config/settings.json").normalize();
        return Files.isRegularFile(cwdCandidate) ? cwdCandidate : null;
    }

    private static float detectDefaultTransformScale() {
        try {
            if (GraphicsEnvironment.isHeadless()) {
                return 1.0f;
            }
            float maxScale = 1.0f;
            for (GraphicsDevice device : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
                final GraphicsConfiguration configuration = device.getDefaultConfiguration();
                if (configuration == null) {
                    continue;
                }
                final AffineTransform transform = configuration.getDefaultTransform();
                if (transform != null) {
                    final double scale = Math.max(Math.abs(transform.getScaleX()), Math.abs(transform.getScaleY()));
                    if (Double.isFinite(scale) && scale > 0.0) {
                        maxScale = Math.max(maxScale, (float) scale);
                    }
                }
            }
            return normalize(maxScale);
        } catch (HeadlessException expected) {
            return 1.0f;
        } catch (RuntimeException | AWTError | LinkageError e) {
            warnThrottled("desktop-scale", "桌面屏幕缩放探测失败，使用 1.0", e);
            return 1.0f;
        }
    }

    private static float parseScale(final String rawValue) {
        if (rawValue == null) {
            return 0.0f;
        }
        final String normalized = rawValue.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return 0.0f;
        }
        try {
            if (normalized.endsWith("%")) {
                return Float.parseFloat(normalized.substring(0, normalized.length() - 1).trim()) / 100.0f;
            }
            if (normalized.endsWith("x")) {
                return Float.parseFloat(normalized.substring(0, normalized.length() - 1).trim());
            }
            return Float.parseFloat(normalized);
        } catch (NumberFormatException e) {
            warnThrottled("parse:" + normalized, "屏幕缩放配置无法解析，按未配置处理: value=" + rawValue, e);
            return 0.0f;
        }
    }

    private static float normalize(final float scale) {
        return Float.isFinite(scale) && scale > 0.0f ? scale : 1.0f;
    }

    private static void warnThrottled(final String key, final String message, final Throwable failure) {
        final long now = System.nanoTime();
        final boolean[] shouldLog = {false};
        LAST_WARNINGS.compute(key, (k, previous) -> {
            if (previous != null && now - previous < WARN_INTERVAL_NANOS) {
                return previous;
            }
            shouldLog[0] = true;
            return now;
        });
        if (shouldLog[0]) {
            LOGGER.warn("[SSOptimizer] " + message + ", reason=" + failure, failure);
        }
    }
}
