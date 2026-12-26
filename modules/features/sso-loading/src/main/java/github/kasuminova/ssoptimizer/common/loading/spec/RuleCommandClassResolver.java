package github.kasuminova.ssoptimizer.common.loading.spec;

import com.fs.starfarer.loading.scripts.ScriptClassLoader;
import com.fs.starfarer.loading.scripts.ScriptStore;
import com.fs.util.ResourceLoader;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceIndex;
import net.minecraft.launchwrapper.LaunchClassLoader;
import org.apache.log4j.Logger;
import org.codehaus.janino.JavaSourceClassLoader;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class RuleCommandClassResolver {
    private static final Logger LOGGER = Logger.getLogger(RuleCommandClassResolver.class);

    private static final long JANINO_WAIT_TIMEOUT_NS = 30_000_000_000L;

    private static final RuleCommandClassResolver DEFAULT = new RuleCommandClassResolver();

    private final Object snapshotLock = new Object();
    private volatile Snapshot snapshot;

    public RuleCommandClassResolver() {
    }

    public static String resolveGameCommand(final String command, final List<String> commandPackages) {
        final JavaSourceClassLoader sourceLoader = awaitJaninoClassLoader();
        final ClassLoader compiledLoader;
        if (sourceLoader != null) {
            final ClassLoader parent = sourceLoader.getParent();
            compiledLoader = parent != null ? parent : sourceLoader;
        } else {
            compiledLoader = ScriptStore.getScriptClassLoader();
        }
        return DEFAULT.resolve(command, commandPackages, compiledLoader, sourceLoader,
                RuleCommandClassResolver::resourceSourceExists);
    }

    public String resolve(final String command,
                          final List<String> commandPackages,
                          final ClassLoader compiledLoader,
                          final ClassLoader sourceLoader,
                          final Predicate<String> sourceExists) {
        final List<String> packages = commandPackages == null ? List.of() : commandPackages;
        Snapshot current = this.snapshot;
        if (current == null || !current.matches(compiledLoader, packages)) {
            current = ensureSnapshot(compiledLoader, packages);
        }

        if (command != null) {
            final String cached = current.resolvedCache.get(command);
            if (cached != null) {
                return cached;
            }
        }

        String resolved = resolveFromIndex(current, command);
        if (resolved != null) {
            cacheResolved(current, command, resolved);
            return resolved;
        }

        if (compiledLoader != null && countLoaderSources(compiledLoader) != current.sourceCount) {
            current = rebuildSnapshotIfCurrent(current, compiledLoader, packages);
            if (command != null) {
                final String cached = current.resolvedCache.get(command);
                if (cached != null) {
                    return cached;
                }
            }
            resolved = resolveFromIndex(current, command);
            if (resolved != null) {
                cacheResolved(current, command, resolved);
                return resolved;
            }
        }

        if (compiledLoader != null && (current.hasOpaqueLoader || !current.indexComplete)) {
            resolved = resolveByClassLoaderScan(current, command, compiledLoader);
            if (resolved != null) {
                cacheResolved(current, command, resolved);
                return resolved;
            }
        }

        if (sourceLoader != null) {
            resolved = resolveFromSourceLoader(current, command, sourceLoader, sourceExists);
            if (resolved != null) {
                cacheResolved(current, command, resolved);
                return resolved;
            }
        }

        throw notFoundException(command, current.packages);
    }

    private Snapshot ensureSnapshot(final ClassLoader compiledLoader,
                                    final List<String> requestedPackages) {
        synchronized (snapshotLock) {
            final Snapshot existing = this.snapshot;
            if (existing != null && existing.matches(compiledLoader, requestedPackages)) {
                return existing;
            }
            final Snapshot built = buildSnapshot(compiledLoader, requestedPackages);
            this.snapshot = built;
            return built;
        }
    }

    private Snapshot rebuildSnapshotIfCurrent(final Snapshot expected,
                                              final ClassLoader compiledLoader,
                                              final List<String> requestedPackages) {
        synchronized (snapshotLock) {
            final Snapshot existing = this.snapshot;
            if (existing != expected && existing != null && existing.matches(compiledLoader, requestedPackages)) {
                return existing;
            }
            final Snapshot built = buildSnapshot(compiledLoader, requestedPackages);
            this.snapshot = built;
            return built;
        }
    }

    private static void cacheResolved(final Snapshot current, final String command, final String fullName) {
        if (command != null) {
            current.resolvedCache.putIfAbsent(command, fullName);
        }
    }

    private static String resolveFromIndex(final Snapshot current, final String command) {
        if (command == null || command.isEmpty() || current.compiledLoader == null) {
            return null;
        }
        final Object candidate = current.candidatesByCommand.get(command);
        if (candidate == null) {
            return null;
        }
        if (candidate instanceof Integer pkgIdx) {
            final String fullName = current.packages.get(pkgIdx) + "." + command;
            return tryLoadClass(fullName, current.compiledLoader) ? fullName : null;
        }
        final int[] indices = (int[]) candidate;
        for (final int pkgIdx : indices) {
            final String fullName = current.packages.get(pkgIdx) + "." + command;
            if (tryLoadClass(fullName, current.compiledLoader)) {
                return fullName;
            }
        }
        return null;
    }

    private static String resolveByClassLoaderScan(final Snapshot current,
                                                   final String command,
                                                   final ClassLoader loader) {
        for (final int pkgIdx : current.uniquePackageIndices) {
            final String fullName = current.packages.get(pkgIdx) + "." + command;
            if (tryLoadClass(fullName, loader)) {
                return fullName;
            }
        }
        return null;
    }

    private static String resolveFromSourceLoader(final Snapshot current,
                                                  final String command,
                                                  final ClassLoader sourceLoader,
                                                  final Predicate<String> sourceExists) {
        if (command == null || command.isEmpty()) {
            return null;
        }
        if (sourceExists != null) {
            final String commandSourceSuffix = command.replace('.', '/') + ".java";
            for (final int pkgIdx : current.uniquePackageIndices) {
                final String sourceRelPath = current.packageSlashPrefixes[pkgIdx] + commandSourceSuffix;
                if (!sourceExists.test(sourceRelPath)) {
                    continue;
                }
                final String fullName = current.packages.get(pkgIdx) + "." + command;
                if (tryLoadClass(fullName, sourceLoader)) {
                    return fullName;
                }
            }
            return null;
        }
        if (sourceLoader == current.compiledLoader) {
            return null;
        }
        return resolveByClassLoaderScan(current, command, sourceLoader);
    }

    private static boolean tryLoadClass(final String fullName, final ClassLoader loader) {
        if (loader == null) {
            return false;
        }
        try {
            Class.forName(fullName, false, loader);
            return true;
        } catch (final ClassNotFoundException | RuntimeException e) {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[SSOptimizer] 规则命令类加载未命中: " + fullName + " (" + e.getClass().getSimpleName() + ")");
            }
            return false;
        } catch (final LinkageError e) {
            LOGGER.warn("[SSOptimizer] 加载规则命令类发生链接错误: " + fullName, e);
            return false;
        }
    }

    private static RuntimeException notFoundException(final String command, final List<String> packages) {
        final StringBuilder tried = new StringBuilder();
        for (final String pkg : packages) {
            tried.append(pkg).append('\n');
        }
        return new RuntimeException("Command [" + command + "] not found in packages:\n" + tried);
    }

    private static Snapshot buildSnapshot(final ClassLoader compiledLoader, final List<String> requestedPackages) {
        final List<String> packages = new ArrayList<>(requestedPackages);
        final String[] slashPrefixes = new String[packages.size()];
        final Map<String, Integer> packageDirToFirstIndex = new HashMap<>(packages.size() * 2);
        final Set<String> validFirstSegments = new HashSet<>();
        final int[] uniqueIndicesBuf = new int[packages.size()];
        int uniqueCount = 0;

        for (int i = 0; i < packages.size(); i++) {
            final String pkg = packages.get(i);
            if (pkg == null || pkg.isEmpty()) {
                slashPrefixes[i] = "";
                continue;
            }
            final String slashDir = pkg.replace('.', '/');
            slashPrefixes[i] = slashDir + "/";
            if (packageDirToFirstIndex.putIfAbsent(slashDir, i) == null) {
                uniqueIndicesBuf[uniqueCount++] = i;
                final int firstSlash = slashDir.indexOf('/');
                validFirstSegments.add(firstSlash < 0 ? slashDir : slashDir.substring(0, firstSlash));
            }
        }
        final int[] uniquePackageIndices = Arrays.copyOf(uniqueIndicesBuf, uniqueCount);

        final Map<String, Object> candidatesByCommand = new HashMap<>();
        boolean indexComplete = true;
        boolean hasOpaqueLoader = false;
        int sourceCount = 0;

        if (compiledLoader != null && uniqueCount > 0) {
            final SourceCollection collected = collectClasspathSources(compiledLoader);
            hasOpaqueLoader = collected.hasOpaqueLoader;
            indexComplete = collected.allUrlsResolved;
            sourceCount = collected.sourceCount;

            for (final Path sourcePath : collected.paths) {
                if (Files.isDirectory(sourcePath)) {
                    if (!indexDirectory(sourcePath, packageDirToFirstIndex, validFirstSegments, candidatesByCommand)) {
                        indexComplete = false;
                    }
                } else if (Files.isRegularFile(sourcePath)) {
                    if (!indexArchive(sourcePath, packageDirToFirstIndex, validFirstSegments, candidatesByCommand)) {
                        indexComplete = false;
                    }
                }
            }
        }

        return new Snapshot(
                compiledLoader,
                Collections.unmodifiableList(packages),
                slashPrefixes,
                uniquePackageIndices,
                candidatesByCommand,
                indexComplete,
                hasOpaqueLoader,
                sourceCount
        );
    }

    private static boolean indexArchive(final Path archivePath,
                                        final Map<String, Integer> packageDirToFirstIndex,
                                        final Set<String> validFirstSegments,
                                        final Map<String, Object> candidatesByCommand) {
        try (ZipFile zip = new ZipFile(archivePath.toFile())) {
            final Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                final ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                final String name = entry.getName();
                if (!name.endsWith(".class")) {
                    continue;
                }
                indexClassEntry(name, packageDirToFirstIndex, validFirstSegments, candidatesByCommand);
            }
            return true;
        } catch (final IOException e) {
            LOGGER.warn("[SSOptimizer] 无法扫描规则命令归档: " + archivePath, e);
            return false;
        }
    }

    private static boolean indexDirectory(final Path rootDir,
                                          final Map<String, Integer> packageDirToFirstIndex,
                                          final Set<String> validFirstSegments,
                                          final Map<String, Object> candidatesByCommand) {
        boolean complete = true;
        for (final String slashDir : packageDirToFirstIndex.keySet()) {
            if (hasIndexedAncestorDir(slashDir, packageDirToFirstIndex)) {
                continue;
            }
            final Path pkgDir = rootDir.resolve(slashDir);
            if (!Files.isDirectory(pkgDir)) {
                continue;
            }
            try (Stream<Path> stream = Files.walk(pkgDir)) {
                stream.filter(Files::isRegularFile).forEach(file -> {
                    final String fileName = file.getFileName().toString();
                    if (!fileName.endsWith(".class")) {
                        return;
                    }
                    final String rel = rootDir.relativize(file).toString().replace(File.separatorChar, '/');
                    indexClassEntry(rel, packageDirToFirstIndex, validFirstSegments, candidatesByCommand);
                });
            } catch (final IOException e) {
                LOGGER.warn("[SSOptimizer] 无法扫描规则命令目录: " + pkgDir, e);
                complete = false;
            }
        }
        return complete;
    }

    private static boolean hasIndexedAncestorDir(final String slashDir,
                                                 final Map<String, Integer> packageDirToFirstIndex) {
        int slash = slashDir.lastIndexOf('/');
        while (slash > 0) {
            if (packageDirToFirstIndex.containsKey(slashDir.substring(0, slash))) {
                return true;
            }
            slash = slashDir.lastIndexOf('/', slash - 1);
        }
        return false;
    }

    private static void indexClassEntry(final String entryName,
                                        final Map<String, Integer> packageDirToFirstIndex,
                                        final Set<String> validFirstSegments,
                                        final Map<String, Object> candidatesByCommand) {
        final int firstSlash = entryName.indexOf('/');
        if (firstSlash <= 0) {
            return;
        }
        if (!validFirstSegments.contains(entryName.substring(0, firstSlash))) {
            return;
        }
        final String noExt = entryName.substring(0, entryName.length() - ".class".length());
        if (isAnonymousOrLocalClass(noExt)) {
            return;
        }

        int slash = noExt.lastIndexOf('/');
        while (slash > 0) {
            final Integer pkgIdx = packageDirToFirstIndex.get(noExt.substring(0, slash));
            if (pkgIdx != null) {
                final String commandName = noExt.substring(slash + 1).replace('/', '.');
                recordCandidate(candidatesByCommand, commandName, pkgIdx);
            }
            slash = noExt.lastIndexOf('/', slash - 1);
        }
    }

    private static boolean isAnonymousOrLocalClass(final String noExt) {
        int idx = noExt.indexOf('$');
        while (idx >= 0 && idx + 1 < noExt.length()) {
            final char next = noExt.charAt(idx + 1);
            if (next >= '0' && next <= '9') {
                return true;
            }
            idx = noExt.indexOf('$', idx + 1);
        }
        return false;
    }

    private static void recordCandidate(final Map<String, Object> candidatesByCommand,
                                        final String commandName,
                                        final int pkgIdx) {
        final Object existing = candidatesByCommand.get(commandName);
        if (existing == null) {
            candidatesByCommand.put(commandName, pkgIdx);
            return;
        }
        if (existing instanceof Integer firstIdx) {
            final int first = firstIdx;
            if (first == pkgIdx) {
                return;
            }
            final int[] pair = first < pkgIdx ? new int[]{first, pkgIdx} : new int[]{pkgIdx, first};
            candidatesByCommand.put(commandName, pair);
            return;
        }
        final int[] current = (int[]) existing;
        final int pos = Arrays.binarySearch(current, pkgIdx);
        if (pos >= 0) {
            return;
        }
        final int insertAt = -(pos + 1);
        final int[] expanded = new int[current.length + 1];
        System.arraycopy(current, 0, expanded, 0, insertAt);
        expanded[insertAt] = pkgIdx;
        System.arraycopy(current, insertAt, expanded, insertAt + 1, current.length - insertAt);
        candidatesByCommand.put(commandName, expanded);
    }

    private static SourceCollection collectClasspathSources(final ClassLoader startLoader) {
        final LinkedHashSet<Path> paths = new LinkedHashSet<>();
        boolean allUrlsResolved = true;
        boolean hasOpaqueLoader = false;
        int sourceCount = 0;

        final ClassLoader systemLoader = ClassLoader.getSystemClassLoader();
        final ClassLoader platformLoader = ClassLoader.getPlatformClassLoader();

        for (ClassLoader loader = startLoader; loader != null; loader = loader.getParent()) {
            boolean recognized = false;

            if (loader instanceof LaunchClassLoader launchLoader) {
                final List<URL> launchUrls = launchLoader.getSources();
                if (launchUrls != null) {
                    final List<URL> snapshotUrls = List.copyOf(launchUrls);
                    sourceCount += snapshotUrls.size();
                    for (final URL url : snapshotUrls) {
                        if (!addUrlPath(paths, url)) {
                            allUrlsResolved = false;
                        }
                    }
                }
                recognized = true;
            }

            if (loader instanceof URLClassLoader urlClassLoader) {
                final URL[] urls = urlClassLoader.getURLs();
                sourceCount += urls.length;
                for (final URL url : urls) {
                    if (!addUrlPath(paths, url)) {
                        allUrlsResolved = false;
                    }
                }
                recognized = true;
            } else if (loader instanceof ScriptClassLoader || loader == platformLoader) {
                recognized = true;
            } else if (loader == systemLoader) {
                final String classpath = System.getProperty("java.class.path", "");
                if (!classpath.isEmpty()) {
                    for (final String entry : classpath.split(File.pathSeparator)) {
                        if (!entry.isEmpty()) {
                            paths.add(Path.of(entry).toAbsolutePath().normalize());
                            sourceCount++;
                        }
                    }
                }
                recognized = true;
            }

            if (!recognized) {
                hasOpaqueLoader = true;
            }
        }

        return new SourceCollection(paths, allUrlsResolved, hasOpaqueLoader, sourceCount);
    }

    private static int countLoaderSources(final ClassLoader startLoader) {
        int count = 0;
        final ClassLoader systemLoader = ClassLoader.getSystemClassLoader();
        for (ClassLoader loader = startLoader; loader != null; loader = loader.getParent()) {
            if (loader instanceof LaunchClassLoader launchLoader) {
                final List<URL> launchUrls = launchLoader.getSources();
                if (launchUrls != null) {
                    count += launchUrls.size();
                }
            }
            if (loader instanceof URLClassLoader urlClassLoader) {
                count += urlClassLoader.getURLs().length;
            } else if (loader == systemLoader) {
                final String classpath = System.getProperty("java.class.path", "");
                if (!classpath.isEmpty()) {
                    for (final String entry : classpath.split(File.pathSeparator)) {
                        if (!entry.isEmpty()) {
                            count++;
                        }
                    }
                }
            }
        }
        return count;
    }

    private static boolean addUrlPath(final Set<Path> paths, final URL url) {
        final Path path = toLocalPath(url);
        if (path == null) {
            return false;
        }
        paths.add(path);
        return true;
    }

    static Path toLocalPath(final URL url) {
        if (url == null) {
            return null;
        }
        final String protocol = url.getProtocol();
        if ("file".equals(protocol)) {
            try {
                return Path.of(url.toURI()).toAbsolutePath().normalize();
            } catch (final URISyntaxException | IllegalArgumentException e) {
                LOGGER.debug("[SSOptimizer] 无法解析 file 类路径 URL: " + url, e);
                return null;
            }
        }
        if ("jar".equals(protocol)) {
            final String file = url.getFile();
            final int sep = file.indexOf("!/");
            final String inner = sep >= 0 ? file.substring(0, sep) : file;
            try {
                final URI innerUri = URI.create(inner);
                if ("file".equals(innerUri.getScheme())) {
                    return Path.of(innerUri).toAbsolutePath().normalize();
                }
            } catch (final IllegalArgumentException e) {
                LOGGER.debug("[SSOptimizer] 无法解析 jar 类路径 URL: " + url, e);
            }
        }
        return null;
    }

    private static JavaSourceClassLoader awaitJaninoClassLoader() {
        if (SpecLoadScheduler.isCurrentTaskAborted()) {
            throw new SpecLoadScheduler.TaskAbortedException("Spec loading aborted while resolving rule command");
        }
        final JavaSourceClassLoader loader = ScriptStore.getJaninoClassLoader();
        if (loader != null || ScriptStore.getScriptClassLoader() == null) {
            return loader;
        }
        // 并行加载阶段 Rules.loadRules 可能早于 ScriptStore 完成 sourceClassLoader 初始化。
        final DeferredScriptLoadCoordinator.SourceLoaderWaitResult waitResult =
                DeferredScriptLoadCoordinator.awaitSourceLoaderReady(
                        JANINO_WAIT_TIMEOUT_NS,
                        () -> ScriptStore.getJaninoClassLoader() != null,
                        ScriptStore::isFinishedLoading,
                        SpecLoadScheduler::isCurrentTaskAborted
                );
        return switch (waitResult) {
            case DeferredScriptLoadCoordinator.SourceLoaderWaitResult.Ready() -> ScriptStore.getJaninoClassLoader();
            case DeferredScriptLoadCoordinator.SourceLoaderWaitResult.Failed(final RuntimeException failure) -> {
                LOGGER.error("[SSOptimizer] ScriptStore 脚本加载已失败，终止规则命令解析并抛出根因异常", failure);
                throw failure;
            }
            case DeferredScriptLoadCoordinator.SourceLoaderWaitResult.Aborted() ->
                    throw new SpecLoadScheduler.TaskAbortedException("Spec loading aborted while awaiting ScriptStore.sourceClassLoader");
            case DeferredScriptLoadCoordinator.SourceLoaderWaitResult.FinishedWithoutLoader() -> {
                LOGGER.debug("[SSOptimizer] ScriptStore 加载已结束但未生成 sourceClassLoader，回退至 ScriptClassLoader");
                yield null;
            }
            case DeferredScriptLoadCoordinator.SourceLoaderWaitResult.TimedOut(final boolean firstTimeoutInSession) -> {
                if (firstTimeoutInSession) {
                    LOGGER.warn("[SSOptimizer] 等待 ScriptStore.sourceClassLoader 初始化超时，本轮后续规则解析将直接回退至 ScriptClassLoader");
                }
                yield null;
            }
        };
    }

    private static boolean resourceSourceExists(final String relPath) {
        final ResourceLoader loader = ResourceLoader.getInstance();
        if (loader == null) {
            return false;
        }
        final List<ResourceLoader.ResourceSpec> specs = loader.getResourceSpecs();
        if (specs == null || specs.isEmpty()) {
            return false;
        }
        for (int i = 0; i < specs.size(); i++) {
            final ResourceLoader.ResourceSpec spec = specs.get(i);
            if (spec == null || spec.type == null) {
                continue;
            }
            if (spec.type == ResourceLoader.ResourceType.DIRECTORY && spec.path != null) {
                if (ResourceIndex.existsDirectory(spec.path, relPath)) {
                    return true;
                }
            } else if (spec.type == ResourceLoader.ResourceType.ABSOLUTE_AND_CWD) {
                if (new File(relPath).exists()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final class SourceCollection {
        final LinkedHashSet<Path> paths;
        final boolean allUrlsResolved;
        final boolean hasOpaqueLoader;
        final int sourceCount;

        SourceCollection(final LinkedHashSet<Path> paths,
                         final boolean allUrlsResolved,
                         final boolean hasOpaqueLoader,
                         final int sourceCount) {
            this.paths = paths;
            this.allUrlsResolved = allUrlsResolved;
            this.hasOpaqueLoader = hasOpaqueLoader;
            this.sourceCount = sourceCount;
        }
    }

    private static final class Snapshot {
        final ClassLoader compiledLoader;
        final List<String> packages;
        final String[] packageSlashPrefixes;
        final int[] uniquePackageIndices;
        final Map<String, Object> candidatesByCommand;
        final boolean indexComplete;
        final boolean hasOpaqueLoader;
        final int sourceCount;
        final ConcurrentHashMap<String, String> resolvedCache = new ConcurrentHashMap<>();

        Snapshot(final ClassLoader compiledLoader,
                 final List<String> packages,
                 final String[] packageSlashPrefixes,
                 final int[] uniquePackageIndices,
                 final Map<String, Object> candidatesByCommand,
                 final boolean indexComplete,
                 final boolean hasOpaqueLoader,
                 final int sourceCount) {
            this.compiledLoader = compiledLoader;
            this.packages = packages;
            this.packageSlashPrefixes = packageSlashPrefixes;
            this.uniquePackageIndices = uniquePackageIndices;
            this.candidatesByCommand = candidatesByCommand;
            this.indexComplete = indexComplete;
            this.hasOpaqueLoader = hasOpaqueLoader;
            this.sourceCount = sourceCount;
        }

        boolean matches(final ClassLoader loader, final List<String> requested) {
            if (this.compiledLoader != loader || this.packages.size() != requested.size()) {
                return false;
            }
            for (int i = 0; i < this.packages.size(); i++) {
                if (!Objects.equals(this.packages.get(i), requested.get(i))) {
                    return false;
                }
            }
            return true;
        }
    }
}
