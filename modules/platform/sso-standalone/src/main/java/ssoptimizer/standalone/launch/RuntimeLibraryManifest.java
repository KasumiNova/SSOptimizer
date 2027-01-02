package ssoptimizer.standalone.launch;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

final class RuntimeLibraryManifest {

    static final String RESOURCE_PATH = "META-INF/ssoptimizer-runtime-libs.list";

    private static final System.Logger LOG = System.getLogger(RuntimeLibraryManifest.class.getName());

    private final List<String> libJars;
    private final List<String> gameLibJars;

    private RuntimeLibraryManifest(List<String> libJars, List<String> gameLibJars) {
        this.libJars = List.copyOf(libJars);
        this.gameLibJars = List.copyOf(gameLibJars);
    }

    static Optional<RuntimeLibraryManifest> loadFromAgentClassLoader() throws IOException {
        ClassLoader loader = RuntimeLibraryManifest.class.getClassLoader();
        if (loader == null) {
            LOG.log(System.Logger.Level.WARNING, "无法获取类加载器，跳过 {0} 读取并退回目录扫描", RESOURCE_PATH);
            return Optional.empty();
        }
        try (InputStream in = loader.getResourceAsStream(RESOURCE_PATH)) {
            if (in == null) {
                LOG.log(System.Logger.Level.WARNING, "未在 agent.jar 中找到 {0}，将跳过旧版残留清理并退回目录扫描", RESOURCE_PATH);
                return Optional.empty();
            }
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            try {
                return Optional.of(parse(text));
            } catch (IllegalArgumentException e) {
                throw new IOException("运行依赖清单格式无效（" + RESOURCE_PATH + "）：" + e.getMessage(), e);
            }
        }
    }

    static RuntimeLibraryManifest parse(String text) {
        Objects.requireNonNull(text, "text");
        var libSet = new LinkedHashSet<String>();
        var gameLibSet = new LinkedHashSet<String>();
        String[] lines = text.split("\r?\n");
        for (int i = 0; i < lines.length; i++) {
            String raw = lines[i];
            if (i == 0 && raw.startsWith("\ufeff")) {
                raw = raw.substring(1);
            }
            String trimmed = raw.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int sep = findWhitespace(trimmed);
            if (sep <= 0) {
                throw new IllegalArgumentException("第 " + (i + 1) + " 行缺少文件名：" + trimmed);
            }
            String domain = trimmed.substring(0, sep);
            String fileName = trimmed.substring(sep).strip();
            validateJarFileName(fileName, i + 1);
            switch (domain) {
                case "lib" -> {
                    if (!libSet.add(fileName)) {
                        throw new IllegalArgumentException("第 " + (i + 1) + " 行重复声明 lib 条目：" + fileName);
                    }
                }
                case "game-lib" -> {
                    if (!gameLibSet.add(fileName)) {
                        throw new IllegalArgumentException("第 " + (i + 1) + " 行重复声明 game-lib 条目：" + fileName);
                    }
                }
                default -> throw new IllegalArgumentException("第 " + (i + 1) + " 行包含未知依赖域：" + domain);
            }
        }
        if (libSet.isEmpty()) {
            throw new IllegalArgumentException("依赖清单中没有任何 lib 条目");
        }
        return new RuntimeLibraryManifest(List.copyOf(libSet), List.copyOf(gameLibSet));
    }

    List<String> libJarNames() {
        return libJars;
    }

    List<String> gameLibJarNames() {
        return gameLibJars;
    }

    List<Path> resolveLibJars(Path home) throws IOException {
        return resolveDomain(home.resolve("lib"), libJars, "lib");
    }

    List<Path> resolveGameLibJars(Path home) throws IOException {
        return resolveDomain(home.resolve("game-lib"), gameLibJars, "game-lib");
    }

    // 仅清理 lib/ 与 game-lib/ 顶层不在白名单中的 JAR，不触及子目录、非 JAR 文件及 work/、mods/、runtime/。
    int cleanupStaleJars(Path home) {
        int removed = 0;
        removed += cleanupDomain(home.resolve("lib"), Set.copyOf(libJars));
        removed += cleanupDomain(home.resolve("game-lib"), Set.copyOf(gameLibJars));
        return removed;
    }

    private static List<Path> resolveDomain(Path dir, List<String> expectedNames, String domainLabel) throws IOException {
        var resolved = new ArrayList<Path>(expectedNames.size());
        var missing = new ArrayList<String>();
        for (String name : expectedNames) {
            Path jar = dir.resolve(name);
            if (!Files.isRegularFile(jar)) {
                missing.add(domainLabel + "/" + name);
            } else {
                resolved.add(jar);
            }
        }
        if (!missing.isEmpty()) {
            throw new IOException("缺少运行依赖（请重新解压覆盖 SSOptimizer 安装包）：" + String.join(", ", missing));
        }
        return List.copyOf(resolved);
    }

    private static int cleanupDomain(Path dir, Set<String> allowedNames) {
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        List<Path> candidates;
        try (Stream<Path> stream = Files.list(dir)) {
            candidates = stream.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".jar"))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            LOG.log(System.Logger.Level.WARNING, "扫描托管依赖目录失败：{0}，原因：{1}", dir, e.getMessage());
            return 0;
        }
        int removed = 0;
        for (Path jar : candidates) {
            String name = jar.getFileName().toString();
            if (allowedNames.contains(name)) {
                continue;
            }
            try {
                if (Files.deleteIfExists(jar)) {
                    removed++;
                    LOG.log(System.Logger.Level.INFO, "已清理旧版残留依赖：{0}", jar);
                }
            } catch (IOException e) {
                LOG.log(System.Logger.Level.WARNING, "无法清理旧版残留依赖（已跳过加载）：{0}，原因：{1}", jar, e.getMessage());
            }
        }
        return removed;
    }

    private static int findWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    private static void validateJarFileName(String fileName, int lineNumber) {
        if (fileName.isEmpty() || !fileName.endsWith(".jar")) {
            throw new IllegalArgumentException("第 " + lineNumber + " 行文件名必须以 .jar 结尾：" + fileName);
        }
        if (fileName.contains("/") || fileName.contains("\\") || fileName.contains("..")) {
            throw new IllegalArgumentException("第 " + lineNumber + " 行文件名包含非法路径片段：" + fileName);
        }
        for (int i = 0; i < fileName.length(); i++) {
            char c = fileName.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new IllegalArgumentException("第 " + lineNumber + " 行文件名包含控制字符：" + fileName);
            }
        }
    }

}
