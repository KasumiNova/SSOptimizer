package github.kasuminova.ssoglib.pipeline;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

public final class ModResourceResolver {

    private static final Logger LOGGER = Logger.getLogger(ModResourceResolver.class);

    private static final int MAX_INDEX_WORKERS = 16;

    private record GraphicsRoot(Path root, Path graphicsDir) {
    }

    private record IndexedFile(String relativePath, String lowerPath, Path file) {
    }

    public record ResolvedResource(
            Path file,
            String sourcePathKey,
            long sizeBytes,
            long lastModifiedMillis
    ) {
    }

    private final List<Path>        rootsLowToHigh;
    private final Map<String, Path> graphicsExactIndex;
    private final Map<String, Path> graphicsLowerIndex;

    private ModResourceResolver(List<Path> rootsLowToHigh,
                                Map<String, Path> graphicsExactIndex,
                                Map<String, Path> graphicsLowerIndex) {
        this.rootsLowToHigh = rootsLowToHigh;
        this.graphicsExactIndex = graphicsExactIndex;
        this.graphicsLowerIndex = graphicsLowerIndex;
    }

    /**
     * 按覆盖优先级从低到高扫描全部资源根目录的 {@code graphics/} 子树。
     * 后传入的根目录会覆盖先传入的根目录中同名相对路径。
     */
    public static ModResourceResolver index(@Nullable List<Path> rootsLowToHigh) {
        List<Path> validRoots = new ArrayList<>();
        if (rootsLowToHigh != null) {
            for (Path root : rootsLowToHigh) {
                if (root == null) {
                    continue;
                }
                Path normalized = root.toAbsolutePath().normalize();
                if (Files.isDirectory(normalized) && !validRoots.contains(normalized)) {
                    validRoots.add(normalized);
                }
            }
        }

        List<GraphicsRoot> graphicsRoots = new ArrayList<>(validRoots.size());
        for (Path root : validRoots) {
            Path graphicsDir = root.resolve("graphics");
            if (Files.isDirectory(graphicsDir)) {
                graphicsRoots.add(new GraphicsRoot(root, graphicsDir));
            }
        }

        if (graphicsRoots.isEmpty()) {
            return new ModResourceResolver(validRoots, Map.of(), Map.of());
        }

        List<List<IndexedFile>> perRootResults = scanGraphicsRoots(graphicsRoots);

        int totalEntries = 0;
        for (List<IndexedFile> entries : perRootResults) {
            totalEntries += entries.size();
        }
        int initialCapacity = Math.max(16, (int) (totalEntries / 0.75f) + 1);
        Map<String, Path> exactIndex = new HashMap<>(initialCapacity);
        Map<String, Path> lowerIndex = new HashMap<>(initialCapacity);

        // 严格按低到高优先级顺序合并，保证高优先级根目录覆盖低优先级同名相对路径。
        for (List<IndexedFile> entries : perRootResults) {
            for (IndexedFile entry : entries) {
                exactIndex.put(entry.relativePath(), entry.file());
                lowerIndex.put(entry.lowerPath(), entry.file());
            }
        }
        return new ModResourceResolver(validRoots, exactIndex, lowerIndex);
    }

    static ModResourceResolver withoutGraphicsIndex(@Nullable List<Path> rootsLowToHigh) {
        List<Path> validRoots = new ArrayList<>();
        if (rootsLowToHigh != null) {
            for (Path root : rootsLowToHigh) {
                if (root == null) {
                    continue;
                }
                Path normalized = root.toAbsolutePath().normalize();
                if (Files.isDirectory(normalized) && !validRoots.contains(normalized)) {
                    validRoots.add(normalized);
                }
            }
        }
        return new ModResourceResolver(validRoots, Map.of(), Map.of());
    }

    private static List<List<IndexedFile>> scanGraphicsRoots(List<GraphicsRoot> graphicsRoots) {
        int dirCount = graphicsRoots.size();
        if (dirCount == 1) {
            GraphicsRoot single = graphicsRoots.get(0);
            return List.of(scanSingleGraphicsRoot(single.root(), single.graphicsDir()));
        }

        int workerCount = Math.max(1, Math.min(Math.min(MAX_INDEX_WORKERS, Runtime.getRuntime().availableProcessors()), dirCount));
        AtomicInteger threadId = new AtomicInteger(1);
        ExecutorService pool = Executors.newFixedThreadPool(workerCount, runnable -> {
            Thread thread = new Thread(runnable, "SSO-Glib-Index-" + threadId.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });

        List<Future<List<IndexedFile>>> futures = new ArrayList<>(dirCount);
        boolean interrupted = false;
        try {
            for (GraphicsRoot target : graphicsRoots) {
                futures.add(pool.submit(() -> scanSingleGraphicsRoot(target.root(), target.graphicsDir())));
            }

            List<List<IndexedFile>> results = new ArrayList<>(dirCount);
            for (int i = 0; i < dirCount; i++) {
                GraphicsRoot target = graphicsRoots.get(i);
                try {
                    results.add(futures.get(i).get());
                } catch (InterruptedException e) {
                    interrupted = true;
                    Thread.currentThread().interrupt();
                    LOGGER.warn("[SSO-GraphicsLib] 并行扫描模组贴图目录被中断，已跳过剩余目录: " + target.graphicsDir());
                    break;
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    LOGGER.warn("[SSO-GraphicsLib] 并行扫描模组贴图目录失败，已跳过: "
                            + target.graphicsDir() + " (" + cause.getMessage() + ")");
                    results.add(List.of());
                }
            }
            return results;
        } finally {
            if (interrupted) {
                pool.shutdownNow();
            } else {
                pool.shutdown();
            }
        }
    }

    private static List<IndexedFile> scanSingleGraphicsRoot(Path root, Path graphicsDir) {
        List<IndexedFile> entries = new ArrayList<>(256);
        try {
            Files.walkFileTree(graphicsDir, new SimpleFileVisitor<>() {

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (attrs.isRegularFile()) {
                        String rel = normalizeRelativePath(root.relativize(file).toString());
                        if (rel != null) {
                            entries.add(new IndexedFile(rel, rel.toLowerCase(Locale.ROOT), file));
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    LOGGER.warn("[SSO-GraphicsLib] 访问模组贴图文件失败，已跳过: " + file + " (" + exc.getMessage() + ")");
                    return FileVisitResult.CONTINUE;
                }

            });
        } catch (IOException e) {
            LOGGER.warn("[SSO-GraphicsLib] 扫描模组贴图目录失败，已跳过: " + graphicsDir + " (" + e.getMessage() + ")");
        }
        return entries;
    }

    public @Nullable ResolvedResource resolve(@Nullable String relativePath) {
        String normalized = normalizeRelativePath(relativePath);
        if (normalized == null) {
            return null;
        }
        Path found = graphicsExactIndex.get(normalized);
        if (found == null && normalized.regionMatches(true, 0, "graphics/", 0, 9)) {
            found = graphicsLowerIndex.get(normalized.toLowerCase(Locale.ROOT));
        }
        if (found == null) {
            for (int i = rootsLowToHigh.size() - 1; i >= 0; i--) {
                Path root = rootsLowToHigh.get(i);
                Path candidate = root.resolve(normalized).normalize();
                if (!candidate.startsWith(root)) {
                    continue;
                }
                if (Files.isRegularFile(candidate)) {
                    found = candidate;
                    break;
                }
            }
        }
        if (found == null) {
            return null;
        }
        try {
            BasicFileAttributes attrs = Files.readAttributes(found, BasicFileAttributes.class);
            if (!attrs.isRegularFile()) {
                return null;
            }
            return new ResolvedResource(
                    found,
                    found.toAbsolutePath().normalize().toString().replace('\\', '/'),
                    attrs.size(),
                    attrs.lastModifiedTime().toMillis()
            );
        } catch (IOException e) {
            LOGGER.warn("[SSO-GraphicsLib] 读取源贴图文件属性失败: " + found + " (" + e.getMessage() + ")");
            return null;
        }
    }

    public int indexedFileCount() {
        return graphicsExactIndex.size();
    }

    public static @Nullable String normalizeRelativePath(@Nullable String path) {
        if (path == null || path.isEmpty()) {
            return null;
        }
        String unified = path.replace('\\', '/');
        int start = 0;
        while (start < unified.length() && unified.charAt(start) == '/') {
            start++;
        }
        if (start > 0) {
            unified = unified.substring(start);
        }
        if (unified.isEmpty() || containsParentTraversalSegment(unified)) {
            return null;
        }
        return unified;
    }

    private static boolean containsParentTraversalSegment(String path) {
        int start = 0;
        int len = path.length();
        while (start <= len) {
            int slash = path.indexOf('/', start);
            int end = slash < 0 ? len : slash;
            if (end - start == 2 && path.charAt(start) == '.' && path.charAt(start + 1) == '.') {
                return true;
            }
            if (slash < 0) {
                break;
            }
            start = slash + 1;
        }
        return false;
    }

}
