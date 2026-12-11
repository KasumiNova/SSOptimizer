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
 * 资源根快照与预读内容仅在 clear 后失效；索引构建失败的根目录回退直接文件访问。
 */
public final class ResourceIndex {
    private static final Logger LOGGER = Logger.getLogger(ResourceIndex.class);

    public static final  String DISABLE_PROPERTY             = "ssoptimizer.disable.resourceindex";
    public static final  String PREFETCH_BUDGET_MB_PROPERTY  = "ssoptimizer.spec.prefetch.mb";
    private static final long   DEFAULT_PREFETCH_BUDGET_MB   = 512L;
    private static final long   PREFETCH_FILE_MAX_BYTES      = 1L << 20;
    private static final String PREFETCH_PREFIX              = "data/";

    private static final ThreadLocal<LookupPath> LAST_PATH = new ThreadLocal<>();
    private static volatile State state = new State();

    private static final class State {
        final ConcurrentMap<String, RootSnapshot> roots = new ConcurrentHashMap<>();
        final ConcurrentMap<File, byte[]> prefetched = new ConcurrentHashMap<>();
        final AtomicLong prefetchedBytes = new AtomicLong();
    }

    private static final class LookupPath {
        final String input;
        final String normalized;
        String lowercase;

        LookupPath(String input) {
            this.input = input;
            this.normalized = normalize(input);
        }

        String lowercase() {
            if (lowercase == null) lowercase = normalized.toLowerCase(Locale.ROOT);
            return lowercase;
        }
    }

    private ResourceIndex() {
    }

    public static boolean isEnabled() {
        return !Boolean.getBoolean(DISABLE_PROPERTY);
    }

    public static InputStream open(final File root, final String relPath) throws IOException {
        return openDirectory(root.getPath(), relPath);
    }

    public static InputStream openDirectory(final String root, final String relPath) throws IOException {
        final State current = state;
        final Entry entry = lookup(current, root, relPath);
        if (entry == null || entry.directory()) {
            return null;
        }

        final byte[] prefetched = current.prefetched.get(entry.file());
        if (prefetched != null) {
            return new ByteArrayInputStream(prefetched);
        }
        return new BufferedInputStream(new FileInputStream(entry.file()));
    }

    public static File file(final File root, final String relPath) {
        final Entry entry = lookup(state, root.getPath(), relPath);
        return entry == null ? null : entry.file();
    }

    public static long lastModified(final File root, final String relPath) {
        final Entry entry = lookup(state, root.getPath(), relPath);
        return entry == null ? 0L : entry.lastModified();
    }

    public static boolean exists(final File root, final String relPath) {
        return lookup(state, root.getPath(), relPath) != null;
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

    public record Entry(String relPath, File file, boolean directory, long lastModified, long size) {
    }

    static void clear() {
        state = new State();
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

    private static Entry lookup(final State current, final String root, final String relPath) {
        LookupPath path = LAST_PATH.get();
        if (path == null || path.input != relPath) {
            path = new LookupPath(relPath);
            LAST_PATH.set(path);
        }
        final RootSnapshot indexed = snapshot(current, root);
        return indexed == null ? directEntry(new File(root), path.normalized) : indexed.lookup(path);
    }

    private static RootSnapshot snapshot(final State current, final String root) {
        RootSnapshot result = current.roots.get(root);
        if (result == null) {
            final File file = new File(root);
            final String absolute = file.getAbsolutePath();
            result = current.roots.computeIfAbsent(absolute, key -> {
                try {
                    RootSnapshot snapshot = build(file);
                    if (snapshot != RootSnapshot.UNINDEXED) schedulePrefetch(current, snapshot);
                    return snapshot;
                } catch (UncheckedIOException | SecurityException error) {
                    LOGGER.error("无法索引资源目录 " + absolute, error);
                    return RootSnapshot.UNINDEXED;
                }
            });
            if (!absolute.equals(root)) current.roots.putIfAbsent(root, result);
        }
        return result == RootSnapshot.UNINDEXED ? null : result;
    }

    private static RootSnapshot build(final File root) {
        final Path rootPath = root.toPath();
        if (!Files.isDirectory(rootPath)) {
            return RootSnapshot.UNINDEXED;
        }

        final Map<String, Entry> entries = new HashMap<>(4096);
        final Map<String, List<Entry>> children = new HashMap<>(1024);
        try (Stream<Path> stream = Files.walk(rootPath)) {
            stream.forEach(path -> {
                if (path.equals(rootPath)) {
                    return;
                }
                final String rel = normalize(rootPath.relativize(path).toString());
                final boolean directory = Files.isDirectory(path);
                long lastModified = 0L;
                long size = 0L;
                try {
                    lastModified = Files.getLastModifiedTime(path).toMillis();
                    if (!directory) {
                        size = Files.size(path);
                    }
                } catch (final IOException e) {
                    LOGGER.warn("[SSOptimizer] Failed to stat " + path + ": " + e.getMessage());
                }
                final Entry entry = new Entry(rel, path.toFile(), directory, lastModified, size);
                entries.put(rel, entry);
                final int slash = rel.lastIndexOf('/');
                children.computeIfAbsent(slash < 0 ? "" : rel.substring(0, slash), ignored -> new ArrayList<>())
                        .add(entry);
            });
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }

        for (final List<Entry> childList : children.values()) {
            childList.sort(Comparator.comparing(Entry::relPath));
        }

        return new RootSnapshot(entries, children);
    }
    private static void schedulePrefetch(final State current, final RootSnapshot snapshot) {
        final long budget = ((long) SsoConfig.getInt(SsoConfigSchema.LOADING_SPEC_PREFETCH_MB)) << 20;
        if (budget <= 0) {
            return;
        }

        final List<Entry> eligible = new ArrayList<>();
        for (final Entry entry : snapshot.entries()) {
            if (!entry.directory()
                    && entry.size() > 0L
                    && entry.size() <= PREFETCH_FILE_MAX_BYTES
                    && entry.relPath().startsWith(PREFETCH_PREFIX)) {
                eligible.add(entry);
            }
        }
        if (eligible.isEmpty()) {
            return;
        }

        submitBackground("prefetch " + snapshot.entries().size() + " entries", () -> {
            for (final Entry entry : eligible) {
                if (state != current) return;
                final long remaining = budget - current.prefetchedBytes.get();
                if (remaining < entry.size()) {
                    LOGGER.debug("[SSOptimizer] Resource prefetch budget exhausted at "
                            + (current.prefetchedBytes.get() >> 20) + "MB, skipping the rest");
                    return;
                }
                try {
                    final byte[] bytes = Files.readAllBytes(entry.file().toPath());
                    synchronized (current.prefetchedBytes) {
                        if (bytes.length <= budget - current.prefetchedBytes.get()
                                && current.prefetched.putIfAbsent(entry.file(), bytes) == null) {
                            current.prefetchedBytes.addAndGet(bytes.length);
                        }
                    }
                } catch (final IOException e) {
                    LOGGER.warn("[SSOptimizer] Failed to prefetch " + entry.relPath() + ": " + e.getMessage());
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
        private static final RootSnapshot UNINDEXED = new RootSnapshot(Map.of(), Map.of());

        private final Map<String, Entry>       entries;
        private final Map<String, Entry>       lowercaseEntries;
        private final Map<String, List<Entry>> children;

        private RootSnapshot(final Map<String, Entry> entries,
                             final Map<String, List<Entry>> children) {
            this.entries = entries;
            this.children = children;
            final Map<String, Entry> lowercase = new HashMap<>(entries.size() * 2);
            for (final Entry entry : entries.values()) {
                lowercase.putIfAbsent(entry.relPath().toLowerCase(Locale.ROOT), entry);
            }
            this.lowercaseEntries = lowercase;
        }

        private Entry lookup(final LookupPath path) {
            final Entry exact = entries.get(path.normalized);
            if (exact != null) {
                return exact;
            }
            return lowercaseEntries.get(path.lowercase());
        }

        private List<Entry> children(final String relDir) {
            final List<Entry> result = children.get(relDir);
            return result == null ? Collections.emptyList() : result;
        }

        private Collection<Entry> entries() {
            return entries.values();
        }
    }
}
