package ssoptimizer.standalone.launch;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.Properties;

/**
 * 启动器进程与游戏进程之间的交接协议解析结果。
 * 交接文件采用 UTF-8 Java Properties 格式，调用方应在启动子进程前调用 {@link #clear(Path)} 清除旧状态。
 */
public record LaunchHandoff(
        Action action,
        int width,
        int height,
        boolean fullscreen,
        boolean sound,
        int aaSamples,
        double screenScale
) {

    public enum Action {
        LAUNCH,
        RESTART,
        EXIT,
        UNACTIVATED
    }

    static final String STAGE_PROPERTY = "ssoptimizer.standalone.stage";
    static final String HANDOFF_PROPERTY = "ssoptimizer.standalone.handoff";
    static final String STAGE_GAME = "game";
    static final String STAGE_UNIFIED = "unified";
    static final String DEFAULT_FILE_NAME = "launch-handoff.properties";

    static final LaunchHandoff EXIT = new LaunchHandoff(Action.EXIT, 0, 0, false, false, 0, 1.0);
    static final LaunchHandoff RESTART = new LaunchHandoff(Action.RESTART, 0, 0, false, false, 0, 1.0);
    static final LaunchHandoff UNACTIVATED = new LaunchHandoff(Action.UNACTIVATED, 0, 0, false, false, 0, 1.0);

    private static final System.Logger LOG = System.getLogger(LaunchHandoff.class.getName());

    public LaunchHandoff {
        Objects.requireNonNull(action, "action");
    }

    /**
     * 读取并解析交接文件；文件不存在时返回 {@link Action#EXIT}。
     * 文件不可读或格式非法时记录错误日志并抛出 {@link IOException}。
     */
    public static LaunchHandoff read(Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        if (Files.notExists(file)) {
            return EXIT;
        }
        if (!Files.isRegularFile(file)) {
            String message = "启动交接路径不是普通文件：" + file;
            LOG.log(System.Logger.Level.ERROR, message);
            throw new IOException(message);
        }
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(reader);
            return parse(properties);
        } catch (IllegalArgumentException e) {
            String message = "无法解析启动交接文件 " + file + "：" + e.getMessage();
            LOG.log(System.Logger.Level.ERROR, message, e);
            throw new IOException(message, e);
        } catch (IOException e) {
            LOG.log(System.Logger.Level.ERROR, "读取启动交接文件失败：" + file, e);
            throw e;
        }
    }

    /**
     * 从 {@link Properties} 解析交接结果；缺失必填字段或字段值非法时抛出 {@link IllegalArgumentException}。
     */
    public static LaunchHandoff parse(Properties properties) {
        Objects.requireNonNull(properties, "properties");
        String rawAction = trimmedProperty(properties, "action");
        if (rawAction == null) {
            throw new IllegalArgumentException("缺少必填字段 action");
        }
        return switch (rawAction.toLowerCase(Locale.ROOT)) {
            case "exit" -> EXIT;
            case "restart" -> RESTART;
            case "unactivated" -> UNACTIVATED;
            case "launch" -> parseLaunch(properties);
            default -> throw new IllegalArgumentException("不支持的 action 值：" + rawAction);
        };
    }

    /**
     * 删除已有交接文件，避免残留旧进程写入的状态。
     */
    public static void clear(Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        Files.deleteIfExists(file);
    }

    private static LaunchHandoff parseLaunch(Properties properties) {
        int width = requirePositiveInt(properties, "width");
        int height = requirePositiveInt(properties, "height");
        boolean fullscreen = requireBoolean(properties, "fullscreen");
        boolean sound = requireBoolean(properties, "sound");
        int aaSamples = optionalNonNegativeInt(properties, "aaSamples", 0);
        double screenScale = optionalPositiveDouble(properties, "screenScale", 1.0);
        return new LaunchHandoff(Action.LAUNCH, width, height, fullscreen, sound, aaSamples, screenScale);
    }

    private static @Nullable String trimmedProperty(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static int requirePositiveInt(Properties properties, String key) {
        String raw = trimmedProperty(properties, key);
        if (raw == null) {
            throw new IllegalArgumentException("action=launch 时缺少必填字段 " + key);
        }
        final int value;
        try {
            value = Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("字段 " + key + " 不是合法整数：" + raw, e);
        }
        if (value <= 0) {
            throw new IllegalArgumentException("字段 " + key + " 必须为正整数：" + raw);
        }
        return value;
    }

    private static boolean requireBoolean(Properties properties, String key) {
        String raw = trimmedProperty(properties, key);
        if (raw == null) {
            throw new IllegalArgumentException("action=launch 时缺少必填字段 " + key);
        }
        if (raw.equalsIgnoreCase("true")) {
            return true;
        }
        if (raw.equalsIgnoreCase("false")) {
            return false;
        }
        throw new IllegalArgumentException("字段 " + key + " 必须为 true 或 false：" + raw);
    }

    private static int optionalNonNegativeInt(Properties properties, String key, int defaultValue) {
        String raw = trimmedProperty(properties, key);
        if (raw == null) {
            return defaultValue;
        }
        final int value;
        try {
            value = Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("字段 " + key + " 不是合法整数：" + raw, e);
        }
        if (value < 0) {
            throw new IllegalArgumentException("字段 " + key + " 不能为负数：" + raw);
        }
        return value;
    }

    private static double optionalPositiveDouble(Properties properties, String key, double defaultValue) {
        String raw = trimmedProperty(properties, key);
        if (raw == null) {
            return defaultValue;
        }
        final double value;
        try {
            value = Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("字段 " + key + " 不是合法浮点数：" + raw, e);
        }
        if (!Double.isFinite(value) || value <= 0.0) {
            throw new IllegalArgumentException("字段 " + key + " 必须为有限正数：" + raw);
        }
        return value;
    }

}
