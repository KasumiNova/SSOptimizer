package ssoptimizer.standalone.launch;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.jspecify.annotations.Nullable;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.AWTError;
import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class GameBuildCheck {

    static final String FOSSIC_HOME_URL         = "https://www.fossic.org/";
    static final String INCOMPATIBLE_ERROR_CODE = "INCOMPATIBLE_GAME_BUILD: startup-optimization";

    private static final System.Logger LOG = System.getLogger(GameBuildCheck.class.getName());

    private static final List<String> OPTIMIZATION_EDITION_PREFIXES = List.of(
            "META-INF/starsector-optimization/",
            "org/fossic/starsector/optimization/",
            "org/fossic/starsector/dynfont/",
            "org/fossic/starsector/ime/"
    );
    private static final List<String> LEFTOVER_RELATIVE_PATHS       = List.of(
            "native/windows/ss_dyn_font.dll",
            "native/windows/ssime.dll",
            "graphics/fonts/dyn_font"
    );

    private GameBuildCheck() {
    }

    sealed interface Result permits Compatible, IncompatibleOptimizationEdition {}

    record Compatible(List<String> leftoverArtifacts) implements Result {
    }

    record IncompatibleOptimizationEdition(
            Path jarPath,
            List<String> matchedPrefixes,
            @Nullable LocalizationMetadata localization
    ) implements Result {
    }

    record LocalizationMetadata(
            @Nullable String name,
            @Nullable String version,
            @Nullable String branch,
            @Nullable String gameVersion
    ) {
    }

    static Result inspect(GameInstall game) {
        return inspectCoreDir(game.core());
    }

    static Result inspectCoreDir(Path coreDir) {
        Path starfarerObfJar = coreDir.resolve("starfarer_obf.jar");
        if (!Files.isRegularFile(starfarerObfJar)) {
            return new Compatible(List.of());
        }
        List<String> matchedPrefixes = scanOptimizationPrefixes(starfarerObfJar);
        if (!matchedPrefixes.isEmpty()) {
            LocalizationMetadata localization = readLocalizationMetadata(coreDir.resolve("localization_version.json"));
            return new IncompatibleOptimizationEdition(starfarerObfJar, matchedPrefixes, localization);
        }
        return new Compatible(findLeftoverArtifacts(coreDir));
    }

    static List<String> scanOptimizationPrefixes(Path jarPath) {
        Set<String> matched = new LinkedHashSet<>();
        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String entryName = entries.nextElement().getName();
                for (String prefix : OPTIMIZATION_EDITION_PREFIXES) {
                    if (entryName.startsWith(prefix)) {
                        matched.add(prefix);
                        break;
                    }
                }
                if (matched.size() == OPTIMIZATION_EDITION_PREFIXES.size()) {
                    break;
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            LOG.log(System.Logger.Level.WARNING, "检查游戏核心归档兼容性时读取失败，将交由后续启动流程处理: " + jarPath, e);
            return List.of();
        }
        if (matched.isEmpty()) {
            return List.of();
        }
        List<String> ordered = new ArrayList<>(matched.size());
        for (String prefix : OPTIMIZATION_EDITION_PREFIXES) {
            if (matched.contains(prefix)) {
                ordered.add(prefix);
            }
        }
        return List.copyOf(ordered);
    }

    static @Nullable LocalizationMetadata readLocalizationMetadata(Path jsonPath) {
        if (!Files.isRegularFile(jsonPath)) {
            return null;
        }
        try {
            String content = Files.readString(jsonPath, StandardCharsets.UTF_8);
            if (!content.isEmpty() && content.charAt(0) == '\uFEFF') {
                content = content.substring(1);
            }
            JsonElement parsed = JsonParser.parseString(content);
            if (!parsed.isJsonObject()) {
                return null;
            }
            JsonObject obj = parsed.getAsJsonObject();
            String name = readString(obj, "name");
            String version = readString(obj, "version");
            String branch = readString(obj, "branch");
            String gameVersion = readString(obj, "game_version");
            if (name == null && version == null && branch == null && gameVersion == null) {
                return null;
            }
            return new LocalizationMetadata(name, version, branch, gameVersion);
        } catch (IOException | JsonParseException e) {
            LOG.log(System.Logger.Level.WARNING, "读取汉化版本信息失败，已忽略: " + jsonPath, e);
            return null;
        }
    }

    static String formatConsoleReport(IncompatibleOptimizationEdition issue) {
        var sb = new StringBuilder();
        sb.append("======================================================================\n");
        sb.append("[SSOptimizer] ").append(INCOMPATIBLE_ERROR_CODE).append('\n');
        sb.append("检测到不兼容的游戏本体：远行星号中文汉化版（优化测试版 / startup-optimization）\n\n");
        sb.append("原因说明：\n");
        sb.append("  该「优化测试版」已在核心 JAR 中静态写入早期启动优化、动态字体与输入法补丁，\n");
        sb.append("  与 SSOptimizer 存在底层重复改写，两者无法叠加安装（强行启动必然触发 Mixin 崩溃，\n");
        sb.append("  例如 Fatal: com/fs/util/C）。后续优化均由 SSOptimizer 延续维护，无需安装该测试版。\n\n");
        sb.append("检测依据：\n");
        sb.append("  - 核心归档：").append(issue.jarPath()).append('\n');
        sb.append("  - 命中特征：").append(String.join(", ", issue.matchedPrefixes())).append('\n');
        LocalizationMetadata localization = issue.localization();
        if (localization != null) {
            sb.append("  - 汉化元数据：").append(formatMetadataSummary(localization)).append('\n');
        }
        sb.append("\n解决步骤：\n");
        sb.append("  1. 前往 FOSSIC 论坛（").append(FOSSIC_HOME_URL).append("）下载「普通汉化版」\n");
        sb.append("     （黑体版 / 宋体版 / 综艺体版，请勿选择「优化测试版」）或官方英文版；\n");
        sb.append("  2. 将新下载的游戏本体解压到干净目录，然后重新安装 SSOptimizer；\n");
        sb.append("  3. 原目录下的 saves/（存档）与 mods/（模组）可直接复制到新目录保留。\n");
        sb.append("======================================================================");
        return sb.toString();
    }

    static String formatDialogMessage(IncompatibleOptimizationEdition issue) {
        var sb = new StringBuilder();
        sb.append("检测到当前游戏目录为「远行星号中文汉化版（优化测试版）」，无法与 SSOptimizer 叠加使用。\n\n");
        sb.append("原因：\n");
        sb.append("该优化测试版已在 starfarer_obf.jar 中静态写入早期启动优化与字体/输入法补丁，\n");
        sb.append("与 SSOptimizer 存在底层冲突，继续启动必然触发 Mixin 崩溃。\n");
        sb.append("后续优化均由 SSOptimizer 延续开发，无需使用优化测试版。\n\n");
        sb.append("请按以下步骤更换游戏本体：\n");
        sb.append("1. 前往 FOSSIC 论坛（").append(FOSSIC_HOME_URL).append("）下载「普通汉化版」\n");
        sb.append("   （黑体版 / 宋体版 / 综艺体版，请勿选「优化测试版」）或官方英文版；\n");
        sb.append("2. 解压到干净目录并重新安装 SSOptimizer；\n");
        sb.append("3. 原目录下的 saves/ 与 mods/ 文件夹可直接复制到新目录保留。\n\n");
        sb.append("检测路径：").append(issue.jarPath());
        LocalizationMetadata localization = issue.localization();
        if (localization != null) {
            sb.append("\n汉化信息：").append(formatMetadataSummary(localization));
        }
        return sb.toString();
    }

    static void showIncompatibleDialogIfInteractive(IncompatibleOptimizationEdition issue) {
        if (!shouldShowDesktopDialog()) {
            return;
        }
        String message = formatDialogMessage(issue);
        AtomicBoolean openFossic = new AtomicBoolean(false);
        Runnable showDialog = () -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception e) {
                LOG.log(System.Logger.Level.DEBUG, "设置系统弹窗外观失败，使用默认外观", e);
            }
            Object[] options = {"打开 FOSSIC 论坛", "关闭"};
            int choice = JOptionPane.showOptionDialog(
                    null,
                    message,
                    "SSOptimizer - 游戏本体不兼容",
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.ERROR_MESSAGE,
                    null,
                    options,
                    options[0]
            );
            openFossic.set(choice == JOptionPane.YES_OPTION);
        };
        try {
            if (SwingUtilities.isEventDispatchThread()) {
                showDialog.run();
            } else {
                SwingUtilities.invokeAndWait(showDialog);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.log(System.Logger.Level.WARNING, "等待不兼容提示弹窗关闭时被中断，请查看控制台与启动日志", e);
            return;
        } catch (InvocationTargetException e) {
            LOG.log(System.Logger.Level.WARNING, "显示不兼容提示弹窗失败，请查看控制台与启动日志", e.getCause());
            return;
        } catch (RuntimeException | LinkageError | AWTError e) {
            LOG.log(System.Logger.Level.WARNING, "显示不兼容提示弹窗失败，请查看控制台与启动日志", e);
            return;
        }
        if (openFossic.get()) {
            openFossicInBrowser();
        }
    }

    static boolean shouldShowDesktopDialog() {
        if (GraphicsEnvironment.isHeadless()) {
            return false;
        }
        if (Boolean.getBoolean("ssoptimizer.launcher.noDialog")
                || Boolean.getBoolean("ssoptimizer.automation.enabled")
                || Boolean.getBoolean("ssoptimizer.benchmark.enabled")) {
            return false;
        }
        return true;
    }

    private static void openFossicInBrowser() {
        if (!Desktop.isDesktopSupported()) {
            LOG.log(System.Logger.Level.WARNING, "当前桌面环境不支持自动打开浏览器，请手动访问: " + FOSSIC_HOME_URL);
            return;
        }
        Desktop desktop = Desktop.getDesktop();
        if (!desktop.isSupported(Desktop.Action.BROWSE)) {
            LOG.log(System.Logger.Level.WARNING, "当前桌面环境不支持打开网页，请手动访问: " + FOSSIC_HOME_URL);
            return;
        }
        try {
            desktop.browse(URI.create(FOSSIC_HOME_URL));
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            LOG.log(System.Logger.Level.WARNING, "自动打开浏览器失败，请手动访问: " + FOSSIC_HOME_URL, e);
        }
    }

    private static List<String> findLeftoverArtifacts(Path coreDir) {
        List<String> leftovers = new ArrayList<>();
        for (String relative : LEFTOVER_RELATIVE_PATHS) {
            if (Files.exists(coreDir.resolve(relative))) {
                leftovers.add(relative);
            }
        }
        return List.copyOf(leftovers);
    }

    private static String formatMetadataSummary(LocalizationMetadata metadata) {
        List<String> parts = new ArrayList<>();
        String name = metadata.name();
        if (name != null) {
            parts.add(name);
        }
        String version = metadata.version();
        if (version != null) {
            parts.add("version=" + version);
        }
        String branch = metadata.branch();
        if (branch != null) {
            parts.add("branch=" + branch);
        }
        String gameVersion = metadata.gameVersion();
        if (gameVersion != null) {
            parts.add("game=" + gameVersion);
        }
        return String.join(", ", parts);
    }

    private static @Nullable String readString(JsonObject obj, String key) {
        JsonElement element = obj.get(key);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            return null;
        }
        String value = element.getAsString().trim();
        return value.isEmpty() ? null : value;
    }

}
