package github.kasuminova.ssoptimizer.standalone.remap;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.Writer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipFile;

/** 将指定的 obf 输入转换到 named 命名空间，已声明为 named 的输入保留原件。 */
public final class ArchivePreparation {
    public static final String REMAP_ABI = "ssoptimizer-named-v1";
    private static final String CACHE_FORMAT = "layered-named-5/tiny-remapper-0.14.0/mapping-io-0.8.0/asm-9.10.1";

    private ArchivePreparation() {}

    public static Map<Path, Path> prepare(final Path cacheRoot, final Path mapping, final List<Path> games,
                                          final List<Path> mods, final List<Path> hierarchy) throws IOException {
        return prepare(cacheRoot, mapping, games, mods, hierarchy, Set.of());
    }

    /**
     * 游戏核心缓存仅依赖映射、核心归档与基础库；模组缓存按单归档内容及被前序归档屏蔽的类集合分别失效。
     */
    public static synchronized Map<Path, Path> prepare(final Path cacheRoot, final Path mapping, final List<Path> games,
                                                       final List<Path> mods, final List<Path> hierarchy,
                                                       final Set<Path> namedMods) throws IOException {
        final Path root = Files.createDirectories(cacheRoot.toAbsolutePath().normalize());
        final Path normalizedMapping = mapping.toAbsolutePath().normalize();
        final List<Path> normalizedGames = normalizePaths(games);
        final List<Path> normalizedMods = normalizePaths(mods);
        final List<Path> normalizedHierarchy = normalizePaths(hierarchy);
        final Set<Path> normalizedNamedMods = new HashSet<>();
        for (Path namedMod : namedMods) {
            normalizedNamedMods.add(namedMod.toAbsolutePath().normalize());
        }

        final var mounts = new LinkedHashMap<Path, Path>();
        for (Path path : normalizedGames) mounts.put(path, path);
        for (Path path : normalizedMods) mounts.put(path, path);

        final var gameSources = new ArrayList<ArchiveRemapper.Source>();
        final var namedGamePaths = new ArrayList<Path>();
        for (int i = 0; i < normalizedGames.size(); i++) {
            final Path path = normalizedGames.get(i);
            if (isNamedArchive(path, normalizedNamedMods)) {
                namedGamePaths.add(path);
            } else {
                gameSources.add(new ArchiveRemapper.Source(path, false, (i + 1) + ".jar"));
            }
        }

        final var modSources = new ArrayList<ArchiveRemapper.Source>();
        final var namedModPaths = new ArrayList<Path>();
        for (Path path : normalizedMods) {
            if (isNamedArchive(path, normalizedNamedMods)) {
                namedModPaths.add(path);
            } else {
                modSources.add(new ArchiveRemapper.Source(path, true, ""));
            }
        }

        if (gameSources.isEmpty() && modSources.isEmpty()) {
            return Collections.unmodifiableMap(mounts);
        }

        try (var channel = FileChannel.open(root.resolve("prepare.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var ignoredLock = channel.lock()) {
            final String gameKey = prepareGameLayer(root, normalizedMapping, normalizedGames, gameSources, namedGamePaths,
                    normalizedHierarchy, mounts);
            if (!modSources.isEmpty()) {
                prepareModLayer(root, gameKey, normalizedMapping, normalizedGames, namedGamePaths,
                        normalizedMods, modSources, namedModPaths, normalizedHierarchy, mounts);
            }
        }
        return Collections.unmodifiableMap(mounts);
    }

    /** 运行期按需准备单个 obf 模组，复用已有的游戏核心层与模组增量缓存。 */
    public static synchronized Path prepareSingleMod(final Path cacheRoot, final Path mapping, final List<Path> games,
                                                     final Path mod, final List<Path> otherMods,
                                                     final List<Path> hierarchy) throws IOException {
        return prepareSingleMod(cacheRoot, mapping, games, mod, otherMods, hierarchy, Set.of());
    }

    /** 运行期按需准备单个模组，允许显式传入已知为 named 的模组集合。 */
    public static synchronized Path prepareSingleMod(final Path cacheRoot, final Path mapping, final List<Path> games,
                                                     final Path mod, final List<Path> otherMods,
                                                     final List<Path> hierarchy, final Set<Path> namedMods) throws IOException {
        final var allMods = new ArrayList<Path>(otherMods.size() + 1);
        final Path target = mod.toAbsolutePath().normalize();
        for (Path other : otherMods) {
            final Path norm = other.toAbsolutePath().normalize();
            if (!norm.equals(target)) allMods.add(norm);
        }
        allMods.add(target);
        return prepare(cacheRoot, mapping, games, allMods, hierarchy, namedMods).get(target);
    }

    private static String prepareGameLayer(final Path root, final Path mapping, final List<Path> games,
                                           final List<ArchiveRemapper.Source> gameSources, final List<Path> namedGamePaths,
                                           final List<Path> hierarchy, final Map<Path, Path> mounts) throws IOException {
        final Path gameRoot = Files.createDirectories(root.resolve("game"));
        final Path indexFile = gameRoot.resolve("index.properties");
        final String statSignature = statSignature(mapping, hierarchy, games);
        final Properties index = readProperties(indexFile);
        String gameKey = null;
        if (statSignature.equals(index.getProperty("stat"))) {
            final String cachedKey = index.getProperty("key");
            if (cachedKey != null && gameLayerComplete(gameRoot.resolve(cachedKey), gameSources)) {
                gameKey = cachedKey;
            }
        }
        if (gameKey == null) {
            gameKey = computeGameKey(mapping, hierarchy, games, gameSources);
            final Path destination = gameRoot.resolve(gameKey);
            if (!gameSources.isEmpty() && !gameLayerComplete(destination, gameSources)) {
                final Path work = Files.createTempDirectory(gameRoot, "prepare-game-");
                try {
                    final Path output = Files.createDirectory(work.resolve("named"));
                    ArchiveRemapper.remap(mapping, gameSources, hierarchy, namedGamePaths, Map.of(), games, output);
                    replaceDirectory(output, destination);
                } finally {
                    deleteTree(work);
                }
            }
            index.setProperty("stat", statSignature);
            index.setProperty("key", gameKey);
            writeProperties(indexFile, index);
        }
        final Path destination = gameRoot.resolve(gameKey);
        for (var source : gameSources) {
            mounts.put(source.original(), destination.resolve(source.outputName()));
        }
        return gameKey;
    }

    private static void prepareModLayer(final Path root, final String gameKey, final Path mapping,
                                        final List<Path> games, final List<Path> namedGamePaths,
                                        final List<Path> mods, final List<ArchiveRemapper.Source> modSources,
                                        final List<Path> namedModPaths, final List<Path> hierarchy,
                                        final Map<Path, Path> mounts) throws IOException {
        final Path modRoot = Files.createDirectories(root.resolve("mods").resolve(gameKey.substring(0, 16)));
        final Path indexFile = modRoot.resolve("index.properties");
        final Properties index = readProperties(indexFile);

        final var allNamedSet = new HashSet<Path>(namedGamePaths.size() + namedModPaths.size());
        allNamedSet.addAll(namedGamePaths);
        allNamedSet.addAll(namedModPaths);
        final Map<Path, String> shadowHashes = computeShadowHashes(games, mods, hierarchy, allNamedSet);

        final List<ArchiveRemapper.Source> staleSources = new ArrayList<>();
        final Set<String> scheduledOutputNames = new HashSet<>();
        final Map<Path, String> newStats = new LinkedHashMap<>();
        final Map<Path, String> previousFiles = new LinkedHashMap<>();
        boolean indexDirty = false;

        for (var rawSource : modSources) {
            final Path original = rawSource.original();
            final String key = original.toString();
            final String shadow = shadowHashes.getOrDefault(original, "");
            final String stat = fileStat(original) + ":" + shadow;
            final String recorded = index.getProperty(key);
            if (recorded != null) {
                final int sep = recorded.lastIndexOf('|');
                if (sep > 0) {
                    final String recordedStat = recorded.substring(0, sep);
                    final String recordedFile = recorded.substring(sep + 1);
                    final Path cached = modRoot.resolve(recordedFile);
                    if (recordedStat.equals(stat) && Files.isRegularFile(cached)) {
                        mounts.put(original, cached);
                        continue;
                    }
                    previousFiles.put(original, recordedFile);
                }
            }
            final String contentHash = fileContentHash(original);
            final String keyHash16 = shadow.isEmpty()
                    ? contentHash.substring(0, 16)
                    : hashText(contentHash + "|" + shadow).substring(0, 16);
            final String fileName = safeFilePrefix(original) + "-" + keyHash16 + ".jar";
            final Path cached = modRoot.resolve(fileName);
            newStats.put(original, stat + "|" + fileName);
            indexDirty = true;
            mounts.put(original, cached);
            if (!Files.isRegularFile(cached) && scheduledOutputNames.add(fileName)) {
                staleSources.add(new ArchiveRemapper.Source(original, true, fileName));
            }
        }

        if (!staleSources.isEmpty()) {
            final var staleSet = new HashSet<Path>();
            for (var source : staleSources) staleSet.add(source.original());

            final var allOrder = new ArrayList<Path>(games.size() + mods.size());
            allOrder.addAll(games);
            allOrder.addAll(mods);

            final var allNamed = new ArrayList<Path>(allNamedSet);
            final var contextObfToNamed = new LinkedHashMap<Path, Path>();
            for (Path path : allOrder) {
                if (!staleSet.contains(path) && !allNamedSet.contains(path)) {
                    contextObfToNamed.put(path, mounts.get(path));
                }
            }

            final Path work = Files.createTempDirectory(modRoot, "prepare-mods-");
            try {
                final Path output = Files.createDirectory(work.resolve("named"));
                ArchiveRemapper.remap(mapping, staleSources, hierarchy, allNamed, contextObfToNamed, allOrder, output);
                for (var source : staleSources) {
                    moveReplace(output.resolve(source.outputName()), modRoot.resolve(source.outputName()));
                }
            } finally {
                deleteTree(work);
            }
        }

        if (indexDirty) {
            for (var entry : newStats.entrySet()) {
                index.setProperty(entry.getKey().toString(), entry.getValue());
            }
            writeProperties(indexFile, index);
            final Set<String> referenced = new HashSet<>();
            for (String value : index.stringPropertyNames()) {
                final String val = index.getProperty(value);
                final int sep = val.lastIndexOf('|');
                if (sep > 0) referenced.add(val.substring(sep + 1));
            }
            for (String oldFile : previousFiles.values()) {
                if (!referenced.contains(oldFile)) {
                    Files.deleteIfExists(modRoot.resolve(oldFile));
                }
            }
        }
    }

    // 仅扫描 ZIP 目录条目计算每个 obf 模组被前序归档屏蔽的类集合摘要；无同名类冲突时摘要为空字符串。
    private static Map<Path, String> computeShadowHashes(final List<Path> games, final List<Path> mods,
                                                         final List<Path> hierarchy, final Set<Path> namedSet) throws IOException {
        final Set<String> seenClasses = new HashSet<>();
        for (Path path : hierarchy) collectClassEntries(path, seenClasses);
        for (Path path : games) collectClassEntries(path, seenClasses);

        final Map<Path, String> result = new HashMap<>(mods.size());
        for (Path mod : mods) {
            if (namedSet.contains(mod)) {
                collectClassEntries(mod, seenClasses);
                continue;
            }
            final TreeSet<String> shadowed = new TreeSet<>();
            try (ZipFile zip = new ZipFile(mod.toFile())) {
                final boolean multi = ArchiveEntries.multiRelease(zip);
                for (var it = zip.entries(); it.hasMoreElements();) {
                    final String name = it.nextElement().getName();
                    if (!name.endsWith(".class") || !ArchiveEntries.visible(name, multi) || ModuleMetadata.isDescriptor(name)) {
                        continue;
                    }
                    final String className = ArchiveEntries.className(name);
                    if (!seenClasses.add(className)) {
                        shadowed.add(className);
                    }
                }
            }
            if (!shadowed.isEmpty()) {
                final MessageDigest digest = Digests.sha256();
                for (String cls : shadowed) Digests.text(digest, cls);
                result.put(mod, HexFormat.of().formatHex(digest.digest()).substring(0, 16));
            }
        }
        return result;
    }

    private static void collectClassEntries(final Path archive, final Set<String> target) throws IOException {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            final boolean multi = ArchiveEntries.multiRelease(zip);
            for (var it = zip.entries(); it.hasMoreElements();) {
                final String name = it.nextElement().getName();
                if (!name.endsWith(".class") || !ArchiveEntries.visible(name, multi) || ModuleMetadata.isDescriptor(name)) {
                    continue;
                }
                target.add(ArchiveEntries.className(name));
            }
        }
    }

    private static boolean gameLayerComplete(final Path destination, final List<ArchiveRemapper.Source> sources) {
        if (sources.isEmpty()) {
            return true;
        }
        if (!Files.isDirectory(destination)) {
            return false;
        }
        for (var source : sources) {
            if (!Files.isRegularFile(destination.resolve(source.outputName()))) {
                return false;
            }
        }
        return true;
    }

    private static String computeGameKey(final Path mapping, final List<Path> hierarchy, final List<Path> games,
                                         final List<ArchiveRemapper.Source> gameSources) throws IOException {
        final MessageDigest key = Digests.sha256();
        Digests.text(key, CACHE_FORMAT);
        Digests.text(key, Runtime.version().toString());
        fingerprint(key, mapping);
        Digests.text(key, "hierarchy:" + hierarchy.size());
        for (Path path : hierarchy) fingerprint(key, path);
        Digests.text(key, "games:" + games.size());
        for (Path path : games) fingerprint(key, path);
        for (var source : gameSources) {
            Digests.text(key, source.outputName());
        }
        return HexFormat.of().formatHex(key.digest());
    }

    private static String statSignature(final Path mapping, final List<Path> hierarchy, final List<Path> games) throws IOException {
        final MessageDigest digest = Digests.sha256();
        Digests.text(digest, CACHE_FORMAT);
        Digests.text(digest, Runtime.version().toString());
        Digests.text(digest, mapping + "|" + fileStat(mapping));
        Digests.text(digest, "h:" + hierarchy.size());
        for (Path path : hierarchy) Digests.text(digest, path + "|" + fileStat(path));
        Digests.text(digest, "g:" + games.size());
        for (Path path : games) Digests.text(digest, path + "|" + fileStat(path));
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String fileStat(final Path path) throws IOException {
        final BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
        return attrs.size() + ":" + attrs.lastModifiedTime().toMillis();
    }

    private static String fileContentHash(final Path path) throws IOException {
        final MessageDigest digest = Digests.sha256();
        try (InputStream input = Files.newInputStream(path);
             var out = new DigestOutputStream(OutputStream.nullOutputStream(), digest)) {
            input.transferTo(out);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String hashText(final String value) {
        final MessageDigest digest = Digests.sha256();
        Digests.text(digest, value);
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void fingerprint(final MessageDigest key, final Path path) throws IOException {
        Digests.text(key, path.toString());
        try (InputStream input = Files.newInputStream(path);
             var content = new DigestOutputStream(OutputStream.nullOutputStream(), Digests.sha256())) {
            input.transferTo(content);
            key.update(content.getMessageDigest().digest());
        }
    }

    private static boolean isNamedArchive(final Path path, final Set<Path> namedMods) throws IOException {
        return namedMods.contains(path) || "named".equals(ArchiveEntries.attributes(path).getValue(ArchiveEntries.NAMESPACE));
    }

    private static List<Path> normalizePaths(final List<Path> paths) {
        final var result = new ArrayList<Path>(paths.size());
        for (Path path : paths) result.add(path.toAbsolutePath().normalize());
        return result;
    }

    private static String safeFilePrefix(final Path path) {
        String name = path.getFileName().toString();
        if (name.endsWith(".jar")) name = name.substring(0, name.length() - 4);
        final String sanitized = name.replaceAll("[^A-Za-z0-9._-]", "_");
        return sanitized.isEmpty() ? "mod" : (sanitized.length() > 40 ? sanitized.substring(0, 40) : sanitized);
    }

    private static Properties readProperties(final Path file) throws IOException {
        final Properties props = new Properties();
        if (!Files.isRegularFile(file)) {
            return props;
        }
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            props.load(reader);
        }
        return props;
    }

    private static void writeProperties(final Path file, final Properties props) throws IOException {
        final Path tmp = Files.createTempFile(file.getParent(), "index-", ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                props.store(writer, null);
            }
            moveReplace(tmp, file);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void replaceDirectory(final Path source, final Path destination) throws IOException {
        Path backup = null;
        if (Files.exists(destination)) {
            backup = destination.resolveSibling(destination.getFileName() + ".old-" + System.nanoTime());
            moveReplace(destination, backup);
        }
        try {
            moveReplace(source, destination);
        } catch (IOException failure) {
            if (backup != null && Files.exists(backup) && !Files.exists(destination)) {
                try {
                    moveReplace(backup, destination);
                } catch (IOException restoreFailure) {
                    failure.addSuppressed(restoreFailure);
                }
            }
            throw failure;
        }
        if (backup != null) {
            deleteTree(backup);
        }
    }

    private static void moveReplace(final Path source, final Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteTree(final Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (var tree = Files.walk(root)) {
            for (Path path : tree.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
