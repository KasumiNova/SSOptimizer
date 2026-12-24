package ssoptimizer.standalone.launch;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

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
            throw new IOException("未找到 Starsector 游戏目录：" + core);
        }
        List<Path> game = GAME.stream().map(core::resolve).toList();
        String profile = detectGameVersion(core.resolve("starfarer_obf.jar"));
        return new GameInstall(root, core, profile, game);
    }

    static String detectGameVersion(Path starfarerObfJar) {
        if (!Files.isRegularFile(starfarerObfJar)) {
            System.getLogger(GameInstall.class.getName())
                    .log(System.Logger.Level.WARNING, "未找到核心归档，无法识别游戏版本：{0}", starfarerObfJar);
            return "unknown";
        }
        try (ZipFile zip = new ZipFile(starfarerObfJar.toFile())) {
            ZipEntry entry = zip.getEntry("com/fs/starfarer/Version.class");
            if (entry == null) {
                System.getLogger(GameInstall.class.getName())
                        .log(System.Logger.Level.WARNING, "核心归档缺少 Version.class，无法识别游戏版本：{0}", starfarerObfJar);
                return "unknown";
            }
            try (var stream = zip.getInputStream(entry)) {
                return parseVersionFromClassBytes(stream.readAllBytes());
            }
        } catch (IOException e) {
            System.getLogger(GameInstall.class.getName())
                    .log(System.Logger.Level.WARNING, "无法从 {0} 读取游戏版本信息：{1}", starfarerObfJar, e.getMessage());
            return "unknown";
        }
    }

    static String parseVersionFromClassBytes(byte[] classBytes) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(classBytes))) {
            if (in.readInt() != 0xCAFEBABE) {
                System.getLogger(GameInstall.class.getName())
                        .log(System.Logger.Level.WARNING, "Version.class 魔数无效，无法识别游戏版本");
                return "unknown";
            }
            in.readUnsignedShort(); // minor
            in.readUnsignedShort(); // major
            int cpCount = in.readUnsignedShort();
            String fallback = null;
            for (int i = 1; i < cpCount; i++) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1 -> {
                        String utf = in.readUTF();
                        if (utf.startsWith("Starsector ") && !utf.endsWith("p")) {
                            String version = utf.substring("Starsector ".length()).trim();
                            if (!version.isEmpty() && Character.isDigit(version.charAt(0))) {
                                return version;
                            }
                        }
                        if (fallback == null && utf.startsWith("0.9") && utf.contains("RC")) {
                            fallback = utf.trim();
                        }
                    }
                    case 3, 4, 9, 10, 11, 12, 17, 18 -> in.skipBytes(4);
                    case 5, 6 -> {
                        in.skipBytes(8);
                        i++;
                    }
                    case 7, 8, 16, 19, 20 -> in.skipBytes(2);
                    case 15 -> in.skipBytes(3);
                    default -> throw new IOException("无法识别的常量池标记：" + tag);
                }
            }
            return fallback != null ? fallback : "unknown";
        }
    }

    List<Path> libraries(Path home) throws IOException {
        return libraries(home, null);
    }

    List<Path> libraries(Path home, RuntimeLibraryManifest manifest) throws IOException {
        var result = new ArrayList<Path>();
        for (String name : LIBRARIES) result.add(core.resolve(name));
        List<Path> managedGameLibs = manifest != null ? manifest.resolveGameLibJars(home) : null;
        result.add(serializer(home, System.getenv("SSO_XSTREAM"), managedGameLibs));
        if (managedGameLibs != null) {
            for (Path jar : managedGameLibs) {
                if (!isSerializerName(jar.getFileName().toString())) result.add(jar);
            }
        } else {
            Path gameLib = home.resolve("game-lib");
            if (Files.isDirectory(gameLib)) {
                for (Path jar : jars(gameLib)) {
                    if (!isSerializerName(jar.getFileName().toString())) result.add(jar);
                }
            }
        }
        return List.copyOf(result);
    }

    Path serializer(Path home, String override) throws IOException {
        return serializer(home, override, null);
    }

    private Path serializer(Path home, String override, List<Path> managedGameLibs) throws IOException {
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
        if (managedGameLibs != null) {
            candidates = managedGameLibs.stream()
                    .filter(p -> isSerializerName(p.getFileName().toString()))
                    .sorted()
                    .toList();
        } else if (Files.isDirectory(gameLib)) {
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
