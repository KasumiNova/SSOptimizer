package ssoptimizer.standalone.launch;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public record GameInstall(Path root, Path core, String profile, List<Path> gameJars) {
    private static final List<String> GAME = List.of("starfarer_obf.jar", "starfarer.api.jar", "fs.common_obf.jar", "fs.sound_obf.jar");
    private static final List<String> LIBRARIES = List.of("janino.jar", "commons-compiler.jar", "commons-compiler-jdk.jar",
            "jogg-0.0.7.jar", "jorbis-0.0.15.jar", "json.jar", "jinput.jar", "txw2-3.0.2.jar", "jaxb-api-2.4.0-b180830.0359.jar", "webp-imageio-0.1.6.jar");
    private static final Pattern XSTREAM_NAME = Pattern.compile("(?i)xstream(?:[-_.].+)?\\.jar");

    public static GameInstall inspect(Path gameRoot) throws IOException {
        Path root = gameRoot.toAbsolutePath().normalize();
        if (root.getFileName() != null && root.getFileName().toString().equalsIgnoreCase("starsector-core")
                && Files.isRegularFile(root.resolve("data/config/settings.json"))) {
            root = root.getParent();
        }
        Path core = Files.isDirectory(root.resolve("starsector-core")) ? root.resolve("starsector-core") : root;
        if (!Files.isRegularFile(core.resolve("data/config/settings.json"))) {
            throw new IOException("未找到 Starsector 0.98a-RC8 游戏目录：" + core);
        }
        List<Path> game = GAME.stream().map(core::resolve).toList();
        return new GameInstall(root, core, "rc8", game);
    }

    List<Path> libraries(Path home) throws IOException {
        var result = new ArrayList<Path>();
        for (String name : LIBRARIES) result.add(core.resolve(name));
        result.add(serializer(home, System.getenv("SSO_XSTREAM")));
        Path gameLib = home.resolve("game-lib");
        if (Files.isDirectory(gameLib)) {
            for (Path jar : jars(gameLib)) {
                if (!isSerializerName(jar.getFileName().toString())) result.add(jar);
            }
        }
        return List.copyOf(result);
    }

    Path serializer(Path home, String override) throws IOException {
        if (override != null && !override.isBlank()) {
            Path path = Path.of(override);
            if (!path.isAbsolute()) {
                Path inCore = core.resolve(path);
                path = Files.isRegularFile(inCore) ? inCore : root.resolve(path);
            }
            return selected(path.toRealPath(), "SSO_XSTREAM");
        }
        Path gameLib = home.resolve("game-lib");
        List<Path> candidates = List.of();
        if (Files.isDirectory(gameLib)) {
            try (var paths = Files.list(gameLib)) {
                candidates = paths.filter(p -> isSerializerName(p.getFileName().toString()) && Files.isRegularFile(p))
                        .sorted().toList();
            }
        }
        if (candidates.size() == 1) {
            return selected(candidates.getFirst().toRealPath(), "SSOptimizer 内置基线");
        }
        String problem = candidates.isEmpty()
                ? "内置目录缺少 XStream 基线 JAR：" + gameLib
                : "内置目录中有多个 XStream JAR：" + candidates;
        throw new IOException(problem + "；请重新部署 SSOptimizer 或通过 SSO_XSTREAM 指定 JAR 路径");
    }

    private static boolean isSerializerName(String file) {
        return XSTREAM_NAME.matcher(file).matches();
    }

    private static Path selected(Path path, String reason) {
        System.getLogger(GameInstall.class.getName()).log(System.Logger.Level.INFO, "使用 XStream：{0}（{1}）", path, reason);
        return path;
    }

    static List<Path> jars(Path dir) throws IOException {
        try (Stream<Path> paths = Files.list(dir)) {
            return paths.filter(p -> p.getFileName().toString().endsWith(".jar") && Files.isRegularFile(p))
                    .sorted().toList();
        }
    }
}
