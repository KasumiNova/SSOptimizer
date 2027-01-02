package github.kasuminova.ssoptimizer.common.loading.resource;

import github.kasuminova.ssoptimizer.common.concurrent.StartupWorkers;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import github.kasuminova.ssoptimizer.common.profiler.SsoJfrEvents;
import github.kasuminova.ssoptimizer.util.concurrent.VtWorkers;
import github.kasuminova.ssoptimizer.util.io.ResourcePaths;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.ListIterator;
import java.util.Locale;
import java.util.Map;
import java.util.RandomAccess;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * 资源目录索引、全局合并路径路由表与启动期小文件预读缓存。
 * 索引内部仅保存相对路径与紧凑元数据，按需构造 {@link File}；预读字节缓存可在启动加载完成后通过
 * {@link #releasePrefetchCache()} 整体释放，索引构建失败的根目录回退直接文件访问。
 */
public final class ResourceIndex {

    private static final Logger LOGGER = Logger.getLogger(ResourceIndex.class);

    private static final ExecutorService INDEX_SCAN_EXECUTOR = VtWorkers.newNamedExecutor("SSOptimizer-ResIndex-");

    private static final long   PREFETCH_FILE_MAX_BYTES = 1L << 20;
    private static final String PREFETCH_PREFIX         = "data/";

    private static final ThreadLocal<@Nullable LookupPath> LAST_PATH = new ThreadLocal<>();

    private static volatile State state = new State();

    private static final Set<String> CWD_EXCLUDED_TOP_DIRS = Set.of(
            "mods", "saves", "screenshots", "ssoptimizer", "logs", "jre", "runtime", "native");

    private static final class State {

        final ConcurrentMap<String, RootSnapshot> roots    = new ConcurrentHashMap<>();
        final ConcurrentMap<String, RootSnapshot> cwdRoots = new ConcurrentHashMap<>();

        final AtomicLong prefetchedBytes = new AtomicLong();
        volatile boolean prefetchReleased;

    }

    private static final class LookupPath {

        final @Nullable String input;
        final String           normalized;
        @Nullable
        String                 lowercase;

        LookupPath(final @Nullable String input) {
            this.input = input;
            this.normalized = normalize(input);
        }

        String lowercase() {
            String cached = lowercase;
            if (cached == null) {
                cached = toLowerCaseIfNeeded(normalized);
                lowercase = cached;
            }
            return cached;
        }

    }

    /**
     * 紧凑目录项，目录以 {@code size == -1L} 表示，避免为全仓每个文件常驻冗余 {@link File} 与完整路径字符串。
     */
    private static final class IndexedNode {

        final String relPath;
        final long   lastModified;
        final long   size;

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

    /**
     * 根目录描述项，按 {@code specIndex} 升序表达资源查找优先级。
     *
     * @param specIndex 在 ResourceLoader 位置列表中的下标
     * @param path      原始目录路径字符串（用于 locationFilter 后缀匹配与目录名提取）
     * @param excluded  为 true 时表示模组或自定义目录，受 withoutMods 开关过滤
     */
    public record RootDescriptor(
            int specIndex,
            @Nullable String path,
            boolean excluded
    ) {
    }

    /**
     * 可追踪结构修改与元素替换版本的 {@link ArrayList}，用于在无锁读路径上检测资源位置列表变更。
     * 通过独立的活动写者计数与单调变更序号组合生成版本（低位为 1 表示存在进行中的写入，0 表示稳定态），避免嵌套回调引起奇偶反转。
     */
    public static final class TrackedList<E> extends ArrayList<E> {

        private final AtomicInteger activeWriters = new AtomicInteger();
        private final AtomicLong    changeSeq     = new AtomicLong();

        public TrackedList(final Collection<? extends E> initial) {
            super(initial);
        }

        private void beginMutation() {
            activeWriters.incrementAndGet();
            changeSeq.incrementAndGet();
        }

        private void endMutation() {
            changeSeq.incrementAndGet();
            activeWriters.decrementAndGet();
        }

        @Override
        public E set(final int index, final E element) {
            beginMutation();
            try {
                return super.set(index, element);
            } finally {
                endMutation();
            }
        }

        @Override
        public boolean add(final E element) {
            beginMutation();
            try {
                return super.add(element);
            } finally {
                endMutation();
            }
        }

        @Override
        public void add(final int index, final E element) {
            beginMutation();
            try {
                super.add(index, element);
            } finally {
                endMutation();
            }
        }

        @Override
        public boolean addAll(final Collection<? extends E> collection) {
            beginMutation();
            try {
                return super.addAll(collection);
            } finally {
                endMutation();
            }
        }

        @Override
        public boolean addAll(final int index, final Collection<? extends E> collection) {
            beginMutation();
            try {
                return super.addAll(index, collection);
            } finally {
                endMutation();
            }
        }

        @Override
        public E remove(final int index) {
            beginMutation();
            try {
                return super.remove(index);
            } finally {
                endMutation();
            }
        }

        @Override
        public boolean remove(final Object element) {
            beginMutation();
            try {
                return super.remove(element);
            } finally {
                endMutation();
            }
        }

        @Override
        protected void removeRange(final int fromIndex, final int toIndex) {
            beginMutation();
            try {
                super.removeRange(fromIndex, toIndex);
            } finally {
                endMutation();
            }
        }

        @Override
        public boolean removeAll(final Collection<?> collection) {
            beginMutation();
            try {
                return super.removeAll(collection);
            } finally {
                endMutation();
            }
        }

        @Override
        public boolean retainAll(final Collection<?> collection) {
            beginMutation();
            try {
                return super.retainAll(collection);
            } finally {
                endMutation();
            }
        }

        @Override
        public boolean removeIf(final Predicate<? super E> filter) {
            beginMutation();
            try {
                return super.removeIf(filter);
            } finally {
                endMutation();
            }
        }

        @Override
        public E removeFirst() {
            beginMutation();
            try {
                return super.removeFirst();
            } finally {
                endMutation();
            }
        }

        @Override
        public E removeLast() {
            beginMutation();
            try {
                return super.removeLast();
            } finally {
                endMutation();
            }
        }

        @Override
        public void clear() {
            beginMutation();
            try {
                super.clear();
            } finally {
                endMutation();
            }
        }

        @Override
        public void replaceAll(final UnaryOperator<E> operator) {
            beginMutation();
            try {
                super.replaceAll(operator);
            } finally {
                endMutation();
            }
        }

        @Override
        public void sort(final Comparator<? super E> comparator) {
            beginMutation();
            try {
                super.sort(comparator);
            } finally {
                endMutation();
            }
        }

        @Override
        public Iterator<E> iterator() {
            final Iterator<E> delegate = super.iterator();
            return new Iterator<>() {

                @Override
                public boolean hasNext() {
                    return delegate.hasNext();
                }

                @Override
                public E next() {
                    return delegate.next();
                }

                @Override
                public void remove() {
                    beginMutation();
                    try {
                        delegate.remove();
                    } finally {
                        endMutation();
                    }
                }

            };
        }

        @Override
        public ListIterator<E> listIterator() {
            return wrapListIterator(super.listIterator());
        }

        @Override
        public ListIterator<E> listIterator(final int index) {
            return wrapListIterator(super.listIterator(index));
        }

        @Override
        public List<E> subList(final int fromIndex, final int toIndex) {
            return new TrackedSubList<>(super.subList(fromIndex, toIndex), this);
        }

        private ListIterator<E> wrapListIterator(final ListIterator<E> delegate) {
            return new ListIterator<>() {

                @Override
                public boolean hasNext() {
                    return delegate.hasNext();
                }

                @Override
                public E next() {
                    return delegate.next();
                }

                @Override
                public boolean hasPrevious() {
                    return delegate.hasPrevious();
                }

                @Override
                public E previous() {
                    return delegate.previous();
                }

                @Override
                public int nextIndex() {
                    return delegate.nextIndex();
                }

                @Override
                public int previousIndex() {
                    return delegate.previousIndex();
                }

                @Override
                public void remove() {
                    beginMutation();
                    try {
                        delegate.remove();
                    } finally {
                        endMutation();
                    }
                }

                @Override
                public void set(final E element) {
                    beginMutation();
                    try {
                        delegate.set(element);
                    } finally {
                        endMutation();
                    }
                }

                @Override
                public void add(final E element) {
                    beginMutation();
                    try {
                        delegate.add(element);
                    } finally {
                        endMutation();
                    }
                }

            };
        }

        public long version() {
            final boolean writingBefore = activeWriters.get() > 0;
            final long seq = changeSeq.get();
            final boolean writingAfter = activeWriters.get() > 0;
            final long encoded = seq << 1;
            return (writingBefore || writingAfter) ? (encoded | 1L) : encoded;
        }

        public static boolean isStableVersion(final long version) {
            return (version & 1L) == 0L;
        }

        private static final class TrackedSubList<E> extends AbstractList<E> implements RandomAccess {

            private final List<E>        delegate;
            private final TrackedList<E> owner;

            TrackedSubList(final List<E> delegate, final TrackedList<E> owner) {
                this.delegate = delegate;
                this.owner = owner;
            }

            @Override
            public E get(final int index) {
                return delegate.get(index);
            }

            @Override
            public int size() {
                return delegate.size();
            }

            @Override
            public E set(final int index, final E element) {
                owner.beginMutation();
                try {
                    return delegate.set(index, element);
                } finally {
                    owner.endMutation();
                }
            }

            @Override
            public void add(final int index, final E element) {
                owner.beginMutation();
                try {
                    delegate.add(index, element);
                } finally {
                    owner.endMutation();
                }
            }

            @Override
            public E remove(final int index) {
                owner.beginMutation();
                try {
                    return delegate.remove(index);
                } finally {
                    owner.endMutation();
                }
            }

            @Override
            public boolean addAll(final int index, final Collection<? extends E> collection) {
                owner.beginMutation();
                try {
                    return delegate.addAll(index, collection);
                } finally {
                    owner.endMutation();
                }
            }

            @Override
            public void clear() {
                owner.beginMutation();
                try {
                    delegate.clear();
                } finally {
                    owner.endMutation();
                }
            }

            @Override
            public boolean removeAll(final Collection<?> collection) {
                owner.beginMutation();
                try {
                    return delegate.removeAll(collection);
                } finally {
                    owner.endMutation();
                }
            }

            @Override
            public boolean retainAll(final Collection<?> collection) {
                owner.beginMutation();
                try {
                    return delegate.retainAll(collection);
                } finally {
                    owner.endMutation();
                }
            }

            @Override
            public boolean removeIf(final Predicate<? super E> filter) {
                owner.beginMutation();
                try {
                    return delegate.removeIf(filter);
                } finally {
                    owner.endMutation();
                }
            }

            @Override
            public void replaceAll(final UnaryOperator<E> operator) {
                owner.beginMutation();
                try {
                    delegate.replaceAll(operator);
                } finally {
                    owner.endMutation();
                }
            }

            @Override
            public void sort(final Comparator<? super E> comparator) {
                owner.beginMutation();
                try {
                    delegate.sort(comparator);
                } finally {
                    owner.endMutation();
                }
            }

            @Override
            public List<E> subList(final int fromIndex, final int toIndex) {
                return new TrackedSubList<>(delegate.subList(fromIndex, toIndex), owner);
            }

            @Override
            public boolean equals(final @Nullable Object o) {
                return delegate.equals(o);
            }

            @Override
            public int hashCode() {
                return delegate.hashCode();
            }

        }

    }

    /**
     * 未索引位置（ABSOLUTE_AND_CWD、CLASSPATH 与构建失败的 DIRECTORY）的回退委托接口。
     */
    public interface RouteFallback {

        @Nullable
        InputStream open(int specIndex, String path, boolean includeExcluded, @Nullable String locationFilter) throws IOException;

        boolean isNonDirectory(int specIndex);

        @Nullable
        File findFile(int specIndex, String path, boolean includeExcluded);

        long findLastModified(int specIndex, String path, boolean includeExcluded);

        @Nullable
        String findRootFolderName(int specIndex, String path);

        boolean isAbsoluteAndCwd(int specIndex);

        @Nullable
        String directoryRootPath(int specIndex);

        List<Entry> listChildren(int specIndex, String dir);

    }

    @FunctionalInterface
    public interface StreamConsumer { void accept(int specIndex, InputStream stream); }

    private ResourceIndex() {
    }

    public static boolean hasIndexedSnapshot(final @Nullable String root) {
        if (root == null || root.isEmpty()) {
            return false;
        }
        final State current = state;
        RootSnapshot result = current.roots.get(root);
        if (result == null) {
            final String normalized = normalizeRootKey(new File(root));
            result = current.roots.get(normalized);
            if (result != null && !normalized.equals(root)) {
                current.roots.putIfAbsent(root, result);
            }
        }
        return result != null && result != RootSnapshot.UNINDEXED && result != RootSnapshot.MISSING_DIRECTORY;
    }

    public static boolean isCwdPathIndexable(final @Nullable String relPath) {
        if (relPath == null || relPath.isEmpty() || relPath.contains("..") || new File(relPath).isAbsolute()) {
            return false;
        }
        final String top = ClasspathResourceIndex.topSegmentAnySeparator(relPath);
        if (top.isEmpty() || ".".equals(top) || "..".equals(top)) {
            return false;
        }
        return !CWD_EXCLUDED_TOP_DIRS.contains(top);
    }

    public static @Nullable InputStream openCwd(final String cwd, final String relPath) throws IOException {
        return openInSnapshot(snapshotCwdRaw(state, cwd), cwd, lookupPath(relPath));
    }

    public static boolean existsCwd(final String cwd, final String relPath) {
        return existsInSnapshot(snapshotCwdRaw(state, cwd), cwd, lookupPath(relPath));
    }

    public static @Nullable File fileCwd(final String cwd, final String relPath) {
        return fileInSnapshot(snapshotCwdRaw(state, cwd), cwd, lookupPath(relPath));
    }

    public static long lastModifiedCwd(final String cwd, final String relPath) {
        return lastModifiedInSnapshot(snapshotCwdRaw(state, cwd), cwd, lookupPath(relPath));
    }

    public static @Nullable InputStream open(final File root, final String relPath) throws IOException {
        return openDirectory(root.getPath(), relPath);
    }

    public static @Nullable InputStream openDirectory(final String root, final String relPath) throws IOException {
        return openInSnapshot(snapshotRaw(state, root), root, lookupPath(relPath));
    }

    public static @Nullable File file(final File root, final String relPath) {
        return fileDirectory(root.getPath(), relPath);
    }

    public static @Nullable File fileInDirectory(final String root, final String relPath) {
        return fileDirectory(root, relPath);
    }

    public static @Nullable File fileDirectory(final String root, final String relPath) {
        return fileInSnapshot(snapshotRaw(state, root), root, lookupPath(relPath));
    }

    public static @Nullable FileMetadata statDirectory(final String root, final String relPath) {
        final LookupPath path = lookupPath(relPath);
        final RootSnapshot snapshot = snapshotRaw(state, root);
        if (snapshot == RootSnapshot.MISSING_DIRECTORY) {
            return null;
        }
        if (snapshot == RootSnapshot.UNINDEXED) {
            final Entry direct = directEntry(new File(root), path.normalized);
            if (direct == null || direct.directory()) {
                return null;
            }
            return new FileMetadata(
                    direct.file().toPath().toAbsolutePath().normalize().toString(),
                    direct.lastModified(),
                    direct.size());
        }
        final IndexedNode node = snapshot.lookup(path);
        if (node == null || node.isDirectory()) {
            return null;
        }
        return new FileMetadata(
                snapshot.resolveNormalizedPath(node.relPath),
                node.lastModified,
                node.size);
    }

    public static long lastModified(final File root, final String relPath) {
        return lastModifiedDirectory(root.getPath(), relPath);
    }

    public static long lastModifiedDirectory(final String root, final String relPath) {
        return lastModifiedInSnapshot(snapshotRaw(state, root), root, lookupPath(relPath));
    }

    public static boolean exists(final File root, final String relPath) {
        return existsDirectory(root.getPath(), relPath);
    }

    public static boolean existsDirectory(final String root, final String relPath) {
        return existsInSnapshot(snapshotRaw(state, root), root, lookupPath(relPath));
    }

    private static @Nullable InputStream openInSnapshot(final RootSnapshot snapshot,
                                                        final String root,
                                                        final LookupPath path)
            throws IOException {
        if (snapshot == RootSnapshot.MISSING_DIRECTORY) {
            return null;
        }
        if (snapshot == RootSnapshot.UNINDEXED) {
            final Entry direct = directEntry(new File(root), path.normalized);
            if (direct == null || direct.directory()) {
                return null;
            }
            return new BufferedInputStream(new FileInputStream(direct.file()));
        }
        return openFromSnapshot(snapshot, path);
    }

    private static boolean existsInSnapshot(final RootSnapshot snapshot,
                                            final String root,
                                            final LookupPath path) {
        if (snapshot == RootSnapshot.MISSING_DIRECTORY) {
            return false;
        }
        if (snapshot == RootSnapshot.UNINDEXED) {
            return directEntry(new File(root), path.normalized) != null;
        }
        return snapshot.lookup(path) != null;
    }

    private static @Nullable File fileInSnapshot(final RootSnapshot snapshot,
                                                 final String root,
                                                 final LookupPath path) {
        if (snapshot == RootSnapshot.MISSING_DIRECTORY) {
            return null;
        }
        if (snapshot == RootSnapshot.UNINDEXED) {
            final Entry direct = directEntry(new File(root), path.normalized);
            return direct == null ? null : direct.file();
        }
        final IndexedNode node = snapshot.lookup(path);
        return node == null ? null : node.toFile(snapshot.rootDir);
    }

    private static long lastModifiedInSnapshot(final RootSnapshot snapshot,
                                               final String root,
                                               final LookupPath path) {
        if (snapshot == RootSnapshot.MISSING_DIRECTORY) {
            return 0L;
        }
        if (snapshot == RootSnapshot.UNINDEXED) {
            final Entry direct = directEntry(new File(root), path.normalized);
            return direct == null ? 0L : direct.lastModified();
        }
        final IndexedNode node = snapshot.lookup(path);
        return node == null ? 0L : node.lastModified;
    }

    public static List<Entry> children(final File root, final String relDir) {
        final RootSnapshot snapshot = snapshotRaw(state, root.getPath());
        if (snapshot == RootSnapshot.MISSING_DIRECTORY) {
            return List.of();
        }
        if (snapshot == RootSnapshot.UNINDEXED) {
            return directChildren(root, relDir);
        }
        return snapshot.children(normalize(relDir));
    }

    public static void warmupAsync(final Collection<? extends @Nullable File> roots) {
        final State current = state;
        for (final File root : roots) {
            if (root == null) {
                continue;
            }
            submitBackground("snapshot warmup " + root.getAbsolutePath(), () -> snapshot(current, root.getPath()));
        }
    }

    /**
     * 将全部有序目录根的快照合并为紧凑全局 O(1) 路由表。
     * 尚未建立快照的目录会先在虚拟线程上并行扫描；未成功建立索引的目录并入非索引位置列表，保持原有直接文件回退语义。
     */
    public static RouteTable buildRouteTable(final List<RootDescriptor> directoryRoots,
                                             final int[] nonDirectorySpecIndices,
                                             final int totalSpecCount,
                                             final long sourceVersion) {
        final State current = state;
        warmupSnapshotsParallel(current, directoryRoots);

        final List<RootSlot> indexedSlots = new ArrayList<>(directoryRoots.size());
        final List<Integer> unindexedDirIndices = new ArrayList<>();
        int totalEntries = 0;

        for (final RootDescriptor desc : directoryRoots) {
            final String descPath = desc.path();
            if (descPath == null) {
                unindexedDirIndices.add(desc.specIndex());
                continue;
            }
            final RootSnapshot snapshot = snapshotRaw(current, descPath);
            if (snapshot == RootSnapshot.MISSING_DIRECTORY) {
                continue;
            }
            if (snapshot == RootSnapshot.UNINDEXED) {
                unindexedDirIndices.add(desc.specIndex());
                continue;
            }
            indexedSlots.add(new RootSlot(desc.specIndex(), descPath, desc.excluded(), snapshot));
            totalEntries += snapshot.entries.size();
        }

        final int[] unindexedDirArr = toSortedIntArray(unindexedDirIndices);
        final int[] nonIndexedArr = mergeSortedIntArrays(nonDirectorySpecIndices, unindexedDirArr);

        final Map<String, Object> routes = HashMap.newHashMap(Math.max(16, totalEntries));
        for (final RootSlot slot : indexedSlots) {
            final RootSnapshot snapshot = slot.snapshot;
            if (snapshot.lowercaseEntries.isEmpty()) {
                for (final IndexedNode node : snapshot.entries.values()) {
                    addRoute(routes, node.relPath, slot);
                }
            } else {
                for (final IndexedNode node : snapshot.entries.values()) {
                    final String relPath = node.relPath;
                    final String lower = toLowerCaseIfNeeded(relPath);
                    if (lower == relPath || lower.equals(relPath)) {
                        addRoute(routes, relPath, slot);
                    }
                }
                // 混合大小写路径复用 RootSnapshot.lowercaseEntries 中已驻留的小写键，避免重复分配字符串。
                for (final String lowerKey : snapshot.lowercaseEntries.keySet()) {
                    addRoute(routes, lowerKey, slot);
                }
            }
        }

        return new RouteTable(
                current,
                sourceVersion,
                totalSpecCount,
                indexedSlots.toArray(new RootSlot[0]),
                nonIndexedArr,
                unindexedDirArr,
                routes);
    }

    /**
     * 释放全部启动期预读文件字节缓存并阻止后台预读任务继续回填。
     * 目录路径索引与全局路由表保持有效，后续打开文件直接回退文件系统流。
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

    public record Entry(
            String relPath,
            File file,
            boolean directory,
            long lastModified,
            long size
    ) {
    }

    public record FileMetadata(
            String normalizedAbsolutePath,
            long lastModifiedMillis,
            long sizeBytes
    ) {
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

    static String normalize(final @Nullable String relPath) {
        if (relPath == null || relPath.isEmpty()) {
            return "";
        }
        final boolean hasDotSegment = relPath.startsWith("./") || relPath.startsWith("../")
                || ".".equals(relPath) || "..".equals(relPath)
                || relPath.contains("/.") || relPath.contains("\\.");
        if (!hasDotSegment) {
            final String normalized = ResourcePaths.normalize(relPath);
            int end = normalized.length();
            while (end > 0 && normalized.charAt(end - 1) == '/') {
                end--;
            }
            return end == normalized.length() ? normalized : normalized.substring(0, end);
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

    private static String toLowerCaseIfNeeded(final String value) {
        final int len = value.length();
        for (int i = 0; i < len; i++) {
            final char c = value.charAt(i);
            if ((c >= 'A' && c <= 'Z') || c > 0x7F) {
                return value.toLowerCase(Locale.ROOT);
            }
        }
        return value;
    }

    private static String baseName(final String relPath) {
        final int slash = relPath.lastIndexOf('/');
        return slash < 0 ? relPath : relPath.substring(slash + 1);
    }

    private static LookupPath lookupPath(final @Nullable String relPath) {
        LookupPath path = LAST_PATH.get();
        if (path == null || path.input != relPath) {
            path = new LookupPath(relPath);
            LAST_PATH.set(path);
        }
        return path;
    }

    private static @Nullable InputStream openFromSnapshot(final RootSnapshot snapshot, final LookupPath path) throws IOException {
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
        try {
            return new BufferedInputStream(new FileInputStream(node.toFile(snapshot.rootDir)));
        } catch (final FileNotFoundException e) {
            if (snapshot.evictDynamicIfPresent(path)) {
                return null;
            }
            throw e;
        }
    }

    private static boolean isSafeRelativePath(final String normalized) {
        return !normalized.isEmpty() && !"..".equals(normalized) && !normalized.startsWith("../");
    }

    private static void warmupSnapshotsParallel(final State current, final List<RootDescriptor> directoryRoots) {
        List<String> missing = null;
        Set<String> seen = null;
        for (final RootDescriptor desc : directoryRoots) {
            final String path = desc.path();
            if (path == null || current.roots.containsKey(path)) {
                continue;
            }
            if (seen == null || missing == null) {
                seen = new HashSet<>();
                missing = new ArrayList<>();
            }
            if (seen.add(path)) {
                missing.add(path);
            }
        }
        if (missing == null || missing.size() < 2) {
            return;
        }
        final SsoJfrEvents.SsoLoadStageEvent stage = GameFrameTelemetry.beginLoadStage("RESOURCE_INDEX", "warmup");
        try {
            // 使用独立的命名虚拟线程执行器执行目录扫描，避免与 StartupWorkers 争用同一队列。
            StartupWorkers.forEachBounded(
                    INDEX_SCAN_EXECUTOR,
                    missing,
                    StartupWorkers.defaultParallelism(),
                    () -> false,
                    rootPath -> snapshot(current, rootPath));
        } finally {
            GameFrameTelemetry.endLoadStage(stage, missing.size());
        }
    }

    private static void addRoute(final Map<String, Object> routes, final String key, final RootSlot slot) {
        final Object existing = routes.get(key);
        if (existing == null) {
            routes.put(key, slot);
            return;
        }
        if (existing instanceof RootSlot prev) {
            if (prev == slot) {
                return;
            }
            routes.put(key, new RootSlot[] {prev, slot});
            return;
        }
        final RootSlot[] arr = (RootSlot[]) existing;
        if (arr[arr.length - 1] == slot) {
            return;
        }
        final RootSlot[] expanded = Arrays.copyOf(arr, arr.length + 1);
        expanded[arr.length] = slot;
        routes.put(key, expanded);
    }

    private static int[] toSortedIntArray(final List<Integer> values) {
        if (values.isEmpty()) {
            return new int[0];
        }
        final int[] arr = new int[values.size()];
        for (int i = 0; i < arr.length; i++) {
            arr[i] = values.get(i);
        }
        Arrays.sort(arr);
        return arr;
    }

    private static int[] mergeSortedIntArrays(final int @Nullable [] first, final int @Nullable [] second) {
        final int len1 = first == null ? 0 : first.length;
        final int len2 = second == null ? 0 : second.length;
        if (len1 == 0 && len2 == 0) {
            return new int[0];
        }
        if (len1 == 0) {
            return second == null ? new int[0] : second;
        }
        if (len2 == 0) {
            return first == null ? new int[0] : Arrays.copyOf(first, len1);
        }
        if (first == null || second == null) {
            return new int[0];
        }
        final int[] merged = new int[len1 + len2];
        int i = 0;
        int j = 0;
        int out = 0;
        while (i < len1 && j < len2) {
            if (first[i] <= second[j]) {
                merged[out++] = first[i++];
            } else {
                merged[out++] = second[j++];
            }
        }
        while (i < len1) {
            merged[out++] = first[i++];
        }
        while (j < len2) {
            merged[out++] = second[j++];
        }
        return merged;
    }

    private static String normalizeRootKey(final File file) {
        return file.toPath().toAbsolutePath().normalize().toString();
    }

    private static @Nullable RootSnapshot snapshot(final State current, final String root) {
        final RootSnapshot result = snapshotRaw(current, root);
        return (result == RootSnapshot.UNINDEXED || result == RootSnapshot.MISSING_DIRECTORY) ? null : result;
    }

    private static RootSnapshot snapshotRaw(final State current, final String root) {
        RootSnapshot result = current.roots.get(root);
        if (result == null) {
            final File file = new File(root);
            final String normalized = normalizeRootKey(file);
            result = current.roots.computeIfAbsent(normalized, key -> {
                try {
                    final RootSnapshot snapshot = build(file);
                    if (snapshot != RootSnapshot.UNINDEXED
                            && snapshot != RootSnapshot.MISSING_DIRECTORY
                            && !current.prefetchReleased) {
                        schedulePrefetch(current, snapshot);
                    }
                    return snapshot;
                } catch (UncheckedIOException | SecurityException error) {
                    LOGGER.error("无法索引资源目录 " + normalized, error);
                    return RootSnapshot.UNINDEXED;
                }
            });
            if (!normalized.equals(root)) {
                current.roots.putIfAbsent(root, result);
            }
        }
        return result;
    }

    private static RootSnapshot snapshotCwdRaw(final State current, final String cwd) {
        RootSnapshot result = current.cwdRoots.get(cwd);
        if (result == null) {
            final File file = new File(cwd);
            final String normalized = normalizeRootKey(file);
            final RootSnapshot existingFull = current.roots.get(normalized);
            if (existingFull != null && existingFull != RootSnapshot.UNINDEXED) {
                current.cwdRoots.putIfAbsent(cwd, existingFull);
                return existingFull;
            }
            result = current.cwdRoots.computeIfAbsent(normalized, key -> {
                try {
                    return build(file, CWD_EXCLUDED_TOP_DIRS);
                } catch (UncheckedIOException | SecurityException error) {
                    LOGGER.error("无法索引工作目录 " + normalized, error);
                    return RootSnapshot.UNINDEXED;
                }
            });
            if (!normalized.equals(cwd)) {
                current.cwdRoots.putIfAbsent(cwd, result);
            }
        }
        return result;
    }

    private static RootSnapshot build(final File root) {
        return build(root, Set.of());
    }

    private static RootSnapshot build(final File root, final Set<String> excludedTopDirs) {
        final Path rootPath = root.toPath();
        if (!Files.isDirectory(rootPath)) {
            return RootSnapshot.MISSING_DIRECTORY;
        }

        final Map<String, IndexedNode> entries = new HashMap<>(256);
        final Map<String, List<IndexedNode>> rawChildren = new HashMap<>(64);
        // 使用 walkFileTree 直接复用遍历提供的 BasicFileAttributes，避免每个文件再发多次 stat 系统调用。
        try {
            Files.walkFileTree(rootPath, new SimpleFileVisitor<Path>() {

                @Override
                public FileVisitResult preVisitDirectory(final Path dir, final BasicFileAttributes attrs) {
                    if (!dir.equals(rootPath)) {
                        if (!excludedTopDirs.isEmpty() && rootPath.equals(dir.getParent())) {
                            final Path name = dir.getFileName();
                            if (name != null && excludedTopDirs.contains(name.toString().toLowerCase(Locale.ROOT))) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                        }
                        recordNode(dir, attrs.lastModifiedTime().toMillis(), -1L);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(final Path file, final BasicFileAttributes attrs) {
                    final long size = attrs.isDirectory() ? -1L : attrs.size();
                    recordNode(file, attrs.lastModifiedTime().toMillis(), size);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(final Path file, final IOException exc) {
                    LOGGER.warn("[SSOptimizer] Failed to stat " + file + ": " + exc.getMessage());
                    return FileVisitResult.CONTINUE;
                }

                private void recordNode(final Path path, final long lastModified, final long size) {
                    final String rel = normalize(rootPath.relativize(path).toString());
                    final IndexedNode node = new IndexedNode(rel, lastModified, size);
                    entries.put(rel, node);
                    final int slash = rel.lastIndexOf('/');
                    rawChildren.computeIfAbsent(slash < 0 ? "" : rel.substring(0, slash), ignored -> new ArrayList<>(8))
                            .add(node);
                }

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
                    && node.relPath.regionMatches(true, 0, PREFETCH_PREFIX, 0, PREFETCH_PREFIX.length())) {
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
        StartupWorkers.submit(() -> {
            try {
                task.run();
            } catch (final RuntimeException | Error e) {
                LOGGER.error("[SSOptimizer] ResourceIndex background task failed: " + description, e);
                throw e;
            }
        });
    }

    private static @Nullable Entry directEntry(final File root, final String relPath) {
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

    private static final class RootSlot {

        final int          specIndex;
        final String       rawPath;
        final boolean      excluded;
        final boolean      endsWithRes;
        final String       folderName;
        final String       rootAbsolutePath;
        final RootSnapshot snapshot;

        RootSlot(final int specIndex,
                 final String rawPath,
                 final boolean excluded,
                 final RootSnapshot snapshot) {
            this.specIndex = specIndex;
            this.rawPath = rawPath;
            this.excluded = excluded;
            this.endsWithRes = ResourcePaths.endsWithSegment(rawPath, "res");
            this.folderName = new File(rawPath).getName();
            this.rootAbsolutePath = snapshot.rootDir.getAbsolutePath();
            this.snapshot = snapshot;
        }

        boolean matches(final boolean includeExcluded, final @Nullable String locationFilter) {
            if (!includeExcluded && excluded) {
                return false;
            }
            if (locationFilter != null && !rawPath.endsWith(locationFilter)) {
                return false;
            }
            return true;
        }

    }

    /**
     * 全局合并 O(1) 路径路由表。
     * 键为规范化小写相对路径，单命中直接存储 {@link RootSlot} 引用，多命中存储按 {@code specIndex} 升序排列的紧凑数组。
     */
    public static final class RouteTable {

        private final State ownerState;
        private final long  sourceVersion;
        private final int   totalSpecCount;

        private final RootSlot[] indexedSlots;
        private final int[]      nonIndexedSpecIndices;
        private final int[]      unindexedDirectorySpecIndices;

        private final Map<String, Object> routes;

        private volatile @Nullable ConcurrentHashMap<String, RootSlot> dynamicRoutes;

        private RouteTable(final State ownerState,
                           final long sourceVersion,
                           final int totalSpecCount,
                           final RootSlot[] indexedSlots,
                           final int[] nonIndexedSpecIndices,
                           final int[] unindexedDirectorySpecIndices,
                           final Map<String, Object> routes) {
            this.ownerState = ownerState;
            this.sourceVersion = sourceVersion;
            this.totalSpecCount = totalSpecCount;
            this.indexedSlots = indexedSlots;
            this.nonIndexedSpecIndices = nonIndexedSpecIndices;
            this.unindexedDirectorySpecIndices = unindexedDirectorySpecIndices;
            this.routes = routes;
        }

        public boolean isCurrent(final long currentSourceVersion, final int currentSpecCount) {
            return this.ownerState == state
                    && this.sourceVersion == currentSourceVersion
                    && this.totalSpecCount == currentSpecCount;
        }

        public @Nullable InputStream openFirst(final String relPath,
                                               final boolean includeExcluded,
                                               final @Nullable String locationFilter,
                                               final @Nullable RouteFallback fallback)
                throws IOException {
            return openFirst(relPath, includeExcluded, locationFilter, fallback, null);
        }

        public @Nullable InputStream openFirst(final String relPath,
                                               final boolean includeExcluded,
                                               final @Nullable String locationFilter,
                                               final @Nullable RouteFallback fallback,
                                               final @Nullable IntConsumer matchedSpecIndex)
                throws IOException {
            final LookupPath lookup = lookupPath(relPath);
            final Object hit = this.routes.get(lookup.lowercase());
            final int[] nonIndexed = locationFilter != null
                    ? this.unindexedDirectorySpecIndices
                    : this.nonIndexedSpecIndices;
            final InputStream stream = findFirstMerged(hit, nonIndexed,
                    slot -> {
                        if (!slot.matches(includeExcluded, locationFilter)) {
                            return null;
                        }
                        final InputStream opened = openFromSnapshot(slot.snapshot, lookup);
                        if (opened != null && matchedSpecIndex != null) {
                            matchedSpecIndex.accept(slot.specIndex);
                        }
                        return opened;
                    },
                    specIdx -> {
                        if (fallback == null) {
                            return null;
                        }
                        final InputStream opened = fallback.open(specIdx, relPath, includeExcluded, locationFilter);
                        if (opened != null && matchedSpecIndex != null) {
                            matchedSpecIndex.accept(specIdx);
                        }
                        return opened;
                    });
            if (stream != null) {
                return stream;
            }
            return probeDynamicOpen(lookup, includeExcluded, locationFilter, matchedSpecIndex);
        }

        public void openAll(final String relPath,
                            final StreamConsumer consumer,
                            final @Nullable RouteFallback fallback)
                throws IOException {
            final LookupPath lookup = lookupPath(relPath);
            final Object hit = this.routes.get(lookup.lowercase());
            final boolean[] foundNonDir = {false};
            visitMerged(hit, this.nonIndexedSpecIndices,
                    slot -> {
                        final InputStream stream = openFromSnapshot(slot.snapshot, lookup);
                        if (stream != null) {
                            consumer.accept(slot.specIndex, stream);
                        }
                    },
                    specIdx -> {
                        if (fallback == null) {
                            return;
                        }
                        final boolean isNonDir = fallback.isNonDirectory(specIdx);
                        if (isNonDir && foundNonDir[0]) {
                            return;
                        }
                        final InputStream stream = fallback.open(specIdx, relPath, true, null);
                        if (stream != null) {
                            consumer.accept(specIdx, stream);
                            if (isNonDir) {
                                foundNonDir[0] = true;
                            }
                        }
                    });
        }

        public @Nullable File findFirstFile(final String relPath,
                                            final boolean includeExcluded,
                                            final @Nullable RouteFallback fallback) {
            final LookupPath lookup = lookupPath(relPath);
            final Object hit = this.routes.get(lookup.lowercase());
            final File found = findFirstMerged(hit, this.nonIndexedSpecIndices,
                    slot -> {
                        if (!slot.matches(includeExcluded, null)) {
                            return null;
                        }
                        final IndexedNode node = slot.snapshot.lookup(lookup);
                        return node == null ? null : node.toFile(slot.snapshot.rootDir);
                    },
                    specIdx -> fallback == null ? null : fallback.findFile(specIdx, relPath, includeExcluded));
            if (found != null) {
                return found;
            }
            final DynamicMatch match = probeDynamicMatch(lookup, includeExcluded, null);
            return match == null ? null : match.node.toFile(match.slot.snapshot.rootDir);
        }

        /**
         * 在已索引的根目录中按优先级查找首个非目录文件的元数据指纹。
         * 若目标路径未命中，或命中槽位之前存在未索引位置，返回 {@code null} 交由调用方回退处理。
         */
        public @Nullable FileMetadata findFirstFileMetadata(final String relPath) {
            final LookupPath lookup = lookupPath(relPath);
            final String lower = lookup.lowercase();
            final int[] nonIndexed = this.nonIndexedSpecIndices;
            final int firstNonIndexed = nonIndexed.length == 0 ? Integer.MAX_VALUE : nonIndexed[0];
            final Object hit = this.routes.get(lower);
            if (hit == null) {
                final ConcurrentHashMap<String, RootSlot> dynamic = this.dynamicRoutes;
                if (dynamic == null) {
                    return null;
                }
                final RootSlot slot = dynamic.get(lower);
                if (slot == null || slot.specIndex >= firstNonIndexed) {
                    return null;
                }
                final IndexedNode node = slot.snapshot.lookupLiveDynamic(lookup);
                if (node == null || node.isDirectory()) {
                    dynamic.remove(lower, slot);
                    return null;
                }
                return new FileMetadata(
                        slot.snapshot.resolveNormalizedPath(node.relPath),
                        node.lastModified,
                        node.size);
            }

            if (hit instanceof RootSlot slot) {
                if (slot.specIndex >= firstNonIndexed) {
                    return null;
                }
                final IndexedNode node = slot.snapshot.lookup(lookup);
                if (node == null || node.isDirectory()) {
                    return null;
                }
                return new FileMetadata(
                        slot.snapshot.resolveNormalizedPath(node.relPath),
                        node.lastModified,
                        node.size);
            }

            final RootSlot[] slots = (RootSlot[]) hit;
            for (final RootSlot slot : slots) {
                if (slot.specIndex >= firstNonIndexed) {
                    return null;
                }
                final IndexedNode node = slot.snapshot.lookup(lookup);
                if (node != null && !node.isDirectory()) {
                    return new FileMetadata(
                            slot.snapshot.resolveNormalizedPath(node.relPath),
                            node.lastModified,
                            node.size);
                }
            }
            return null;
        }

        public long findFirstLastModified(final String relPath,
                                          final boolean includeExcluded,
                                          final @Nullable RouteFallback fallback) {
            final LookupPath lookup = lookupPath(relPath);
            final Object hit = this.routes.get(lookup.lowercase());
            final Long found = findFirstMerged(hit, this.nonIndexedSpecIndices,
                    slot -> {
                        if (!slot.matches(includeExcluded, null)) {
                            return null;
                        }
                        final IndexedNode node = slot.snapshot.lookup(lookup);
                        return (node != null && node.lastModified != 0L) ? node.lastModified : null;
                    },
                    specIdx -> {
                        if (fallback == null) {
                            return null;
                        }
                        final long ts = fallback.findLastModified(specIdx, relPath, includeExcluded);
                        return ts != 0L ? ts : null;
                    });
            return found == null ? 0L : found;
        }

        public @Nullable String findFirstRootFolderName(final String relPath, final @Nullable RouteFallback fallback) {
            final LookupPath lookup = lookupPath(relPath);
            final Object hit = this.routes.get(lookup.lowercase());
            return findFirstMerged(hit, this.unindexedDirectorySpecIndices,
                    slot -> (!slot.endsWithRes && slot.snapshot.lookup(lookup) != null) ? slot.folderName : null,
                    specIdx -> fallback == null ? null : fallback.findRootFolderName(specIdx, relPath));
        }

        public List<String> getPathsInDir(final String dir,
                                          final String suffix,
                                          final boolean relative,
                                          final @Nullable RouteFallback fallback) {
            final String normalizedDir = normalize(dir);
            final Object matching = normalizedDir.isEmpty()
                    ? this.indexedSlots
                    : this.routes.get(toLowerCaseIfNeeded(normalizedDir));
            final int[] nonIndexed = this.nonIndexedSpecIndices;

            if (relative) {
                final LinkedHashSet<String> seen = new LinkedHashSet<>();
                final LinkedHashSet<String> result = new LinkedHashSet<>();
                visitMerged(matching, nonIndexed, slot -> {
                    final IndexedNode[] nodes = slot.snapshot.childrenNodes(normalizedDir);
                    if (nodes == null) {
                        return;
                    }
                    final String rootAbsolute = slot.rootAbsolutePath;
                    for (final IndexedNode node : nodes) {
                        final String name = baseName(node.relPath);
                        if (!name.endsWith(suffix) || !seen.add(dir + "/" + name)) {
                            continue;
                        }
                        result.add(stripRootPrefix(node.toFile(slot.snapshot.rootDir).getAbsolutePath(), rootAbsolute));
                    }
                }, specIdx -> {
                    if (fallback == null) {
                        return;
                    }
                    final List<Entry> children = fallback.listChildren(specIdx, dir);
                    if (children.isEmpty()) {
                        return;
                    }
                    if (fallback.isAbsoluteAndCwd(specIdx)) {
                        for (final Entry child : children) {
                            final String name = child.file().getName();
                            if (name.endsWith(suffix) && seen.add(dir + "/" + name)) {
                                result.add(child.file().getAbsolutePath());
                            }
                        }
                    } else {
                        final String rootPath = fallback.directoryRootPath(specIdx);
                        final String rootAbsolute = rootPath == null ? null : new File(rootPath).getAbsolutePath();
                        for (final Entry child : children) {
                            final String name = child.file().getName();
                            if (!name.endsWith(suffix) || !seen.add(dir + "/" + name)) {
                                continue;
                            }
                            final String abs = child.file().getAbsolutePath();
                            result.add(rootAbsolute == null ? abs : stripRootPrefix(abs, rootAbsolute));
                        }
                    }
                });
                return new ArrayList<>(result);
            }

            final List<String> result = new ArrayList<>();
            visitMerged(matching, nonIndexed, slot -> {
                final IndexedNode[] nodes = slot.snapshot.childrenNodes(normalizedDir);
                if (nodes == null) {
                    return;
                }
                for (final IndexedNode node : nodes) {
                    if (baseName(node.relPath).endsWith(suffix)) {
                        result.add(node.toFile(slot.snapshot.rootDir).getAbsolutePath());
                    }
                }
            }, specIdx -> {
                if (fallback == null) {
                    return;
                }
                for (final Entry child : fallback.listChildren(specIdx, dir)) {
                    if (child.file().getName().endsWith(suffix)) {
                        result.add(child.file().getAbsolutePath());
                    }
                }
            });
            return result;
        }

        public List<String> getSubdirectories(final String dir, final @Nullable RouteFallback fallback) {
            final String normalizedDir = normalize(dir);
            final Object matching = normalizedDir.isEmpty()
                    ? this.indexedSlots
                    : this.routes.get(toLowerCaseIfNeeded(normalizedDir));
            final int[] nonIndexed = this.nonIndexedSpecIndices;

            final LinkedHashSet<String> result = new LinkedHashSet<>();
            visitMerged(matching, nonIndexed, slot -> {
                final IndexedNode[] nodes = slot.snapshot.childrenNodes(normalizedDir);
                if (nodes == null) {
                    return;
                }
                for (final IndexedNode node : nodes) {
                    if (!node.isDirectory()) {
                        continue;
                    }
                    final String name = baseName(node.relPath);
                    if (!name.startsWith(".") && !node.toFile(slot.snapshot.rootDir).isHidden()) {
                        result.add(dir + "/" + name);
                    }
                }
            }, specIdx -> {
                if (fallback == null) {
                    return;
                }
                for (final Entry child : fallback.listChildren(specIdx, dir)) {
                    final String name = child.file().getName();
                    if (child.directory() && !child.file().isHidden() && !name.startsWith(".")) {
                        result.add(dir + "/" + name);
                    }
                }
            });
            return new ArrayList<>(result);
        }

        int indexedRouteCountForTests() {
            return this.routes.size();
        }

        int singleHitRouteCountForTests() {
            int count = 0;
            for (final Object value : this.routes.values()) {
                if (value instanceof RootSlot) {
                    count++;
                }
            }
            return count;
        }

        int multiHitRouteCountForTests() {
            int count = 0;
            for (final Object value : this.routes.values()) {
                if (value instanceof RootSlot[]) {
                    count++;
                }
            }
            return count;
        }

        @FunctionalInterface
        private interface SlotFinder<T, E extends Exception> {

            @Nullable
            T find(RootSlot slot) throws E;

        }

        @FunctionalInterface
        private interface NonIndexedFinder<T, E extends Exception> {

            @Nullable
            T find(int specIndex) throws E;

        }

        @FunctionalInterface
        private interface SlotVisitor<E extends Exception> { void accept(RootSlot slot) throws E; }

        @FunctionalInterface
        private interface NonIndexedVisitor<E extends Exception> { void accept(int specIndex) throws E; }

        private static <T, E extends Exception> @Nullable T findFirstMerged(final @Nullable Object hit,
                                                                            final int[] nonIndexed,
                                                                            final SlotFinder<T, E> onSlot,
                                                                            final NonIndexedFinder<T, E> onNonIndexed)
                throws E {
            if (hit == null) {
                for (final int specIdx : nonIndexed) {
                    final T result = onNonIndexed.find(specIdx);
                    if (result != null) {
                        return result;
                    }
                }
                return null;
            }
            if (hit instanceof RootSlot slot) {
                int j = 0;
                while (j < nonIndexed.length && nonIndexed[j] < slot.specIndex) {
                    final T result = onNonIndexed.find(nonIndexed[j++]);
                    if (result != null) {
                        return result;
                    }
                }
                final T slotResult = onSlot.find(slot);
                if (slotResult != null) {
                    return slotResult;
                }
                while (j < nonIndexed.length) {
                    final T result = onNonIndexed.find(nonIndexed[j++]);
                    if (result != null) {
                        return result;
                    }
                }
                return null;
            }
            final RootSlot[] slots = (RootSlot[]) hit;
            int i = 0;
            int j = 0;
            while (i < slots.length || j < nonIndexed.length) {
                final boolean takeSlot = i < slots.length
                        && (j >= nonIndexed.length || slots[i].specIndex < nonIndexed[j]);
                final T result = takeSlot ? onSlot.find(slots[i++]) : onNonIndexed.find(nonIndexed[j++]);
                if (result != null) {
                    return result;
                }
            }
            return null;
        }

        private static <E extends Exception> void visitMerged(final @Nullable Object hit,
                                                              final int[] nonIndexed,
                                                              final SlotVisitor<E> onSlot,
                                                              final NonIndexedVisitor<E> onNonIndexed)
                throws E {
            if (hit == null) {
                for (final int specIdx : nonIndexed) {
                    onNonIndexed.accept(specIdx);
                }
                return;
            }
            if (hit instanceof RootSlot slot) {
                int j = 0;
                while (j < nonIndexed.length && nonIndexed[j] < slot.specIndex) {
                    onNonIndexed.accept(nonIndexed[j++]);
                }
                onSlot.accept(slot);
                while (j < nonIndexed.length) {
                    onNonIndexed.accept(nonIndexed[j++]);
                }
                return;
            }
            final RootSlot[] slots = (RootSlot[]) hit;
            int i = 0;
            int j = 0;
            while (i < slots.length || j < nonIndexed.length) {
                final boolean takeSlot = i < slots.length
                        && (j >= nonIndexed.length || slots[i].specIndex < nonIndexed[j]);
                if (takeSlot) {
                    onSlot.accept(slots[i++]);
                } else {
                    onNonIndexed.accept(nonIndexed[j++]);
                }
            }
        }

        private record DynamicMatch(
                RootSlot slot,
                IndexedNode node
        ) {
        }

        private ConcurrentHashMap<String, RootSlot> getOrCreateDynamicRoutes() {
            ConcurrentHashMap<String, RootSlot> map = this.dynamicRoutes;
            if (map == null) {
                synchronized (this) {
                    map = this.dynamicRoutes;
                    if (map == null) {
                        map = new ConcurrentHashMap<>();
                        this.dynamicRoutes = map;
                    }
                }
            }
            return map;
        }

        private @Nullable InputStream probeDynamicOpen(final LookupPath lookup,
                                                       final boolean includeExcluded,
                                                       final @Nullable String locationFilter,
                                                       final @Nullable IntConsumer matchedSpecIndex)
                throws IOException {
            if (!isSafeRelativePath(lookup.normalized)) {
                return null;
            }
            final String lower = lookup.lowercase();
            final ConcurrentHashMap<String, RootSlot> dynamic = this.dynamicRoutes;
            if (dynamic != null) {
                final RootSlot cachedSlot = dynamic.get(lower);
                if (cachedSlot != null && cachedSlot.matches(includeExcluded, locationFilter)) {
                    final InputStream stream = openLiveDynamic(cachedSlot, lookup, dynamic, lower);
                    if (stream != null) {
                        if (matchedSpecIndex != null) {
                            matchedSpecIndex.accept(cachedSlot.specIndex);
                        }
                        return stream;
                    }
                }
            }

            // 按 specIndex 升序扫描，确保高优先级目录新建父目录时仍覆盖低优先级目录。
            for (final RootSlot slot : this.indexedSlots) {
                if (!slot.matches(includeExcluded, locationFilter)) {
                    continue;
                }
                final IndexedNode node = slot.snapshot.probeAndRegisterDynamicFile(lookup);
                if (node == null) {
                    continue;
                }
                try {
                    final InputStream stream = new BufferedInputStream(
                            new FileInputStream(node.toFile(slot.snapshot.rootDir)));
                    if (includeExcluded && locationFilter == null) {
                        getOrCreateDynamicRoutes().putIfAbsent(lower, slot);
                    }
                    if (matchedSpecIndex != null) {
                        matchedSpecIndex.accept(slot.specIndex);
                    }
                    return stream;
                } catch (final FileNotFoundException e) {
                    slot.snapshot.evictDynamicIfPresent(lookup);
                    if (dynamic != null) {
                        dynamic.remove(lower, slot);
                    }
                }
            }
            return null;
        }

        private static @Nullable InputStream openLiveDynamic(final RootSlot slot,
                                                             final LookupPath lookup,
                                                             final ConcurrentHashMap<String, RootSlot> dynamic,
                                                             final String lower)
                throws IOException {
            final IndexedNode live = slot.snapshot.lookupLiveDynamic(lookup);
            if (live == null) {
                dynamic.remove(lower, slot);
                return null;
            }
            try {
                return new BufferedInputStream(new FileInputStream(live.toFile(slot.snapshot.rootDir)));
            } catch (final FileNotFoundException e) {
                slot.snapshot.evictDynamicIfPresent(lookup);
                dynamic.remove(lower, slot);
                return null;
            }
        }

        private @Nullable DynamicMatch probeDynamicMatch(final LookupPath lookup,
                                                         final boolean includeExcluded,
                                                         final @Nullable String locationFilter) {
            if (!isSafeRelativePath(lookup.normalized)) {
                return null;
            }
            final String lower = lookup.lowercase();
            final ConcurrentHashMap<String, RootSlot> dynamic = this.dynamicRoutes;
            if (dynamic != null) {
                final RootSlot cachedSlot = dynamic.get(lower);
                if (cachedSlot != null && cachedSlot.matches(includeExcluded, locationFilter)) {
                    final IndexedNode live = cachedSlot.snapshot.lookupLiveDynamic(lookup);
                    if (live != null) {
                        return new DynamicMatch(cachedSlot, live);
                    }
                    dynamic.remove(lower, cachedSlot);
                }
            }

            for (final RootSlot slot : this.indexedSlots) {
                if (!slot.matches(includeExcluded, locationFilter)) {
                    continue;
                }
                final IndexedNode node = slot.snapshot.probeAndRegisterDynamicFile(lookup);
                if (node != null) {
                    if (includeExcluded && locationFilter == null) {
                        getOrCreateDynamicRoutes().putIfAbsent(lower, slot);
                    }
                    return new DynamicMatch(slot, node);
                }
            }
            return null;
        }

        private static String stripRootPrefix(final String absolutePath, final String rootAbsolute) {
            final Path root = Path.of(rootAbsolute).toAbsolutePath().normalize();
            final Path file = Path.of(absolutePath).toAbsolutePath().normalize();
            try {
                return ResourcePaths.normalize(root.relativize(file).toString());
            } catch (final IllegalArgumentException ignored) {
                return ResourcePaths.normalize(absolutePath);
            }
        }

    }

    private static final class RootSnapshot {

        private static final RootSnapshot UNINDEXED         = new RootSnapshot();
        private static final RootSnapshot MISSING_DIRECTORY = new RootSnapshot();

        private final File   rootDir;
        private final String normalizedRootPrefix;

        private final Map<String, IndexedNode>   entries;
        private final Map<String, IndexedNode>   lowercaseEntries;
        private final Map<String, IndexedNode[]> children;
        private final Map<String, IndexedNode[]> lowercaseChildren;

        private volatile @Nullable ConcurrentMap<String, byte[]>          prefetched;
        private volatile @Nullable ConcurrentHashMap<String, IndexedNode> dynamicEntries;

        private RootSnapshot() {
            this.rootDir = new File("");
            this.normalizedRootPrefix = "";
            this.entries = Map.of();
            this.lowercaseEntries = Map.of();
            this.children = Map.of();
            this.lowercaseChildren = Map.of();
        }

        private RootSnapshot(final File rootDir,
                             final Map<String, IndexedNode> entries,
                             final Map<String, IndexedNode[]> children) {
            this.rootDir = rootDir;
            this.normalizedRootPrefix = buildNormalizedRootPrefix(rootDir);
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
            Map<String, IndexedNode[]> mixedCaseChildren = null;
            for (final Map.Entry<String, IndexedNode[]> entry : children.entrySet()) {
                final String dirKey = entry.getKey();
                final String lowerDir = toLowerCaseIfNeeded(dirKey);
                if (!lowerDir.equals(dirKey)) {
                    if (mixedCaseChildren == null) {
                        mixedCaseChildren = new HashMap<>(16);
                    }
                    mixedCaseChildren.merge(lowerDir, entry.getValue(), RootSnapshot::mergeSortedNodes);
                }
            }
            this.lowercaseChildren = mixedCaseChildren == null ? Map.of() : mixedCaseChildren;
        }

        private static IndexedNode[] mergeSortedNodes(final IndexedNode[] a, final IndexedNode[] b) {
            final IndexedNode[] merged = Arrays.copyOf(a, a.length + b.length);
            System.arraycopy(b, 0, merged, a.length, b.length);
            Arrays.sort(merged, Comparator.comparing(node -> node.relPath));
            return merged;
        }

        private static String buildNormalizedRootPrefix(final File rootDir) {
            if (rootDir == null) {
                return "";
            }
            final String normalized = rootDir.toPath().toAbsolutePath().normalize().toString();
            if (normalized.isEmpty()) {
                return "";
            }
            final char last = normalized.charAt(normalized.length() - 1);
            return (last == File.separatorChar || last == '/') ? normalized : normalized + File.separatorChar;
        }

        private String resolveNormalizedPath(final String relPath) {
            if (File.separatorChar == '/') {
                return normalizedRootPrefix + relPath;
            }
            return normalizedRootPrefix + relPath.replace('/', File.separatorChar);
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

        private @Nullable IndexedNode lookup(final LookupPath path) {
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
            final IndexedNode mixed = lowercaseEntries.isEmpty() ? null : lowercaseEntries.get(lower);
            if (mixed != null) {
                return mixed;
            }
            return lookupLiveDynamic(path);
        }

        private ConcurrentHashMap<String, IndexedNode> getOrCreateDynamicEntries() {
            ConcurrentHashMap<String, IndexedNode> map = this.dynamicEntries;
            if (map == null) {
                synchronized (this) {
                    map = this.dynamicEntries;
                    if (map == null) {
                        map = new ConcurrentHashMap<>();
                        this.dynamicEntries = map;
                    }
                }
            }
            return map;
        }

        private @Nullable IndexedNode lookupLiveDynamic(final LookupPath path) {
            final ConcurrentHashMap<String, IndexedNode> dynamic = this.dynamicEntries;
            if (dynamic == null) {
                return null;
            }
            final String lower = path.lowercase();
            final IndexedNode node = dynamic.get(lower);
            if (node == null) {
                return null;
            }
            final File file = node.toFile(rootDir);
            if (!file.isFile()) {
                dynamic.remove(lower, node);
                return null;
            }
            final long currentModified = file.lastModified();
            final long currentSize = file.length();
            if (currentModified == node.lastModified && currentSize == node.size) {
                return node;
            }
            final IndexedNode refreshed = new IndexedNode(node.relPath, currentModified, currentSize);
            dynamic.replace(lower, node, refreshed);
            return refreshed;
        }

        private @Nullable IndexedNode probeAndRegisterDynamicFile(final LookupPath path) {
            if (this == UNINDEXED || this == MISSING_DIRECTORY || !isSafeRelativePath(path.normalized)) {
                return null;
            }
            final IndexedNode live = lookupLiveDynamic(path);
            if (live != null) {
                return live;
            }
            final Entry direct = directEntry(rootDir, path.normalized);
            if (direct == null || direct.directory()) {
                return null;
            }
            final IndexedNode node = new IndexedNode(path.normalized, direct.lastModified(), direct.size());
            getOrCreateDynamicEntries().put(path.lowercase(), node);
            return node;
        }

        private boolean evictDynamicIfPresent(final LookupPath path) {
            final ConcurrentHashMap<String, IndexedNode> dynamic = this.dynamicEntries;
            return dynamic != null && dynamic.remove(path.lowercase()) != null;
        }

        private IndexedNode @Nullable [] childrenNodes(final String relDir) {
            IndexedNode[] nodes = children.get(relDir);
            if (nodes != null) {
                return nodes.length == 0 ? null : nodes;
            }
            final String lower = toLowerCaseIfNeeded(relDir);
            if (!lower.equals(relDir)) {
                nodes = children.get(lower);
                if (nodes != null) {
                    return nodes.length == 0 ? null : nodes;
                }
            }
            if (!lowercaseChildren.isEmpty()) {
                nodes = lowercaseChildren.get(lower);
                if (nodes != null) {
                    return nodes.length == 0 ? null : nodes;
                }
            }
            return null;
        }

        private List<Entry> children(final String relDir) {
            final IndexedNode[] nodes = childrenNodes(relDir);
            if (nodes == null) {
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
