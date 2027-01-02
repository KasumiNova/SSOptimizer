package github.kasuminova.ssoptimizer.common.loading.spec;

import com.fs.starfarer.loading.scripts.ScriptClassLoader;
import com.fs.starfarer.loading.scripts.ScriptStore;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.util.ResourceLoader;
import github.kasuminova.ssoptimizer.common.concurrent.StartupWorkers;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceIndex;
import net.minecraft.launchwrapper.LaunchClassLoader;
import org.apache.log4j.Logger;
import org.codehaus.janino.JavaSourceClassLoader;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jspecify.annotations.Nullable;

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

    private static final long   JANINO_WAIT_TIMEOUT_NS       = 30_000_000_000L;
    private static final String DEFAULT_RULE_COMMAND_PACKAGE = "com.fs.starfarer.api.impl.campaign.rulecmd";

    private static final String CLASS_SUFFIX = ".class";

    private static final RuleCommandClassResolver DEFAULT = new RuleCommandClassResolver();

    private final Object snapshotLock = new Object();

    private volatile @Nullable Snapshot snapshot;

    public RuleCommandClassResolver() {
    }

    /**
     * 在规则并行解析开始前由调用线程（如 SpecDag）触发，提前等待脚本加载器并并行扫描类路径归档建立命令索引快照。
     */
    public static void warmUpFromSettings() {
        final JSONObject settings = StarfarerSettings.getSettingsJSON();
        if (settings == null) {
            return;
        }
        final List<String> packages = readConfiguredCommandPackages(settings);
        final JavaSourceClassLoader sourceLoader = awaitJaninoClassLoader();
        final ClassLoader compiledLoader = resolveCompiledLoader(sourceLoader);
        final Snapshot current = DEFAULT.snapshot;
        if (current == null || !current.matches(compiledLoader, packages)) {
            DEFAULT.ensureSnapshot(compiledLoader, packages);
        }
    }

    public static String resolveGameCommand(final String command, final List<String> commandPackages) {
        final JavaSourceClassLoader sourceLoader = awaitJaninoClassLoader();
        final ClassLoader compiledLoader = resolveCompiledLoader(sourceLoader);
        return DEFAULT.resolve(command, commandPackages, compiledLoader, sourceLoader,
                RuleCommandClassResolver::resourceSourceExists);
    }

    private static @Nullable ClassLoader resolveCompiledLoader(final @Nullable JavaSourceClassLoader sourceLoader) {
        if (sourceLoader != null) {
            final ClassLoader parent = sourceLoader.getParent();
            return parent != null ? parent : sourceLoader;
        }
        return ScriptStore.getScriptClassLoader();
    }

    private static List<String> readConfiguredCommandPackages(final JSONObject settings) {
        try {
            final JSONArray arr = settings.getJSONArray("ruleCommandPackages");
            final List<String> packages = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                packages.add(arr.getString(i));
            }
            return packages;
        } catch (final JSONException e) {
            LOGGER.warn("[SSOptimizer] 读取 ruleCommandPackages 失败，改用默认命令包", e);
            return List.of(DEFAULT_RULE_COMMAND_PACKAGE);
        }
    }

    public String resolve(final @Nullable String command,
                          final @Nullable List<String> commandPackages,
                          final @Nullable ClassLoader compiledLoader,
                          final @Nullable ClassLoader sourceLoader,
                          final @Nullable Predicate<String> sourceExists) {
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

    private Snapshot ensureSnapshot(final @Nullable ClassLoader compiledLoader,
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
                                              final @Nullable ClassLoader compiledLoader,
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

    private static void cacheResolved(final Snapshot current, final @Nullable String command, final String fullName) {
        if (command != null) {
            current.resolvedCache.putIfAbsent(command, fullName);
        }
    }

    private static @Nullable String resolveFromIndex(final Snapshot current, final @Nullable String command) {
        final ClassLoader compiledLoader = current.compiledLoader;
        if (command == null || command.isEmpty() || compiledLoader == null) {
            return null;
        }
        final Object candidate = current.candidatesByCommand.get(command);
        if (candidate == null) {
            return null;
        }
        if (candidate instanceof Integer pkgIdx) {
            final String fullName = current.packages.get(pkgIdx) + "." + command;
            return tryLoadClass(fullName, compiledLoader) ? fullName : null;
        }
        final int[] indices = (int[]) candidate;
        for (final int pkgIdx : indices) {
            final String fullName = current.packages.get(pkgIdx) + "." + command;
            if (tryLoadClass(fullName, compiledLoader)) {
                return fullName;
            }
        }
        return null;
    }

    private static @Nullable String resolveByClassLoaderScan(final Snapshot current,
                                                             final @Nullable String command,
                                                             final ClassLoader loader) {
        for (final int pkgIdx : current.uniquePackageIndices) {
            final String fullName = current.packages.get(pkgIdx) + "." + command;
            if (tryLoadClass(fullName, loader)) {
                return fullName;
            }
        }
        return null;
    }

    private static @Nullable String resolveFromSourceLoader(final Snapshot current,
                                                            final @Nullable String command,
                                                            final ClassLoader sourceLoader,
                                                            final @Nullable Predicate<String> sourceExists) {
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

    private static boolean tryLoadClass(final String fullName, final @Nullable ClassLoader loader) {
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

    private static RuntimeException notFoundException(final @Nullable String command, final List<String> packages) {
        final StringBuilder tried = new StringBuilder();
        for (final String pkg : packages) {
            tried.append(pkg).append('\n');
        }
        return new RuntimeException("Command [" + command + "] not found in packages:\n" + tried);
    }

    private static Snapshot buildSnapshot(final @Nullable ClassLoader compiledLoader, final List<String> requestedPackages) {
        final List<String> packages = new ArrayList<>(requestedPackages);
        final String[] slashPrefixes = new String[packages.size()];
        final Map<String, Integer> packageDirToFirstIndex = new HashMap<>(packages.size() * 2);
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
            }
        }
        final int[] uniquePackageIndices = Arrays.copyOf(uniqueIndicesBuf, uniqueCount);

        final Map<String, Object> candidatesByCommand = new HashMap<>();
        boolean indexComplete = true;
        boolean hasOpaqueLoader = false;
        int sourceCount = 0;

        if (compiledLoader != null && uniqueCount > 0) {
            final PackageTrie packageTrie = PackageTrie.build(slashPrefixes, uniquePackageIndices);
            final List<String> topLevelPackageDirs = collectTopLevelPackageDirs(packageDirToFirstIndex);
            final SourceCollection collected = collectClasspathSources(compiledLoader);
            hasOpaqueLoader = collected.hasOpaqueLoader;
            indexComplete = collected.allUrlsResolved;
            sourceCount = collected.sourceCount;

            final List<Path> sourcePaths = new ArrayList<>(collected.paths);
            if (sourcePaths.size() > 1 && !StartupWorkers.isStartupWorkerThread()) {
                final List<SourceScanTask> tasks = new ArrayList<>(sourcePaths.size());
                for (int i = 0; i < sourcePaths.size(); i++) {
                    tasks.add(new SourceScanTask(sourcePaths.get(i)));
                }
                StartupWorkers.forEachBounded(
                        tasks,
                        StartupWorkers.defaultParallelism(),
                        SpecLoadScheduler::isCurrentTaskAborted,
                        task -> scanSingleSource(task, packageTrie, topLevelPackageDirs)
                );
                if (SpecLoadScheduler.isCurrentTaskAborted()) {
                    throw new SpecLoadScheduler.TaskAbortedException(
                            "Spec loading aborted while indexing rule command archives"
                    );
                }
                for (int i = 0; i < tasks.size(); i++) {
                    final SourceScanTask task = tasks.get(i);
                    if (!task.complete) {
                        indexComplete = false;
                    }
                    if (!task.partialCandidates.isEmpty()) {
                        mergeCandidates(candidatesByCommand, task.partialCandidates);
                    }
                }
            } else {
                for (int i = 0; i < sourcePaths.size(); i++) {
                    if (!scanPathInto(sourcePaths.get(i), packageTrie, topLevelPackageDirs, candidatesByCommand)) {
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

    private static List<String> collectTopLevelPackageDirs(final Map<String, Integer> packageDirToFirstIndex) {
        final List<String> result = new ArrayList<>(packageDirToFirstIndex.size());
        for (final String slashDir : packageDirToFirstIndex.keySet()) {
            if (!hasIndexedAncestorDir(slashDir, packageDirToFirstIndex)) {
                result.add(slashDir);
            }
        }
        return result;
    }

    private static void scanSingleSource(final SourceScanTask task,
                                         final PackageTrie packageTrie,
                                         final List<String> topLevelPackageDirs) {
        task.complete = scanPathInto(task.path, packageTrie, topLevelPackageDirs, task.partialCandidates);
    }

    private static boolean scanPathInto(final Path sourcePath,
                                        final PackageTrie packageTrie,
                                        final List<String> topLevelPackageDirs,
                                        final Map<String, Object> candidatesByCommand) {
        if (Files.isDirectory(sourcePath)) {
            return indexDirectory(sourcePath, packageTrie, topLevelPackageDirs, candidatesByCommand);
        }
        if (Files.isRegularFile(sourcePath)) {
            return indexArchive(sourcePath, packageTrie, candidatesByCommand);
        }
        return true;
    }

    private static boolean indexArchive(final Path archivePath,
                                        final PackageTrie packageTrie,
                                        final Map<String, Object> candidatesByCommand) {
        try (ZipFile zip = new ZipFile(archivePath.toFile())) {
            final Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                final ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                final String name = entry.getName();
                if (!name.endsWith(CLASS_SUFFIX)) {
                    continue;
                }
                packageTrie.indexClassEntry(name, candidatesByCommand);
            }
            return true;
        } catch (final IOException e) {
            LOGGER.warn("[SSOptimizer] 无法扫描规则命令归档: " + archivePath, e);
            return false;
        }
    }

    private static boolean indexDirectory(final Path rootDir,
                                          final PackageTrie packageTrie,
                                          final List<String> topLevelPackageDirs,
                                          final Map<String, Object> candidatesByCommand) {
        boolean complete = true;
        for (int i = 0; i < topLevelPackageDirs.size(); i++) {
            final String slashDir = topLevelPackageDirs.get(i);
            final Path pkgDir = rootDir.resolve(slashDir);
            if (!Files.isDirectory(pkgDir)) {
                continue;
            }
            try (Stream<Path> stream = Files.walk(pkgDir)) {
                stream.filter(Files::isRegularFile).forEach(file -> {
                    final String fileName = file.getFileName().toString();
                    if (!fileName.endsWith(CLASS_SUFFIX)) {
                        return;
                    }
                    final String rel = rootDir.relativize(file).toString().replace(File.separatorChar, '/');
                    packageTrie.indexClassEntry(rel, candidatesByCommand);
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

    private static boolean isAnonymousOrLocalClass(final String entryName, final int noExtEnd) {
        int idx = entryName.indexOf('$');
        while (idx >= 0 && idx + 1 < noExtEnd) {
            final char next = entryName.charAt(idx + 1);
            if (next >= '0' && next <= '9') {
                return true;
            }
            idx = entryName.indexOf('$', idx + 1);
        }
        return false;
    }

    private static void mergeCandidates(final Map<String, Object> target, final Map<String, Object> partial) {
        for (final Map.Entry<String, Object> entry : partial.entrySet()) {
            final String commandName = entry.getKey();
            final Object value = entry.getValue();
            if (value instanceof Integer pkgIdx) {
                recordCandidate(target, commandName, pkgIdx);
            } else {
                final int[] indices = (int[]) value;
                for (final int pkgIdx : indices) {
                    recordCandidate(target, commandName, pkgIdx);
                }
            }
        }
    }

    static void recordCandidate(final Map<String, Object> candidatesByCommand,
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
            final int[] pair = first < pkgIdx ? new int[] {first, pkgIdx} : new int[] {pkgIdx, first};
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
                count += countClasspathEntries(System.getProperty("java.class.path", ""));
            }
        }
        return count;
    }

    private static int countClasspathEntries(final String classpath) {
        if (classpath.isEmpty()) {
            return 0;
        }
        final char sep = File.pathSeparatorChar;
        final int len = classpath.length();
        int count = 0;
        int start = 0;
        for (int i = 0; i < len; i++) {
            if (classpath.charAt(i) == sep) {
                if (i > start) {
                    count++;
                }
                start = i + 1;
            }
        }
        if (len > start) {
            count++;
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

    static @Nullable Path toLocalPath(final @Nullable URL url) {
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

    private static @Nullable JavaSourceClassLoader awaitJaninoClassLoader() {
        if (SpecLoadScheduler.isCurrentTaskAborted()) {
            throw new SpecLoadScheduler.TaskAbortedException("Spec loading aborted while resolving rule command");
        }
        final JavaSourceClassLoader loader = ScriptStore.getJaninoClassLoader();
        if (loader != null || ScriptStore.getScriptClassLoader() == null) {
            return loader;
        }
        // 并行加载阶段 Rules.loadRules 可能早于 ScriptStore 完成 sourceClassLoader 初始化。
        final DeferredScriptLoadCoordinator.SourceLoaderWaitResult waitResult = DeferredScriptLoadCoordinator.awaitSourceLoaderReady(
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

    private static final class SourceScanTask {

        final Path path;
        boolean    complete = true;

        final Map<String, Object> partialCandidates = new HashMap<>();

        SourceScanTask(final Path path) {
            this.path = path;
        }

    }

    /**
     * 压缩前缀树，按包目录前缀零分配过滤不相关的 class 条目。
     */
    static final class PackageTrie {

        private static final Node[] EMPTY_CHILDREN = new Node[0];
        private static final char[] EMPTY_CHARS    = new char[0];

        private final Node root;

        private PackageTrie(final Node root) {
            this.root = root;
        }

        static PackageTrie build(final String[] slashPrefixes, final int[] uniquePackageIndices) {
            final BuilderNode rootBuilder = new BuilderNode("", -1);
            for (final int pkgIdx : uniquePackageIndices) {
                final String prefix = slashPrefixes[pkgIdx];
                if (prefix != null && !prefix.isEmpty()) {
                    insert(rootBuilder, prefix, pkgIdx);
                }
            }
            return new PackageTrie(freeze(rootBuilder));
        }

        private static void insert(final BuilderNode node, final String remaining, final int pkgIdx) {
            final char first = remaining.charAt(0);
            for (int i = 0; i < node.children.size(); i++) {
                final BuilderNode child = node.children.get(i);
                if (child.edge.charAt(0) != first) {
                    continue;
                }
                final int common = commonPrefixLength(child.edge, remaining);
                if (common == child.edge.length()) {
                    if (common == remaining.length()) {
                        if (child.packageIndex < 0) {
                            child.packageIndex = pkgIdx;
                        }
                        return;
                    }
                    insert(child, remaining.substring(common), pkgIdx);
                    return;
                }
                final BuilderNode split = new BuilderNode(child.edge.substring(0, common), -1);
                child.edge = child.edge.substring(common);
                split.children.add(child);
                if (common == remaining.length()) {
                    split.packageIndex = pkgIdx;
                } else {
                    split.children.add(new BuilderNode(remaining.substring(common), pkgIdx));
                }
                node.children.set(i, split);
                return;
            }
            node.children.add(new BuilderNode(remaining, pkgIdx));
        }

        private static int commonPrefixLength(final String a, final String b) {
            final int limit = Math.min(a.length(), b.length());
            int i = 0;
            while (i < limit && a.charAt(i) == b.charAt(i)) {
                i++;
            }
            return i;
        }

        private static Node freeze(final BuilderNode builder) {
            final int size = builder.children.size();
            if (size == 0) {
                return new Node(builder.edge, builder.packageIndex, EMPTY_CHARS, EMPTY_CHILDREN);
            }
            builder.children.sort((left, right) -> Character.compare(left.edge.charAt(0), right.edge.charAt(0)));
            final char[] firstChars = new char[size];
            final Node[] frozen = new Node[size];
            for (int i = 0; i < size; i++) {
                final BuilderNode child = builder.children.get(i);
                firstChars[i] = child.edge.charAt(0);
                frozen[i] = freeze(child);
            }
            return new Node(builder.edge, builder.packageIndex, firstChars, frozen);
        }

        void indexClassEntry(final String entryName, final Map<String, Object> candidatesByCommand) {
            final int noExtEnd = entryName.length() - CLASS_SUFFIX.length();
            if (noExtEnd <= 0) {
                return;
            }

            Node current = root;
            int pos = 0;
            boolean checkedAnonymous = false;

            while (pos < noExtEnd && current.childFirstChars.length > 0) {
                final Node child = current.findChild(entryName.charAt(pos));
                if (child == null) {
                    return;
                }
                final String edge = child.edge;
                final int edgeLen = edge.length();
                if (pos + edgeLen > noExtEnd || !entryName.regionMatches(pos, edge, 0, edgeLen)) {
                    return;
                }
                pos += edgeLen;
                current = child;

                if (current.packageIndex >= 0 && pos < noExtEnd) {
                    if (!checkedAnonymous) {
                        if (isAnonymousOrLocalClass(entryName, noExtEnd)) {
                            return;
                        }
                        checkedAnonymous = true;
                    }
                    final String rawName = entryName.substring(pos, noExtEnd);
                    final String commandName = rawName.indexOf('/') < 0 ? rawName : rawName.replace('/', '.');
                    recordCandidate(candidatesByCommand, commandName, current.packageIndex);
                }
            }
        }

        private static final class BuilderNode {

            String                  edge;
            int                     packageIndex;
            final List<BuilderNode> children = new ArrayList<>(4);

            BuilderNode(final String edge, final int packageIndex) {
                this.edge = edge;
                this.packageIndex = packageIndex;
            }

        }

        private static final class Node {

            final String edge;
            final int    packageIndex;
            final char[] childFirstChars;
            final Node[] children;

            Node(final String edge, final int packageIndex, final char[] childFirstChars, final Node[] children) {
                this.edge = edge;
                this.packageIndex = packageIndex;
                this.childFirstChars = childFirstChars;
                this.children = children;
            }

            @Nullable
            Node findChild(final char c) {
                final int len = childFirstChars.length;
                if (len <= 8) {
                    for (int i = 0; i < len; i++) {
                        if (childFirstChars[i] == c) {
                            return children[i];
                        }
                    }
                    return null;
                }
                int lo = 0;
                int hi = len - 1;
                while (lo <= hi) {
                    final int mid = (lo + hi) >>> 1;
                    final char mc = childFirstChars[mid];
                    if (mc < c) {
                        lo = mid + 1;
                    } else if (mc > c) {
                        hi = mid - 1;
                    } else {
                        return children[mid];
                    }
                }
                return null;
            }

        }

    }

    private static final class SourceCollection {

        final LinkedHashSet<Path> paths;

        final boolean allUrlsResolved;
        final boolean hasOpaqueLoader;
        final int     sourceCount;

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

        final @Nullable ClassLoader compiledLoader;

        final List<String> packages;
        final String[]     packageSlashPrefixes;
        final int[]        uniquePackageIndices;

        final Map<String, Object> candidatesByCommand;

        final boolean indexComplete;
        final boolean hasOpaqueLoader;
        final int     sourceCount;

        final ConcurrentHashMap<String, String> resolvedCache = new ConcurrentHashMap<>();

        Snapshot(final @Nullable ClassLoader compiledLoader,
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

        boolean matches(final @Nullable ClassLoader loader, final List<String> requested) {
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
