package github.kasuminova.ssoptimizer.common.loading.resource;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.util.concurrent.VtWorkers;
import org.apache.log4j.Logger;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * 资源目录索引与启动期小文件预读缓存。
 * 索引内部仅保存相对路径与紧凑元数据，按需构造 {@link File}；预读字节缓存可在启动加载完成后通过
 * {@link #releasePrefetchCache()} 整体释放，索引构建失败的根目录回退直接文件访问。
 */
public final class ResourceIndex {
    private static final Logger LOGGER = Logger.getLogger(ResourceIndex.class);

    private static final long   PREFETCH_FILE_MAX_BYTES = 1L << 20;
    private static final String PREFETCH_PREFIX         = "data/";

    private static final ThreadLocal<LookupPath> LAST_PATH = new ThreadLocal<>();
    private static volatile State state = new State();

    private static final class State {
        final ConcurrentMap<String, RootSnapshot> roots = new ConcurrentHashMap<>();
        final AtomicLong prefetchedBytes = new AtomicLong();
        volatile boolean prefetchReleased;
    }

    private static final class LookupPath {
        final String input;
        final String normalized;
        String lowercase;

        LookupPath(final String input) {
            this.input = input;
            this.normalized = normalize(input);
        }

        String lowercase() {
            if (lowercase == null) {
                lowercase = normalized.toLowerCase(Locale.ROOT);
            }
            return lowercase;
        }
    }

    /** 紧凑目录项，目录以 {@code size == -1L} 表示，避免为全仓每个文件常驻冗余 {@link File} 与完整路径字符串。 */
    private static final class IndexedNode {
        final String relPath;
        final long lastModified;
        final long size;

        IndexedNode(final String relPath, final long lastModified, final long size) {
            this.relPath = relPath;
            this.lastModified = lastModified;
            this.size = size;
        }

        boolean isDirectory() {
            return size < 0L;
        }

        long fileSize() {
            return size < 0L ? 0L : size;
        }

        File toFile(final File rootDir) {
            return new File(rootDir, relPath);
        }

        Entry toEntry(final File rootDir) {
            return new Entry(relPath, toFile(rootDir), isDirectory(), lastModified, fileSize());
        }
    }

    private ResourceIndex() {
    }

    public static boolean isEnabled() {
        return true;
    }

    public static InputStream open(final File root, final String relPath) throws IOException {
        return openDirectory(root.getPath(), relPath);
    }

    public static InputStream openDirectory(final String root, final String relPath) throws IOException {
        final State current = state;
        final LookupPath path = lookupPath(relPath);
        final RootSnapshot snapshot = snapshot(current, root);
        if (snapshot == null) {
            final Entry direct = directEntry(new File(root), path.normalized);
            if (direct == null || direct.directory()) {
                return null;
            }
            return new BufferedInputStream(new FileInputStream(direct.file()));
        }

        final IndexedNode node = snapshot.lookup(path);
        if (node == null || node.isDirectory()) {
            return null;
        }

        final ConcurrentMap<String, byte[]> prefetched = snapshot.prefetched;
        if (prefetched != null) {
            final byte[] cached = prefetched.get(node.relPath);
            if (cached != null) {
                return new ByteArrayInputStream(cached);
            }
        }
        return new BufferedInputStream(new FileInputStream(node.toFile(snapshot.rootDir)));
    }

    public static File file(final File root, final String relPath) {
        final State current = state;
        final LookupPath path = lookupPath(relPath);
        final RootSnapshot snapshot = snapshot(current, root.getPath());
        if (snapshot == null) {
            final Entry direct = directEntry(root, path.normalized);
            return direct == null ? null : direct.file();
        }
        final IndexedNode node = snapshot.lookup(path);
        return node == null ? null : node.toFile(snapshot.rootDir);
    }

    public static long lastModified(final File root, final String relPath) {
        final State current = state;
        final LookupPath path = lookupPath(relPath);
        final RootSnapshot snapshot = snapshot(current, root.getPath());
        if (snapshot == null) {
            final Entry direct = directEntry(root, path.normalized);
            return direct == null ? 0L : direct.lastModified();
        }
        final IndexedNode node = snapshot.lookup(path);
        return node == null ? 0L : node.lastModified;
    }

    public static boolean exists(final File root, final String relPath) {
        final State current = state;
        final LookupPath path = lookupPath(relPath);
        final RootSnapshot snapshot = snapshot(current, root.getPath());
        if (snapshot == null) {
            return directEntry(root, path.normalized) != null;
        }
        return snapshot.lookup(path) != null;
    }

    public static List<Entry> children(final File root, final String relDir) {
        final RootSnapshot snapshot = snapshot(state, root.getPath());
        if (snapshot == null) {
            return directChildren(root, relDir);
        }
        return snapshot.children(normalize(relDir));
    }

    public static void warmupAsync(final Collection<File> roots) {
        final State current = state;
        for (final File root : roots) {
            if (root == null) {
                continue;
            }
            submitBackground("snapshot warmup " + root.getAbsolutePath(), () -> snapshot(current, root.getPath()));
        }
    }

    /**
     * 释放全部启动期预读文件字节缓存并阻止后台预读任务继续回填。
     * 目录路径索引保持有效，后续打开文件直接回退文件系统流。
     */
    public static void releasePrefetchCache() {
        final State current = state;
        final long releasedBytes;
        synchronized (current.prefetchedBytes) {
            current.prefetchReleased = true;
            releasedBytes = current.prefetchedBytes.getAndSet(0L);
            for (final RootSnapshot snapshot : current.roots.values()) {
                snapshot.releasePrefetch();
            }
        }
        if (releasedBytes > 0L) {
            LOGGER.debug("[SSOptimizer] Released ResourceIndex prefetch cache: " + (releasedBytes >> 20) + "MB");
        }
    }

    public record Entry(String relPath, File file, boolean directory, long lastModified, long size) {
    }

    static void clear() {
        state = new State();
    }

    static long prefetchedBytesForTests() {
        return state.prefetchedBytes.get();
    }

    static int lowercaseIndexSizeForTests(final File root) {
        final RootSnapshot snapshot = snapshot(state, root.getPath());
        return snapshot == null ? 0 : snapshot.lowercaseEntries.size();
    }

    static String normalize(final String relPath) {
        if (relPath == null || relPath.isEmpty()) {
            return "";
        }
        if (relPath.charAt(0) != '/' && relPath.charAt(relPath.length() - 1) != '/'
                && relPath.indexOf('\\') < 0 && !relPath.contains("//")
                && !relPath.startsWith(".") && !relPath.contains("/.")) {
            return relPath;
        }
        // 保留逃出根目录的 .. 段，使其与索引中的根内路径区分。
        final String[] segments = relPath.replace('\\', '/').split("/");
        final List<String> stack = new ArrayList<>(segments.length);
        for (final String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                final int last = stack.size() - 1;
                if (last >= 0 && !"..".equals(stack.get(last))) {
                    stack.remove(last);
                } else {
                    stack.add(segment);
                }
                continue;
            }
            stack.add(segment);
        }
        return String.join("/", stack);
    }

    private static LookupPath lookupPath(final String relPath) {
        LookupPath path = LAST_PATH.get();
        if (path == null || path.input != relPath) {
            path = new LookupPath(relPath);
            LAST_PATH.set(path);
        }
        return path;
    }

    private static RootSnapshot snapshot(final State current, final String root) {
        RootSnapshot result = current.roots.get(root);
        if (result == null) {
            final File file = new File(root);
            final String absolute = file.getAbsolutePath();
            result = current.roots.computeIfAbsent(absolute, key -> {
                try {
                    final RootSnapshot snapshot = build(file);
                    if (snapshot != RootSnapshot.UNINDEXED && !current.prefetchReleased) {
                        schedulePrefetch(current, snapshot);
                    }
                    return snapshot;
                } catch (UncheckedIOException | SecurityException error) {
                    LOGGER.error("无法索引资源目录 " + absolute, error);
                    return RootSnapshot.UNINDEXED;
                }
            });
            if (!absolute.equals(root)) {
                current.roots.putIfAbsent(root, result);
            }
        }
        return result == RootSnapshot.UNINDEXED ? null : result;
    }

    private static RootSnapshot build(final File root) {
        final Path rootPath = root.toPath();
        if (!Files.isDirectory(rootPath)) {
            return RootSnapshot.UNINDEXED;
        }

        final Map<String, IndexedNode> entries = new HashMap<>(256);
        final Map<String, List<IndexedNode>> rawChildren = new HashMap<>(64);
        try (Stream<Path> stream = Files.walk(rootPath)) {
            stream.forEach(path -> {
                if (path.equals(rootPath)) {
                    return;
                }
                final String rel = normalize(rootPath.relativize(path).toString());
                final boolean directory = Files.isDirectory(path);
                long lastModified = 0L;
                long size = directory ? -1L : 0L;
                try {
                    lastModified = Files.getLastModifiedTime(path).toMillis();
                    if (!directory) {
                        size = Files.size(path);
                    }
                } catch (final IOException e) {
                    LOGGER.warn("[SSOptimizer] Failed to stat " + path + ": " + e.getMessage());
                }
                final IndexedNode node = new IndexedNode(rel, lastModified, size);
                entries.put(rel, node);
                final int slash = rel.lastIndexOf('/');
                rawChildren.computeIfAbsent(slash < 0 ? "" : rel.substring(0, slash), ignored -> new ArrayList<>(8))
                        .add(node);
            });
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }

        final Map<String, IndexedNode[]> compactChildren = HashMap.newHashMap(rawChildren.size());
        for (final Map.Entry<String, List<IndexedNode>> childEntry : rawChildren.entrySet()) {
            final IndexedNode[] arr = childEntry.getValue().toArray(new IndexedNode[0]);
            Arrays.sort(arr, Comparator.comparing(node -> node.relPath));
            compactChildren.put(childEntry.getKey(), arr);
        }

        return new RootSnapshot(root.getAbsoluteFile(), entries, compactChildren);
    }

    private static void schedulePrefetch(final State current, final RootSnapshot snapshot) {
        final long budget = ((long) SsoConfig.getInt(SsoConfigSchema.LOADING_SPEC_PREFETCH_MB)) << 20;
        if (budget <= 0 || current.prefetchReleased) {
            return;
        }

        final List<IndexedNode> eligible = new ArrayList<>();
        for (final IndexedNode node : snapshot.entries()) {
            if (!node.isDirectory()
                    && node.size > 0L
                    && node.size <= PREFETCH_FILE_MAX_BYTES
                    && node.relPath.startsWith(PREFETCH_PREFIX)) {
                eligible.add(node);
            }
        }
        if (eligible.isEmpty()) {
            return;
        }

        submitBackground("prefetch " + eligible.size() + " entries", () -> {
            for (final IndexedNode node : eligible) {
                if (state != current || current.prefetchReleased) {
                    return;
                }
                final long remaining = budget - current.prefetchedBytes.get();
                if (remaining < node.size) {
                    LOGGER.debug("[SSOptimizer] Resource prefetch budget exhausted at "
                            + (current.prefetchedBytes.get() >> 20) + "MB, skipping the rest");
                    return;
                }
                try {
                    final byte[] bytes = Files.readAllBytes(node.toFile(snapshot.rootDir).toPath());
                    synchronized (current.prefetchedBytes) {
                        if (state != current || current.prefetchReleased) {
                            return;
                        }
                        if (bytes.length <= budget - current.prefetchedBytes.get()) {
                            final ConcurrentMap<String, byte[]> map = snapshot.getOrCreatePrefetched();
                            if (map.putIfAbsent(node.relPath, bytes) == null) {
                                current.prefetchedBytes.addAndGet(bytes.length);
                            }
                        }
                    }
                } catch (final IOException e) {
                    LOGGER.warn("[SSOptimizer] Failed to prefetch " + node.relPath + ": " + e.getMessage());
                }
            }
        });
    }

    private static void submitBackground(final String description, final Runnable task) {
        VtWorkers.submit(() -> {
            try {
                task.run();
            } catch (final RuntimeException | Error e) {
                LOGGER.error("[SSOptimizer] ResourceIndex background task failed: " + description, e);
                throw e;
            }
        });
    }

    private static Entry directEntry(final File root, final String relPath) {
        final File file = new File(root, relPath);
        if (!file.exists()) {
            return null;
        }
        final boolean directory = file.isDirectory();
        return new Entry(relPath, file, directory, file.lastModified(), directory ? 0L : file.length());
    }

    private static List<Entry> directChildren(final File root, final String relDir) {
        final String base = normalize(relDir);
        final File dir = base.isEmpty() ? root : new File(root, base);
        final File[] files = dir.listFiles();
        if (files == null) {
            return Collections.emptyList();
        }
        final List<Entry> result = new ArrayList<>(files.length);
        for (final File file : files) {
            final String rel = base.isEmpty() ? file.getName() : base + "/" + file.getName();
            final boolean directory = file.isDirectory();
            result.add(new Entry(rel, file, directory, file.lastModified(), directory ? 0L : file.length()));
        }
        return result;
    }

    private static final class RootSnapshot {
        private static final RootSnapshot UNINDEXED = new RootSnapshot(null, Map.of(), Map.of());

        private final File                           rootDir;
        private final Map<String, IndexedNode>       entries;
        private final Map<String, IndexedNode>       lowercaseEntries;
        private final Map<String, IndexedNode[]>     children;
        private volatile ConcurrentMap<String, byte[]> prefetched;

        private RootSnapshot(final File rootDir,
                             final Map<String, IndexedNode> entries,
                             final Map<String, IndexedNode[]> children) {
            this.rootDir = rootDir;
            this.entries = entries;
            this.children = children;
            Map<String, IndexedNode> mixedCase = null;
            for (final IndexedNode node : entries.values()) {
                final String lower = node.relPath.toLowerCase(Locale.ROOT);
                if (!lower.equals(node.relPath)) {
                    if (mixedCase == null) {
                        mixedCase = new HashMap<>(64);
                    }
                    mixedCase.putIfAbsent(lower, node);
                }
            }
            this.lowercaseEntries = mixedCase == null ? Map.of() : mixedCase;
        }

        private ConcurrentMap<String, byte[]> getOrCreatePrefetched() {
            ConcurrentMap<String, byte[]> map = this.prefetched;
            if (map == null) {
                map = new ConcurrentHashMap<>();
                this.prefetched = map;
            }
            return map;
        }

        private void releasePrefetch() {
            this.prefetched = null;
        }

        private IndexedNode lookup(final LookupPath path) {
            final IndexedNode exact = entries.get(path.normalized);
            if (exact != null) {
                return exact;
            }
            final String lower = path.lowercase();
            if (!lower.equals(path.normalized)) {
                final IndexedNode lowerExact = entries.get(lower);
                if (lowerExact != null) {
                    return lowerExact;
                }
            }
            return lowercaseEntries.isEmpty() ? null : lowercaseEntries.get(lower);
        }

        private List<Entry> children(final String relDir) {
            final IndexedNode[] nodes = children.get(relDir);
            if (nodes == null || nodes.length == 0) {
                return Collections.emptyList();
            }
            final List<Entry> result = new ArrayList<>(nodes.length);
            for (final IndexedNode node : nodes) {
                result.add(node.toEntry(rootDir));
            }
            return result;
        }

        private Collection<IndexedNode> entries() {
            return entries.values();
        }
    }
}
