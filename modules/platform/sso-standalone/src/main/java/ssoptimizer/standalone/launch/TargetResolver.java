package ssoptimizer.standalone.launch;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

final class TargetResolver {

    private static final String MAPPING_SUFFIX = ".tiny.gz";
    private static final String HOST_OBF_JAR   = "sso-host-standalone-obf.jar";
    private static final String PAYLOAD_JAR    = "payload.jar";

    private static final String COMPILER_DIRECTIVES_FILE = "compiler-directives.json";

    private TargetResolver() {
    }

    static TargetBundle resolveDev(Path home, String profile) throws IOException {
        Path mappingsDir = home.resolve("mappings").normalize();
        if (!isValidProfileName(profile)) {
            throw unsupported("dev", profile, availableDevVersions(mappingsDir));
        }
        Path mapping = mappingsDir.resolve(profile + MAPPING_SUFFIX).normalize();
        if (!mappingsDir.equals(mapping.getParent()) || !Files.isRegularFile(mapping)) {
            throw unsupported("dev", profile, availableDevVersions(mappingsDir));
        }
        return new TargetBundle(home.resolve(PAYLOAD_JAR), null, mapping, null);
    }

    static TargetBundle resolveObf(Path home, String profile) throws IOException {
        Path targetsDir = home.resolve("targets").normalize();
        if (!isValidProfileName(profile)) {
            throw unsupported("obf", profile, availableObfVersions(targetsDir));
        }
        Path targetDir = targetsDir.resolve(profile).normalize();
        Path host = targetDir.resolve(HOST_OBF_JAR);
        if (!targetsDir.equals(targetDir.getParent()) || !Files.isRegularFile(host)) {
            throw unsupported("obf", profile, availableObfVersions(targetsDir));
        }
        Path payload = targetDir.resolve(PAYLOAD_JAR);
        Path compilerDirectives = targetDir.resolve(COMPILER_DIRECTIVES_FILE);
        if (!Files.isRegularFile(compilerDirectives)) {
            throw new IOException("缺少版本对应的编译器指令文件：" + compilerDirectives + "；请重新部署 SSOptimizer");
        }
        return new TargetBundle(payload, host, null, compilerDirectives);
    }

    static boolean isValidProfileName(@Nullable String profile) {
        if (profile == null || profile.isBlank() || "unknown".equals(profile) || ".".equals(profile)) {
            return false;
        }
        if (profile.contains("/") || profile.contains("\\") || profile.contains("..")) {
            return false;
        }
        return true;
    }

    static List<String> availableDevVersions(Path mappingsDir) throws IOException {
        if (!Files.isDirectory(mappingsDir)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(mappingsDir)) {
            return entries.filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(MAPPING_SUFFIX) && !name.equals("game-full.tiny.gz"))
                    .map(name -> name.substring(0, name.length() - MAPPING_SUFFIX.length()))
                    .sorted()
                    .toList();
        }
    }

    static List<String> availableObfVersions(Path targetsDir) throws IOException {
        if (!Files.isDirectory(targetsDir)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(targetsDir)) {
            return entries.filter(Files::isDirectory)
                    .filter(dir -> Files.isRegularFile(dir.resolve(HOST_OBF_JAR)))
                    .map(dir -> dir.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    private static IOException unsupported(String flavor, @Nullable String profile, List<String> available) {
        String detected = (profile == null || profile.isBlank()) ? "unknown" : profile;
        String supported = available.isEmpty() ? "（发行包内未找到任何可用版本目录）" : String.join(", ", available);
        return new IOException("当前 SSOptimizer (" + flavor + ") 不支持游戏版本 " + detected + "；本发行包支持的版本：" + supported);
    }

}
