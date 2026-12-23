package ssoptimizer.standalone.mods;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class SsoModCatalog {
    public static final String MANIFEST_FILE = "sso-mod.json";
    private static final System.Logger LOG = System.getLogger(SsoModCatalog.class.getName());

    public record DiscoveredMod(
            Path sourcePath,
            SsoModManifest manifest,
            List<Path> jarPaths,
            String invalidReason
    ) {
        public boolean isValid() {
            return manifest != null && invalidReason == null;
        }
    }

    private SsoModCatalog() {}

    public static List<DiscoveredMod> discover(final Path modsDir) throws IOException {
        if (modsDir == null || !Files.isDirectory(modsDir)) {
            return List.of();
        }
        final Path root = modsDir.toAbsolutePath().normalize();
        final List<Path> entries;
        try (var stream = Files.list(root)) {
            entries = stream.sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT))).toList();
        }

        final List<DiscoveredMod> discovered = new ArrayList<>();
        for (final Path entry : entries) {
            final String fileName = entry.getFileName().toString();
            if (fileName.startsWith(".")) {
                continue;
            }
            if (Files.isRegularFile(entry) && fileName.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                discovered.add(readFromJar(entry));
            } else if (Files.isDirectory(entry)) {
                final Path manifestPath = entry.resolve(MANIFEST_FILE);
                if (Files.isRegularFile(manifestPath)) {
                    discovered.add(readFromDirectory(entry, manifestPath));
                }
            }
        }
        return List.copyOf(discovered);
    }

    private static DiscoveredMod readFromJar(final Path jarPath) {
        final String jsonText;
        try (ZipFile zip = new ZipFile(jarPath.toFile(), StandardCharsets.UTF_8)) {
            final ZipEntry entry = zip.getEntry(MANIFEST_FILE);
            if (entry == null || entry.isDirectory()) {
                final String reason = "JAR 内缺少 " + MANIFEST_FILE;
                LOG.log(System.Logger.Level.WARNING, "跳过无效 SSO 模组归档 {0}: {1}", jarPath, reason);
                return new DiscoveredMod(jarPath, null, List.of(), reason);
            }
            try (InputStream in = zip.getInputStream(entry)) {
                jsonText = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (final IOException e) {
            final String reason = "无法读取归档: " + e.getMessage();
            LOG.log(System.Logger.Level.WARNING, "无法打开 SSO 模组归档 " + jarPath, e);
            return new DiscoveredMod(jarPath, null, List.of(), reason);
        }

        return switch (SsoModManifest.parse(jsonText)) {
            case SsoModManifest.Parsed parsed -> {
                if (!parsed.manifest().jars().isEmpty()) {
                    LOG.log(System.Logger.Level.WARNING,
                            "单 JAR 形态的 SSO 模组 {0} ({1}) 忽略清单中的 jars 字段",
                            parsed.manifest().id(), jarPath);
                }
                yield new DiscoveredMod(jarPath, parsed.manifest(), List.of(jarPath), null);
            }
            case SsoModManifest.Invalid invalid -> {
                LOG.log(System.Logger.Level.WARNING, "SSO 模组清单无效 {0}: {1}", jarPath, invalid.reason());
                yield new DiscoveredMod(jarPath, null, List.of(), invalid.reason());
            }
        };
    }

    private static DiscoveredMod readFromDirectory(final Path modDir, final Path manifestPath) {
        final String jsonText;
        try {
            jsonText = Files.readString(manifestPath, StandardCharsets.UTF_8);
        } catch (final IOException e) {
            final String reason = "无法读取 " + MANIFEST_FILE + ": " + e.getMessage();
            LOG.log(System.Logger.Level.WARNING, "无法读取 SSO 模组清单 " + manifestPath, e);
            return new DiscoveredMod(modDir, null, List.of(), reason);
        }

        return switch (SsoModManifest.parse(jsonText)) {
            case SsoModManifest.Invalid invalid -> {
                LOG.log(System.Logger.Level.WARNING, "SSO 模组清单无效 {0}: {1}", manifestPath, invalid.reason());
                yield new DiscoveredMod(modDir, null, List.of(), invalid.reason());
            }
            case SsoModManifest.Parsed parsed -> {
                final SsoModManifest manifest = parsed.manifest();
                final List<Path> resolvedJars = new ArrayList<>();
                final var seen = new LinkedHashSet<Path>();
                final List<String> declared = manifest.jars();
                final Path realModDir;
                try {
                    realModDir = modDir.toRealPath();
                } catch (final IOException e) {
                    LOG.log(System.Logger.Level.WARNING, "无法解析 SSO 模组真实目录路径: " + modDir, e);
                    yield new DiscoveredMod(modDir, null, List.of(), "无法解析模组目录路径: " + e.getMessage());
                }
                if (declared.isEmpty()) {
                    try (var files = Files.list(modDir)) {
                        files.filter(Files::isRegularFile)
                                .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                                .sorted()
                                .forEach(p -> {
                                    if (isInsideDirectory(realModDir, p) && seen.add(p)) {
                                        resolvedJars.add(p);
                                    }
                                });
                    } catch (final IOException e) {
                        LOG.log(System.Logger.Level.WARNING, "扫描 SSO 模组目录 JAR 失败: " + modDir, e);
                        yield new DiscoveredMod(modDir, null, List.of(), "扫描目录 JAR 失败: " + e.getMessage());
                    }
                } else {
                    for (final String rel : declared) {
                        final Path candidate = modDir.resolve(rel).normalize();
                        if (!candidate.startsWith(modDir)) {
                            final String reason = "声明的 jar 路径超出模组目录范围: " + rel;
                            LOG.log(System.Logger.Level.WARNING, "SSO 模组 {0} {1}", manifest.id(), reason);
                            yield new DiscoveredMod(modDir, null, List.of(), reason);
                        }
                        final Path resolved = resolveCaseInsensitiveFile(modDir, candidate);
                        if (resolved == null) {
                            final String reason = "声明的 jar 文件不存在: " + rel;
                            LOG.log(System.Logger.Level.WARNING, "SSO 模组 {0} {1}", manifest.id(), reason);
                            yield new DiscoveredMod(modDir, null, List.of(), reason);
                        }
                        if (!isInsideDirectory(realModDir, resolved)) {
                            final String reason = "声明的 jar 真实路径超出模组目录范围: " + rel;
                            LOG.log(System.Logger.Level.WARNING, "SSO 模组 {0} {1}", manifest.id(), reason);
                            yield new DiscoveredMod(modDir, null, List.of(), reason);
                        }
                        if (seen.add(resolved)) {
                            resolvedJars.add(resolved);
                        }
                    }
                }
                if (resolvedJars.isEmpty()) {
                    final String reason = "模组目录中未找到任何 JAR 文件";
                    LOG.log(System.Logger.Level.WARNING, "SSO 模组 {0} ({1}) {2}", manifest.id(), modDir, reason);
                    yield new DiscoveredMod(modDir, null, List.of(), reason);
                }
                yield new DiscoveredMod(modDir, manifest, List.copyOf(resolvedJars), null);
            }
        };
    }

    private static boolean isInsideDirectory(final Path realDir, final Path file) {
        try {
            return file.toRealPath().startsWith(realDir);
        } catch (final IOException e) {
            LOG.log(System.Logger.Level.WARNING, "无法解析 SSO 模组文件真实路径: " + file, e);
            return false;
        }
    }

    private static Path resolveCaseInsensitiveFile(final Path root, final Path target) {
        if (Files.isRegularFile(target)) {
            return target;
        }
        Path current = root;
        for (final Path part : root.relativize(target)) {
            final String name = part.toString();
            final Path exact = current.resolve(name);
            if (Files.exists(exact, LinkOption.NOFOLLOW_LINKS)) {
                current = exact;
                continue;
            }
            if (!Files.isDirectory(current)) {
                return null;
            }
            final String folded = name.toLowerCase(Locale.ROOT);
            try (var entries = Files.list(current)) {
                final List<Path> matches = entries
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).equals(folded))
                        .sorted()
                        .toList();
                if (matches.isEmpty()) {
                    return null;
                }
                current = matches.getFirst();
            } catch (final IOException e) {
                LOG.log(System.Logger.Level.WARNING, "查找 SSO 模组路径失败: " + current, e);
                return null;
            }
        }
        return Files.isRegularFile(current) ? current : null;
    }
}
