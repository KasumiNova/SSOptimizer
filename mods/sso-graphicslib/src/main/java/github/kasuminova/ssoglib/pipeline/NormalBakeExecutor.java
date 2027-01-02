package github.kasuminova.ssoglib.pipeline;

import github.kasuminova.ssoglib.init.GlibModInitializer;
import org.apache.log4j.Logger;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class NormalBakeExecutor {

    private static final Logger LOGGER = Logger.getLogger(NormalBakeExecutor.class);

    private static final int    MAX_WORKERS         = 16;
    private static final int    MIN_VALID_PNG_BYTES = 24;
    private static final String INDEX_FILE_NAME     = "normal-cache-index.tsv";

    private static volatile ModResourceResolver cachedResolver;

    private static volatile CompletableFuture<ModResourceResolver> resolverFuture;

    private static volatile NormalCacheIndex cachedIndex;

    public enum BakeStatus {
        CACHE_HIT,
        LEGACY_CACHE_ADOPTED,
        BAKED,
        NEEDS_GL_FALLBACK,
        FAILED
    }

    public record BakeTask(String spritePath, String cacheRelPath) {
    }

    public record SpecCandidate(
            String key,
            String spriteName,
            int typeOrdinal,
            int frame,
            boolean autoGenAllowed,
            boolean autoGenOverride
    ) {
    }

    public record BakeResult(BakeTask task, BakeStatus status, int width, int height) {

        public boolean isReadyOnDisk() {
            return (status == BakeStatus.CACHE_HIT
                    || status == BakeStatus.LEGACY_CACHE_ADOPTED
                    || status == BakeStatus.BAKED)
                    && width > 0
                    && height > 0;
        }

    }

    private NormalBakeExecutor() {
    }

    /**
     * 供位于沙盒类加载器中的 Mixin 调用，仅接受字符串路径参数以避免沙盒类直接接触 {@code java.nio.file.*}。
     */
    public static List<BakeResult> executeBatchForModPaths(List<BakeTask> tasks,
                                                           String graphicsLibPath,
                                                           List<String> enabledModPaths,
                                                           boolean legacyCacheValid,
                                                           Runnable onProgressTick) {
        if (tasks == null || tasks.isEmpty()) {
            return List.of();
        }
        if (graphicsLibPath == null || graphicsLibPath.isEmpty()) {
            List<BakeResult> fallback = new ArrayList<>(tasks.size());
            for (BakeTask task : tasks) {
                fallback.add(new BakeResult(task, BakeStatus.NEEDS_GL_FALLBACK, 0, 0));
            }
            return fallback;
        }
        Path graphicsLibRoot = Path.of(graphicsLibPath).toAbsolutePath().normalize();
        ModResourceResolver resolver = getOrBuildResolver(enabledModPaths);
        NormalCacheIndex index = getOrLoadCacheIndex();
        List<BakeResult> results = executeBatch(tasks, graphicsLibRoot, resolver, index, legacyCacheValid, onProgressTick);
        saveCacheIndexIfDirty(index);
        return results;
    }

    public static BakeResult bakeSingleForModPaths(String spritePath,
                                                   String cacheRelPath,
                                                   String graphicsLibPath,
                                                   List<String> enabledModPaths,
                                                   boolean legacyCacheValid) {
        BakeTask task = new BakeTask(spritePath, cacheRelPath);
        if (graphicsLibPath == null || graphicsLibPath.isEmpty()) {
            return new BakeResult(task, BakeStatus.NEEDS_GL_FALLBACK, 0, 0);
        }
        Path graphicsLibRoot = Path.of(graphicsLibPath).toAbsolutePath().normalize();
        ModResourceResolver resolver = getOrBuildResolver(enabledModPaths);
        NormalCacheIndex index = getOrLoadCacheIndex();
        BakeResult result = bakeSingleToCache(spritePath, cacheRelPath, graphicsLibRoot, resolver, index, legacyCacheValid);
        saveCacheIndexIfDirty(index);
        return result;
    }

    public static void warmUpResolverAsync(List<String> enabledModPaths) {
        if (cachedResolver != null || resolverFuture != null) {
            return;
        }
        List<String> pathsCopy = enabledModPaths != null ? new ArrayList<>(enabledModPaths) : List.of();
        CompletableFuture<ModResourceResolver> created;
        synchronized (NormalBakeExecutor.class) {
            if (cachedResolver != null || resolverFuture != null) {
                return;
            }
            created = new CompletableFuture<>();
            resolverFuture = created;
        }
        Thread warmupThread = new Thread(() -> {
            try {
                ModResourceResolver built = buildAndCacheResolver(pathsCopy);
                created.complete(built);
            } catch (Throwable t) {
                LOGGER.warn("[SSO-GraphicsLib] 后台预热源贴图磁盘索引失败，后续将转为同步构建: " + t.getMessage());
                synchronized (NormalBakeExecutor.class) {
                    if (resolverFuture == created) {
                        resolverFuture = null;
                    }
                }
                created.completeExceptionally(t);
            }
        }, "SSO-Glib-ResolverWarmup");
        warmupThread.setDaemon(true);
        try {
            warmupThread.start();
        } catch (Throwable t) {
            LOGGER.warn("[SSO-GraphicsLib] 启动源贴图磁盘索引预热线程失败，后续将转为同步构建: " + t.getMessage());
            synchronized (NormalBakeExecutor.class) {
                if (resolverFuture == created) {
                    resolverFuture = null;
                }
            }
            created.completeExceptionally(t);
        }
    }

    static List<Path> buildRootsLowToHigh(List<String> enabledModPaths) {
        List<Path> rootsLowToHigh = new ArrayList<>((enabledModPaths != null ? enabledModPaths.size() : 0) + 2);
        Path gameRoot = GlibModInitializer.gameRootDir();
        if (gameRoot != null) {
            Path coreDir = gameRoot.resolve("starsector-core");
            if (Files.isDirectory(coreDir)) {
                rootsLowToHigh.add(coreDir);
            }
            rootsLowToHigh.add(gameRoot);
        }
        if (enabledModPaths != null) {
            for (String pathStr : enabledModPaths) {
                if (pathStr != null && !pathStr.isEmpty()) {
                    rootsLowToHigh.add(Path.of(pathStr));
                }
            }
        }
        return rootsLowToHigh;
    }

    private static ModResourceResolver getOrBuildResolver(List<String> enabledModPaths) {
        ModResourceResolver existing = cachedResolver;
        if (existing != null) {
            return existing;
        }
        CompletableFuture<ModResourceResolver> pending = resolverFuture;
        if (pending != null) {
            ModResourceResolver awaited = awaitPendingResolver(pending, enabledModPaths);
            if (awaited != null) {
                return awaited;
            }
        }
        synchronized (NormalBakeExecutor.class) {
            if (cachedResolver != null) {
                return cachedResolver;
            }
            pending = resolverFuture;
            if (pending == null) {
                return buildAndCacheResolver(enabledModPaths);
            }
        }
        ModResourceResolver awaited = awaitPendingResolver(pending, enabledModPaths);
        if (awaited != null) {
            return awaited;
        }
        synchronized (NormalBakeExecutor.class) {
            if (cachedResolver != null) {
                return cachedResolver;
            }
            if (resolverFuture != null) {
                return ModResourceResolver.withoutGraphicsIndex(buildRootsLowToHigh(enabledModPaths));
            }
            return buildAndCacheResolver(enabledModPaths);
        }
    }

    private static ModResourceResolver awaitPendingResolver(CompletableFuture<ModResourceResolver> pending,
                                                            List<String> enabledModPaths) {
        try {
            return pending.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.warn("[SSO-GraphicsLib] 等待后台源贴图索引预热被中断，本次临时使用按路径直查解析器");
            return ModResourceResolver.withoutGraphicsIndex(buildRootsLowToHigh(enabledModPaths));
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            LOGGER.warn("[SSO-GraphicsLib] 获取后台预热源贴图索引失败，将转为同步构建: " + cause.getMessage());
            return null;
        }
    }

    private static ModResourceResolver buildAndCacheResolver(List<String> enabledModPaths) {
        ModResourceResolver built = ModResourceResolver.index(buildRootsLowToHigh(enabledModPaths));
        cachedResolver = built;
        LOGGER.info("[SSO-GraphicsLib] 已建立源贴图磁盘索引: 文件数=" + built.indexedFileCount());
        return built;
    }

    private static NormalCacheIndex getOrLoadCacheIndex() {
        NormalCacheIndex existing = cachedIndex;
        if (existing != null) {
            return existing;
        }
        synchronized (NormalBakeExecutor.class) {
            if (cachedIndex != null) {
                return cachedIndex;
            }
            Path indexPath = resolveIndexPath();
            NormalCacheIndex loaded = NormalCacheIndex.load(indexPath);
            cachedIndex = loaded;
            return loaded;
        }
    }

    private static void saveCacheIndexIfDirty(NormalCacheIndex index) {
        if (index == null || !index.isDirty()) {
            return;
        }
        Path indexPath = resolveIndexPath();
        if (indexPath == null) {
            return;
        }
        try {
            index.save(indexPath);
        } catch (IOException e) {
            LOGGER.warn("[SSO-GraphicsLib] 保存增量法线缓存索引失败: " + indexPath + " (" + e.getMessage() + ")");
        }
    }

    private static Path resolveIndexPath() {
        Path configDir = GlibModInitializer.configDir();
        return configDir != null ? configDir.resolve(INDEX_FILE_NAME) : null;
    }

    public static List<BakeResult> executeBatch(List<BakeTask> tasks,
                                                Path graphicsLibRoot,
                                                ModResourceResolver resolver,
                                                NormalCacheIndex index,
                                                boolean legacyCacheValid,
                                                Runnable onProgressTick) {
        int total = tasks.size();
        if (total == 0) {
            return List.of();
        }
        try {
            Files.createDirectories(graphicsLibRoot.resolve("cache"));
        } catch (IOException e) {
            LOGGER.error("[SSO-GraphicsLib] 创建 GraphicsLib 缓存目录失败，回退 GL 路径: " + e.getMessage());
            List<BakeResult> fallback = new ArrayList<>(total);
            for (BakeTask task : tasks) {
                fallback.add(new BakeResult(task, BakeStatus.NEEDS_GL_FALLBACK, 0, 0));
            }
            return fallback;
        }

        BakeResult[] results = new BakeResult[total];
        int workers = resolveWorkerCount(total);
        if (workers <= 1) {
            NormalMapBaker.ScratchBuffers scratch = new NormalMapBaker.ScratchBuffers();
            try (FastPngEncoder encoder = new FastPngEncoder()) {
                for (int i = 0; i < total; i++) {
                    results[i] = processSingle(tasks.get(i), graphicsLibRoot, resolver, index, legacyCacheValid, scratch, encoder);
                    if ((i & 15) == 0 && onProgressTick != null) {
                        onProgressTick.run();
                    }
                }
            }
            return arrayToList(results);
        }

        AtomicInteger nextIndex = new AtomicInteger(0);
        AtomicInteger threadId = new AtomicInteger(1);
        CountDownLatch done = new CountDownLatch(workers);
        ExecutorService pool = Executors.newFixedThreadPool(workers, runnable -> {
            Thread thread = new Thread(runnable, "SSO-Glib-Bake-" + threadId.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });

        for (int w = 0; w < workers; w++) {
            pool.execute(() -> {
                NormalMapBaker.ScratchBuffers scratch = new NormalMapBaker.ScratchBuffers();
                try (FastPngEncoder encoder = new FastPngEncoder()) {
                    while (true) {
                        int idx = nextIndex.getAndIncrement();
                        if (idx >= total) {
                            break;
                        }
                        results[idx] = processSingle(tasks.get(idx), graphicsLibRoot, resolver, index, legacyCacheValid, scratch, encoder);
                    }
                } catch (Throwable t) {
                    LOGGER.error("[SSO-GraphicsLib] 并行法线烘焙工作线程异常退出", t);
                } finally {
                    done.countDown();
                }
            });
        }

        try {
            while (!done.await(50L, TimeUnit.MILLISECONDS)) {
                if (onProgressTick != null) {
                    onProgressTick.run();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.warn("[SSO-GraphicsLib] 等待并行法线烘焙任务时被中断");
        } finally {
            pool.shutdownNow();
        }

        for (int i = 0; i < total; i++) {
            if (results[i] == null) {
                results[i] = new BakeResult(tasks.get(i), BakeStatus.NEEDS_GL_FALLBACK, 0, 0);
            }
        }
        return arrayToList(results);
    }

    public static BakeResult bakeSingleToCache(String spritePath,
                                               String cacheRelPath,
                                               Path graphicsLibRoot,
                                               ModResourceResolver resolver,
                                               NormalCacheIndex index,
                                               boolean legacyCacheValid) {
        BakeTask task = new BakeTask(spritePath, cacheRelPath);
        NormalMapBaker.ScratchBuffers scratch = new NormalMapBaker.ScratchBuffers();
        try (FastPngEncoder encoder = new FastPngEncoder()) {
            return processSingle(task, graphicsLibRoot, resolver, index, legacyCacheValid, scratch, encoder);
        }
    }

    private static BakeResult processSingle(BakeTask task,
                                            Path graphicsLibRoot,
                                            ModResourceResolver resolver,
                                            NormalCacheIndex index,
                                            boolean legacyCacheValid,
                                            NormalMapBaker.ScratchBuffers scratch,
                                            FastPngEncoder encoder) {
        Path cacheFile = graphicsLibRoot.resolve(task.cacheRelPath());
        ModResourceResolver.ResolvedResource source = resolver != null ? resolver.resolve(task.spritePath()) : null;

        if (source != null) {
            NormalCacheIndex.Entry cached = index.get(task.cacheRelPath());
            if (cached != null
                    && cached.matchesSource(source.sourcePathKey(), source.sizeBytes(), source.lastModifiedMillis())
                    && isNonEmptyRegularFile(cacheFile)) {
                return new BakeResult(task, BakeStatus.CACHE_HIT, cached.width(), cached.height());
            }

            if (cached == null && legacyCacheValid) {
                PngHeaderReader.ImageSize existingSize = PngHeaderReader.readSize(cacheFile);
                if (existingSize != null) {
                    index.put(new NormalCacheIndex.Entry(
                            task.cacheRelPath(),
                            source.sourcePathKey(),
                            source.sizeBytes(),
                            source.lastModifiedMillis(),
                            existingSize.width(),
                            existingSize.height()
                    ));
                    return new BakeResult(task, BakeStatus.LEGACY_CACHE_ADOPTED, existingSize.width(), existingSize.height());
                }
            }

            try {
                BufferedImage sourceImage = ImageIO.read(source.file().toFile());
                if (sourceImage == null || sourceImage.getWidth() <= 0 || sourceImage.getHeight() <= 0) {
                    LOGGER.warn("[SSO-GraphicsLib] ImageIO 无法解码源贴图，回退 GL 路径: " + task.spritePath());
                    return new BakeResult(task, BakeStatus.NEEDS_GL_FALLBACK, 0, 0);
                }
                int width = sourceImage.getWidth();
                int height = sourceImage.getHeight();
                byte[] sourceRgba = NormalMapBaker.extractRgba(sourceImage, scratch);
                byte[] normalRgba = NormalMapBaker.bakeRgba(width, height, sourceRgba, scratch);
                encoder.writeRgbaPng(cacheFile, width, height, normalRgba);
                index.put(new NormalCacheIndex.Entry(
                        task.cacheRelPath(),
                        source.sourcePathKey(),
                        source.sizeBytes(),
                        source.lastModifiedMillis(),
                        width,
                        height
                ));
                return new BakeResult(task, BakeStatus.BAKED, width, height);
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("[SSO-GraphicsLib] CPU 烘焙法线失败，回退 GL 路径: " + task.spritePath() + " (" + e.getMessage() + ")");
                return new BakeResult(task, BakeStatus.NEEDS_GL_FALLBACK, 0, 0);
            }
        }

        if (legacyCacheValid) {
            PngHeaderReader.ImageSize existingSize = PngHeaderReader.readSize(cacheFile);
            if (existingSize != null) {
                return new BakeResult(task, BakeStatus.CACHE_HIT, existingSize.width(), existingSize.height());
            }
        }
        return new BakeResult(task, BakeStatus.NEEDS_GL_FALLBACK, 0, 0);
    }

    private static boolean isNonEmptyRegularFile(Path file) {
        try {
            return Files.isRegularFile(file) && Files.size(file) >= MIN_VALID_PNG_BYTES;
        } catch (IOException e) {
            LOGGER.warn("[SSO-GraphicsLib] 检查法线缓存文件大小失败: " + file + " (" + e.getMessage() + ")");
            return false;
        }
    }

    private static int resolveWorkerCount(int taskCount) {
        if (taskCount <= 4) {
            return 1;
        }
        int cpus = Runtime.getRuntime().availableProcessors();
        int target = Math.max(1, Math.min(MAX_WORKERS, cpus - 1));
        return Math.min(target, taskCount);
    }

    private static List<BakeResult> arrayToList(BakeResult[] results) {
        List<BakeResult> list = new ArrayList<>(results.length);
        for (BakeResult result : results) {
            list.add(result);
        }
        return list;
    }

}
