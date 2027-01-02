package github.kasuminova.ssoptimizer.common.loading.spec;

import github.kasuminova.ssoptimizer.asm.render.RenderThreadRedirector;
import github.kasuminova.ssoptimizer.common.concurrent.StartupWorkers;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.profiler.ThreadPoolRegistry;
import github.kasuminova.ssoptimizer.mixin.loading.JaninoDirectoryResourceFinderAccessor;
import github.kasuminova.ssoptimizer.mixin.loading.JaninoJavaSourceClassLoaderAccessor;
import github.kasuminova.ssoptimizer.mixin.loading.JaninoJavaSourceIClassLoaderAccessor;
import github.kasuminova.ssoptimizer.mixin.loading.JaninoMultiResourceFinderAccessor;
import github.kasuminova.ssoptimizer.util.digest.Digests;
import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;
import org.apache.log4j.Logger;
import org.codehaus.janino.JavaSourceClassLoader;
import org.codehaus.janino.JavaSourceIClassLoader;
import org.codehaus.janino.util.resource.DirectoryResourceFinder;
import org.codehaus.janino.util.resource.MultiResourceFinder;
import org.codehaus.janino.util.resource.PathResourceFinder;
import org.codehaus.janino.util.resource.Resource;
import org.codehaus.janino.util.resource.ResourceFinder;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * 缓存以各顶层类自身源码 SHA-256 校验；批量编译结果不得共用请求类哈希，渲染分离模式使用独立缓存目录。
 */
public final class JaninoScriptCompilerCoordinator {

    public static final String CACHE_DIR_PROPERTY = "ssoptimizer.scriptcache.dir";

    private static final Logger LOGGER = Logger.getLogger(JaninoScriptCompilerCoordinator.class);

    private static final int HASH_BYTES = 32;

    private static final long FOREGROUND_WARMUP_WAIT_SECONDS = 3L;

    private static final byte[] MISSING_HASH_SENTINEL = new byte[0];

    private static final Map<JavaSourceClassLoader, WarmupState> WARMUP_STATES   = Collections
            .synchronizedMap(new WeakHashMap<>());
    private static final ConcurrentHashMap<String, byte[]>       IN_MEMORY_CACHE = new ConcurrentHashMap<>();

    private static final Map<ResourceFinder, ConcurrentHashMap<String, byte[]>> TOP_LEVEL_SOURCE_HASHES = new IdentityHashMap<>();

    private static final ConcurrentHashMap<String, CompletableFuture<@Nullable Map<String, byte[]>>> IN_FLIGHT_WARMUP = new ConcurrentHashMap<>();

    private static final Object DISK_WRITE_LOCK   = new Object();
    private static final Object WARMUP_DRAIN_LOCK = new Object();

    private static final AtomicInteger   PENDING_DISK_WRITES       = new AtomicInteger();
    private static final AtomicInteger   ACTIVE_WARMUP_WORKERS     = new AtomicInteger();
    private static final AtomicBoolean   TITLE_SCREEN_READY_LOGGED = new AtomicBoolean();
    private static final ExecutorService DISK_WRITE_EXECUTOR       = createDiskWriteExecutor();

    private static final AtomicLong IN_MEMORY_HITS    = new AtomicLong();
    private static final AtomicLong WARMUP_DEDUP_HITS = new AtomicLong();
    private static final AtomicLong DISK_HITS         = new AtomicLong();

    private static final AtomicLong MISS_FILE_ABSENT   = new AtomicLong();
    private static final AtomicLong MISS_HASH_MISMATCH = new AtomicLong();
    private static final AtomicLong MISS_NO_SOURCE     = new AtomicLong();
    private static final AtomicLong MISS_READ_ERROR    = new AtomicLong();

    private static final AtomicLong DISK_WRITES_SUCCEEDED = new AtomicLong();
    private static final AtomicLong DISK_WRITES_FAILED    = new AtomicLong();

    private static volatile boolean      inMemoryCacheReleased;
    private static volatile boolean      warmupCancelled;
    private static volatile JaninoAccess janinoAccess = new MixinJaninoAccess();

    private static ExecutorService createDiskWriteExecutor() {
        final ThreadPoolExecutor executor = new ThreadPoolExecutor(
                1,
                1,
                15L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                runnable -> {
                    final Thread thread = new Thread(runnable, "SSOptimizer-ScriptCacheIO");
                    thread.setDaemon(true);
                    ThreadPoolRegistry.register(thread, "SSOptimizer-ScriptCacheIO", ThreadPoolRegistry.ROLE_WORKER);
                    return thread;
                }
        );
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    private sealed interface DiskLookupResult
            permits DiskLookupResult.Hit,
            DiskLookupResult.FileAbsent,
            DiskLookupResult.HashMismatch,
            DiskLookupResult.ReadError {

        record Hit(byte[] bytes) implements DiskLookupResult {
        }

        record FileAbsent() implements DiskLookupResult {
        }

        record HashMismatch() implements DiskLookupResult {
        }

        record ReadError() implements DiskLookupResult {
        }

    }

    public record CacheStats(
            long inMemoryHits,
            long warmupDedupHits,
            long diskHits,
            long missFileAbsent,
            long missHashMismatch,
            long missNoSource,
            long missReadError,
            long diskWritesSucceeded,
            long diskWritesFailed
    ) {

        public long totalLookups() {
            return inMemoryHits + warmupDedupHits + diskHits
                    + missFileAbsent + missHashMismatch + missNoSource + missReadError;
        }

    }

    private JaninoScriptCompilerCoordinator() {
    }

    public static CacheStats cacheStatsSnapshot() {
        return new CacheStats(
                IN_MEMORY_HITS.get(),
                WARMUP_DEDUP_HITS.get(),
                DISK_HITS.get(),
                MISS_FILE_ABSENT.get(),
                MISS_HASH_MISMATCH.get(),
                MISS_NO_SOURCE.get(),
                MISS_READ_ERROR.get(),
                DISK_WRITES_SUCCEEDED.get(),
                DISK_WRITES_FAILED.get()
        );
    }

    /**
     * 主菜单首帧就绪后汇总启动期脚本缓存统计并释放内存缓存与 LWJGL2 类归档元数据。
     */
    public static void onTitleScreenReady() {
        if (TITLE_SCREEN_READY_LOGGED.compareAndSet(false, true)) {
            final CacheStats stats = cacheStatsSnapshot();
            if (stats.totalLookups() > 0L || stats.diskWritesSucceeded() > 0L || stats.diskWritesFailed() > 0L) {
                LOGGER.info("[SSOptimizer][ScriptCache] 启动脚本缓存统计: memoryHit=" + stats.inMemoryHits()
                        + ", warmupDedup=" + stats.warmupDedupHits()
                        + ", diskHit=" + stats.diskHits()
                        + ", miss(absent=" + stats.missFileAbsent()
                        + ", hashMismatch=" + stats.missHashMismatch()
                        + ", noSource=" + stats.missNoSource()
                        + ", readError=" + stats.missReadError()
                        + "), asyncWrite(ok=" + stats.diskWritesSucceeded()
                        + ", failed=" + stats.diskWritesFailed()
                        + ", pending=" + PENDING_DISK_WRITES.get() + ")");
            }
        }
        releaseInMemoryCache();
    }

    /**
     * 释放内存中的脚本字节码与源码哈希副本，并停止尚未完成的后台预热；后续按需访问走磁盘缓存或重新编译。
     */
    public static void releaseInMemoryCache() {
        warmupCancelled = true;
        synchronized (IN_MEMORY_CACHE) {
            inMemoryCacheReleased = true;
            IN_MEMORY_CACHE.clear();
            TOP_LEVEL_SOURCE_HASHES.clear();
        }
        Lwjgl2ClassArchive.defaultInstance().releaseCache();
    }

    public static boolean isWarmupLoader(final JavaSourceClassLoader loader) {
        return loader instanceof WarmupJavaSourceClassLoader;
    }

    public static @Nullable Map<String, byte[]> generateBytecodes(final @Nullable JavaSourceClassLoader loader,
                                                                  final String className)
            throws ClassNotFoundException {
        final Map<String, byte[]> cached = tryLoadCachedBytecodes(loader, className);
        if (cached != null) {
            return cached;
        }

        final Map<String, byte[]> generated = invokeOriginalGenerate(loader, className);
        // 缓存前必须完成 GL owner 重定向，确保预热与按需编译产物一致。
        final Map<String, byte[]> redirected = RenderThreadRedirector.redirectAll(generated);
        cacheGeneratedBytecodes(loader, className, redirected);
        return redirected;
    }

    public static @Nullable Map<String, byte[]> tryLoadCachedBytecodes(final @Nullable JavaSourceClassLoader loader,
                                                                       final @Nullable String className) {
        if (loader == null || className == null || className.isBlank()
                || !SsoConfig.getBoolean(SsoConfigSchema.LOADING_SCRIPT_CACHE)) {
            return null;
        }

        final boolean isWarmupLoader = loader instanceof WarmupJavaSourceClassLoader;

        final byte[] inMemory = IN_MEMORY_CACHE.get(className);
        if (inMemory != null) {
            if (!isWarmupLoader) {
                IN_MEMORY_HITS.incrementAndGet();
            }
            return Map.of(className, inMemory);
        }

        if (!isWarmupLoader) {
            final byte[] fromWarmup = tryReuseInFlightWarmup(className);
            if (fromWarmup != null) {
                WARMUP_DEDUP_HITS.incrementAndGet();
                return Map.of(className, fromWarmup);
            }
        }

        final ResourceFinder sourceFinder = resolveSourceFinder(loader);
        if (sourceFinder == null) {
            if (!isWarmupLoader) {
                MISS_NO_SOURCE.incrementAndGet();
            }
            debugLog(className, "sourceFinder 解析失败");
            return null;
        }

        final ResourceFinder hashCacheScope = resolveHashCacheScope(loader, sourceFinder);
        final byte[] sourceHash = resolveSourceHash(sourceFinder, hashCacheScope, topLevelClassName(className));
        if (sourceHash == null) {
            if (!isWarmupLoader) {
                MISS_NO_SOURCE.incrementAndGet();
            }
            debugLog(className, "源码不可定位/不可读");
            return null;
        }

        final DiskLookupResult lookup = loadCachedClassFile(cacheFile(className), sourceHash);
        if (lookup instanceof DiskLookupResult.Hit hit) {
            putInMemoryIfOpen(className, hit.bytes());
            if (!isWarmupLoader) {
                DISK_HITS.incrementAndGet();
            }
            debugLog(className, "磁盘缓存命中");
            return Map.of(className, hit.bytes());
        }
        if (!isWarmupLoader) {
            switch (lookup) {
                case DiskLookupResult.FileAbsent ignored -> MISS_FILE_ABSENT.incrementAndGet();
                case DiskLookupResult.HashMismatch ignored -> MISS_HASH_MISMATCH.incrementAndGet();
                case DiskLookupResult.ReadError ignored -> MISS_READ_ERROR.incrementAndGet();
                case DiskLookupResult.Hit ignored -> {
                }
            }
        }
        debugLog(className, "磁盘缓存未命中 (" + lookup.getClass().getSimpleName() + "), 读取侧哈希=" + Digests.hex(sourceHash));
        return null;
    }

    private static byte @Nullable [] tryReuseInFlightWarmup(final String className) {
        final String topLevel = topLevelClassName(className);
        final CompletableFuture<@Nullable Map<String, byte[]>> inFlight = IN_FLIGHT_WARMUP.get(topLevel);
        if (inFlight == null) {
            return null;
        }
        try {
            final Map<String, byte[]> compiled = inFlight.get(FOREGROUND_WARMUP_WAIT_SECONDS, TimeUnit.SECONDS);
            return compiled != null ? compiled.get(className) : null;
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.debug("[SSOptimizer][ScriptCache] 等待预热编译被中断: " + className, e);
            return null;
        } catch (final TimeoutException e) {
            LOGGER.debug("[SSOptimizer][ScriptCache] 等待预热编译超时，改由前台独立编译: " + className);
            return null;
        } catch (final ExecutionException e) {
            LOGGER.debug("[SSOptimizer][ScriptCache] 预热编译失败，改由前台独立编译: " + className, e.getCause());
            return null;
        }
    }

    private static void debugLog(final String className, final String verdict) {
        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[SSOptimizer][ScriptCache] " + className + ": " + verdict);
        }
    }

    public static void cacheGeneratedBytecodes(final @Nullable JavaSourceClassLoader loader,
                                               final @Nullable String className,
                                               final @Nullable Map<String, byte[]> bytecodes) {
        if (loader == null
                || className == null
                || className.isBlank()
                || bytecodes == null
                || bytecodes.isEmpty()
                || !SsoConfig.getBoolean(SsoConfigSchema.LOADING_SCRIPT_CACHE)) {
            return;
        }

        final ResourceFinder sourceFinder = resolveSourceFinder(loader);
        if (sourceFinder == null) {
            LOGGER.warn("[SSOptimizer] 无法解析脚本源码查找器 " + className + "，字节码仅写入内存缓存");
        }
        storeCachedBytecodes(sourceFinder, resolveHashCacheScope(loader, sourceFinder), bytecodes);
    }

    public static void warmup(final @Nullable JavaSourceClassLoader loader,
                              final @Nullable String requestedClassName) {
        if (loader == null
                || loader instanceof WarmupJavaSourceClassLoader
                || inMemoryCacheReleased
                || warmupCancelled
                || !SsoConfig.getBoolean(SsoConfigSchema.LOADING_SCRIPT_CACHE)) {
            return;
        }

        final List<File> sourceRoots = resolveSourceRoots(loader);
        if (sourceRoots.isEmpty()) {
            return;
        }

        final WarmupState state = warmupState(loader);
        if (!state.started().compareAndSet(false, true)) {
            return;
        }

        final List<String> discoveredClasses = discoverClassNames(sourceRoots);
        if (discoveredClasses.isEmpty()) {
            return;
        }

        final String requestedTopLevel = requestedClassName != null ? topLevelClassName(requestedClassName) : null;
        discoveredClasses.sort(Comparator.comparingInt(className -> {
            if (Objects.equals(className, requestedTopLevel)) {
                return -1;
            }
            return 0;
        }));

        final int parallelism = Math.min(configuredWarmupParallelism(), discoveredClasses.size());
        final Path cacheDirectory = cacheDirectory();
        final File[] sourcePath = sourceRoots.toArray(File[]::new);
        final ResourceFinder warmupFinder = new PathResourceFinder(sourcePath);
        final ResourceFinder foregroundFinder = resolveSourceFinder(loader);
        final ClassLoader parentLoader = loader.getParent();
        final AtomicInteger nextIndex = new AtomicInteger(0);
        final CompletableFuture<?>[] workerFutures = new CompletableFuture<?>[parallelism];
        for (int i = 0; i < parallelism; i++) {
            workerFutures[i] = CompletableFuture.runAsync(() -> {
                ACTIVE_WARMUP_WORKERS.incrementAndGet();
                try {
                    while (!warmupCancelled && !Thread.currentThread().isInterrupted()) {
                        final int idx = nextIndex.getAndIncrement();
                        if (idx >= discoveredClasses.size()) {
                            return;
                        }
                        warmupClass(parentLoader, warmupFinder, foregroundFinder, discoveredClasses.get(idx));
                    }
                } finally {
                    if (ACTIVE_WARMUP_WORKERS.decrementAndGet() == 0) {
                        if (inMemoryCacheReleased) {
                            Lwjgl2ClassArchive.defaultInstance().releaseCache();
                        }
                        synchronized (WARMUP_DRAIN_LOCK) {
                            WARMUP_DRAIN_LOCK.notifyAll();
                        }
                    }
                }
            }, StartupWorkers::submit);
        }

        state.setFuture(CompletableFuture.allOf(workerFutures)
                .whenComplete((ignored, throwable) -> {
                    if (throwable != null) {
                        LOGGER.debug("[SSOptimizer] Janino script cache warmup finished with suppressed failures", throwable);
                    }
                }));

        LOGGER.debug("[SSOptimizer] Janino script cache warmup scheduled: classes="
                + discoveredClasses.size()
                + " parallelism=" + parallelism
                + " cacheDir=" + cacheDirectory);
    }

    static boolean awaitWarmupForTests(final JavaSourceClassLoader loader,
                                       final Duration timeout)
            throws Exception {
        final WarmupState state = WARMUP_STATES.get(loader);
        final CompletableFuture<Void> future = state == null ? null : state.future();
        if (future == null) {
            return false;
        }

        future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        return true;
    }

    static boolean awaitPendingDiskWritesForTests(final Duration timeout) throws InterruptedException {
        final long deadline = System.nanoTime() + Math.max(0L, timeout.toNanos());
        synchronized (DISK_WRITE_LOCK) {
            while (PENDING_DISK_WRITES.get() > 0) {
                final long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) {
                    return false;
                }
                final long millis = remaining / 1_000_000L;
                final int nanos = (int) (remaining % 1_000_000L);
                DISK_WRITE_LOCK.wait(millis, nanos);
            }
            return true;
        }
    }

    static void clearWarmupStateForTests() {
        warmupCancelled = true;
        synchronized (WARMUP_STATES) {
            for (final WarmupState state : WARMUP_STATES.values()) {
                final CompletableFuture<Void> future = state.future();
                if (future != null) {
                    future.cancel(true);
                }
            }
            WARMUP_STATES.clear();
        }
        awaitWarmupDrainQuietly(Duration.ofSeconds(3));
        try {
            awaitPendingDiskWritesForTests(Duration.ofSeconds(3));
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.debug("[SSOptimizer] 测试清理等待异步写入磁盘被中断", e);
        }
        synchronized (IN_MEMORY_CACHE) {
            inMemoryCacheReleased = false;
            warmupCancelled = false;
            IN_MEMORY_CACHE.clear();
            TOP_LEVEL_SOURCE_HASHES.clear();
        }
        IN_FLIGHT_WARMUP.clear();
        TITLE_SCREEN_READY_LOGGED.set(false);
        IN_MEMORY_HITS.set(0L);
        WARMUP_DEDUP_HITS.set(0L);
        DISK_HITS.set(0L);
        MISS_FILE_ABSENT.set(0L);
        MISS_HASH_MISMATCH.set(0L);
        MISS_NO_SOURCE.set(0L);
        MISS_READ_ERROR.set(0L);
        DISK_WRITES_SUCCEEDED.set(0L);
        DISK_WRITES_FAILED.set(0L);
    }

    private static void awaitWarmupDrainQuietly(final Duration timeout) {
        final long deadline = System.nanoTime() + Math.max(0L, timeout.toNanos());
        synchronized (WARMUP_DRAIN_LOCK) {
            while (ACTIVE_WARMUP_WORKERS.get() > 0) {
                final long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) {
                    return;
                }
                try {
                    WARMUP_DRAIN_LOCK.wait(remaining / 1_000_000L, (int) (remaining % 1_000_000L));
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private static void warmupClass(final @Nullable ClassLoader parentLoader,
                                    final ResourceFinder warmupFinder,
                                    final @Nullable ResourceFinder foregroundFinder,
                                    final String className) {
        final String topLevel = topLevelClassName(className);
        if (warmupCancelled || IN_MEMORY_CACHE.containsKey(className)) {
            return;
        }
        final CompletableFuture<@Nullable Map<String, byte[]>> promise = new CompletableFuture<>();
        if (IN_FLIGHT_WARMUP.putIfAbsent(topLevel, promise) != null) {
            return;
        }
        Map<String, byte[]> result = null;
        try {
            final WarmupJavaSourceClassLoader worker = new WarmupJavaSourceClassLoader(
                    parentLoader,
                    warmupFinder,
                    foregroundFinder != null ? foregroundFinder : warmupFinder
            );
            result = generateBytecodes(worker, className);
        } catch (final ClassNotFoundException e) {
            LOGGER.debug("[SSOptimizer] Janino warmup skipped script " + className + ": " + e.getMessage());
        } catch (final RuntimeException | LinkageError e) {
            LOGGER.debug("[SSOptimizer] Janino warmup failed for script " + className + ": " + e.getMessage(), e);
        } finally {
            promise.complete(result);
            IN_FLIGHT_WARMUP.remove(topLevel, promise);
        }
    }

    private static DiskLookupResult loadCachedClassFile(final Path cacheFile,
                                                        final byte[] expectedHash) {
        if (!Files.isRegularFile(cacheFile)) {
            return new DiskLookupResult.FileAbsent();
        }

        try {
            final byte[] stored = Files.readAllBytes(cacheFile);
            if (stored.length <= HASH_BYTES) {
                return new DiskLookupResult.ReadError();
            }
            if (!Arrays.equals(stored, 0, HASH_BYTES, expectedHash, 0, HASH_BYTES)) {
                return new DiskLookupResult.HashMismatch();
            }
            return new DiskLookupResult.Hit(Arrays.copyOfRange(stored, HASH_BYTES, stored.length));
        } catch (final IOException e) {
            LOGGER.debug("[SSOptimizer] 读取脚本缓存失败: " + cacheFile, e);
            return new DiskLookupResult.ReadError();
        }
    }

    private static void storeCachedBytecodes(final @Nullable ResourceFinder sourceFinder,
                                             final @Nullable ResourceFinder hashCacheScope,
                                             final @Nullable Map<String, byte[]> bytecodes) {
        if (bytecodes == null || bytecodes.isEmpty()) {
            return;
        }

        final Map<String, byte[]> toPersist = new HashMap<>(bytecodes.size());
        for (final Map.Entry<String, byte[]> entry : bytecodes.entrySet()) {
            final String className = entry.getKey();
            final byte[] bytes = entry.getValue();
            if (className == null || className.isBlank() || bytes == null || bytes.length == 0) {
                continue;
            }
            putInMemoryIfOpen(className, bytes);
            if (sourceFinder != null) {
                toPersist.put(className, bytes);
            }
        }

        if (sourceFinder == null || toPersist.isEmpty()) {
            return;
        }

        final Path targetCacheDir = cacheDirectory();
        PENDING_DISK_WRITES.incrementAndGet();
        try {
            DISK_WRITE_EXECUTOR.execute(() -> {
                try {
                    persistBytecodesToDisk(sourceFinder, hashCacheScope, targetCacheDir, toPersist);
                } finally {
                    if (PENDING_DISK_WRITES.decrementAndGet() == 0) {
                        synchronized (DISK_WRITE_LOCK) {
                            DISK_WRITE_LOCK.notifyAll();
                        }
                    }
                }
            });
        } catch (final RuntimeException e) {
            if (PENDING_DISK_WRITES.decrementAndGet() == 0) {
                synchronized (DISK_WRITE_LOCK) {
                    DISK_WRITE_LOCK.notifyAll();
                }
            }
            LOGGER.warn("[SSOptimizer] 提交脚本缓存异步写入磁盘任务失败", e);
        }
    }

    private static void persistBytecodesToDisk(final ResourceFinder sourceFinder,
                                               final @Nullable ResourceFinder hashCacheScope,
                                               final Path targetCacheDir,
                                               final Map<String, byte[]> bytecodes) {
        final Map<String, byte @Nullable []> hashByTopLevel = new HashMap<>();
        int stored = 0;
        for (final Map.Entry<String, byte[]> entry : bytecodes.entrySet()) {
            final String className = entry.getKey();
            final byte[] bytes = entry.getValue();
            final String topLevel = topLevelClassName(className);
            final byte[] sourceHash;
            if (hashByTopLevel.containsKey(topLevel)) {
                sourceHash = hashByTopLevel.get(topLevel);
            } else {
                sourceHash = resolveSourceHash(sourceFinder, hashCacheScope, topLevel);
                hashByTopLevel.put(topLevel, sourceHash);
            }
            if (sourceHash == null) {
                continue;
            }

            final Path cacheFile = cacheFile(targetCacheDir, className);
            try {
                final byte[] storedBytes = Arrays.copyOf(sourceHash, HASH_BYTES + bytes.length);
                System.arraycopy(bytes, 0, storedBytes, HASH_BYTES, bytes.length);
                AtomicFileWriter.write(cacheFile, storedBytes);
                DISK_WRITES_SUCCEEDED.incrementAndGet();
                stored++;
            } catch (final IOException e) {
                DISK_WRITES_FAILED.incrementAndGet();
                LOGGER.warn("[SSOptimizer] 异步写入脚本缓存失败: " + cacheFile + ": " + e.getMessage(), e);
            }
        }
        debugLog("batch", "异步写入磁盘缓存 " + stored + "/" + bytecodes.size() + " 个类");
    }

    private static void putInMemoryIfOpen(final String className, final byte[] bytes) {
        if (!inMemoryCacheReleased) {
            synchronized (IN_MEMORY_CACHE) {
                if (!inMemoryCacheReleased) {
                    IN_MEMORY_CACHE.put(className, bytes);
                }
            }
        }
    }

    private static byte @Nullable [] resolveSourceHash(final ResourceFinder sourceFinder,
                                                       final @Nullable ResourceFinder hashCacheScope,
                                                       final String topLevelClass) {
        final ConcurrentHashMap<String, byte[]> scopedHashes = scopedHashCache(hashCacheScope);
        if (scopedHashes != null) {
            final byte[] cached = scopedHashes.get(topLevelClass);
            if (cached != null) {
                if (cached != MISSING_HASH_SENTINEL) {
                    return cached;
                }
                if (sourceFinder == hashCacheScope) {
                    return null;
                }
            }
        }
        final byte[] computed = hashSource(sourceFinder, topLevelClass);
        if (scopedHashes != null && !inMemoryCacheReleased) {
            final byte[] valueToCache = computed != null
                    ? computed
                    : (sourceFinder == hashCacheScope ? MISSING_HASH_SENTINEL : null);
            if (valueToCache != null) {
                synchronized (IN_MEMORY_CACHE) {
                    if (!inMemoryCacheReleased) {
                        scopedHashes.putIfAbsent(topLevelClass, valueToCache);
                    }
                }
            }
        }
        return computed;
    }

    private static @Nullable ConcurrentHashMap<String, byte[]> scopedHashCache(final @Nullable ResourceFinder scope) {
        if (scope == null || inMemoryCacheReleased) {
            return null;
        }
        synchronized (IN_MEMORY_CACHE) {
            if (inMemoryCacheReleased) {
                return null;
            }
            return TOP_LEVEL_SOURCE_HASHES.computeIfAbsent(scope, ignored -> new ConcurrentHashMap<>());
        }
    }

    private static @Nullable ResourceFinder resolveHashCacheScope(final JavaSourceClassLoader loader,
                                                                  final @Nullable ResourceFinder resolvedFinder) {
        if (loader instanceof WarmupJavaSourceClassLoader warmup) {
            return warmup.hashCacheScope();
        }
        return resolvedFinder;
    }

    private static String topLevelClassName(final String className) {
        final int nested = className.indexOf('$');
        return nested < 0 ? className : className.substring(0, nested);
    }

    private static @Nullable ResourceFinder resolveSourceFinder(final @Nullable JavaSourceClassLoader loader) {
        if (loader == null) {
            return null;
        }
        if (loader instanceof WarmupJavaSourceClassLoader warmup) {
            return warmup.sourceFinder();
        }
        return janinoAccess.sourceFinder(loader);
    }

    private static byte @Nullable [] hashSource(final ResourceFinder sourceFinder,
                                                final @Nullable String topLevelClass) {
        if (topLevelClass == null || topLevelClass.isBlank()) {
            return null;
        }
        final Resource resource;
        try {
            resource = sourceFinder.findResource(topLevelClass.replace('.', '/') + ".java");
        } catch (final RuntimeException e) {
            LOGGER.debug("[SSOptimizer] 查找脚本源码失败: " + topLevelClass, e);
            return null;
        }
        if (resource == null) {
            return null;
        }

        try (InputStream stream = resource.open()) {
            if (stream == null) {
                return null;
            }
            final MessageDigest digest = Digests.sha256();
            Digests.updateUtf8(digest, RenderThreadRedirector.redirectFingerprint());
            digest.update(stream.readAllBytes());
            return digest.digest();
        } catch (final IOException e) {
            LOGGER.debug("[SSOptimizer] 读取脚本源码失败: " + topLevelClass, e);
            return null;
        }
    }

    private static @Nullable Map<String, byte[]> invokeOriginalGenerate(final @Nullable JavaSourceClassLoader loader,
                                                                        final String className)
            throws ClassNotFoundException {
        if (loader == null) {
            return null;
        }
        return janinoAccess.generateBytecodes(loader, className);
    }

    private static List<File> resolveSourceRoots(final @Nullable JavaSourceClassLoader loader) {
        if (loader == null) {
            return List.of();
        }
        return janinoAccess.sourceRoots(loader);
    }

    private static void collectSourceRoots(final @Nullable ResourceFinder sourceFinder,
                                           final Set<File> roots) {
        if (sourceFinder == null) {
            return;
        }
        if (sourceFinder instanceof DirectoryResourceFinder directoryFinder) {
            final File directory = ((JaninoDirectoryResourceFinderAccessor) directoryFinder).ssoptimizer$getDirectory();
            if (directory != null) {
                roots.add(directory.getAbsoluteFile());
            }
            return;
        }
        if (sourceFinder instanceof MultiResourceFinder multiFinder) {
            final Collection<ResourceFinder> resourceFinders = ((JaninoMultiResourceFinderAccessor) multiFinder).ssoptimizer$getResourceFinders();
            if (resourceFinders == null) {
                return;
            }
            for (final ResourceFinder nestedFinder : resourceFinders) {
                collectSourceRoots(nestedFinder, roots);
            }
        }
    }

    private static List<String> discoverClassNames(final List<File> sourceRoots) {
        final LinkedHashSet<String> classNames = new LinkedHashSet<>();
        for (final File root : sourceRoots) {
            if (root == null) {
                continue;
            }
            final Path rootPath = root.toPath().toAbsolutePath().normalize();
            if (!Files.isDirectory(rootPath)) {
                continue;
            }

            try (Stream<Path> paths = Files.walk(rootPath)) {
                paths.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().endsWith(".java"))
                        .map(path -> rootPath.relativize(path).toString())
                        .map(relativePath -> relativePath.substring(0, relativePath.length() - ".java".length()))
                        .map(relativePath -> relativePath.replace(File.separatorChar, '.').replace('/', '.'))
                        .filter(className -> !className.isBlank())
                        .forEach(classNames::add);
            } catch (final IOException e) {
                LOGGER.debug("[SSOptimizer] 遍历脚本源目录失败: " + rootPath + ": " + e.getMessage(), e);
            }
        }

        return new ArrayList<>(classNames);
    }

    private static Path cacheDirectory() {
        final String configured = System.getProperty(CACHE_DIR_PROPERTY);
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured).toAbsolutePath().normalize();
        }

        final Path modsDir = Path.of(System.getProperty("com.fs.starfarer.settings.paths.mods", "./mods"));
        return modsDir.resolve("ssoptimizer")
                .resolve("cache")
                .resolve("scripts")
                .resolve("janino")
                .resolve("v2-rt")
                .toAbsolutePath()
                .normalize();
    }

    private static Path cacheFile(final String className) {
        return cacheFile(cacheDirectory(), className);
    }

    private static Path cacheFile(final Path cacheDirectory, final String className) {
        return cacheDirectory.resolve(className.replace('.', File.separatorChar) + ".class");
    }

    private static int configuredWarmupParallelism() {
        // 预热仅占用共享启动池至多一半槽位，为关键路径的 Spec 解析与纹理准备留出并发余量。
        return Math.max(1, StartupWorkers.defaultParallelism() / 2);
    }

    private static WarmupState warmupState(final JavaSourceClassLoader loader) {
        synchronized (WARMUP_STATES) {
            return WARMUP_STATES.computeIfAbsent(loader, ignored -> new WarmupState(new AtomicBoolean(false), null));
        }
    }

    interface JaninoAccess {

        @Nullable
        ResourceFinder sourceFinder(JavaSourceClassLoader loader);

        List<File> sourceRoots(JavaSourceClassLoader loader);

        @Nullable
        Map<String, byte[]> generateBytecodes(JavaSourceClassLoader loader, String className) throws ClassNotFoundException;

    }

    static void installJaninoAccessForTests(final JaninoAccess access) {
        if (access == null) {
            throw new IllegalArgumentException("access must not be null");
        }
        janinoAccess = access;
    }

    static void resetJaninoAccessForTests() {
        janinoAccess = new MixinJaninoAccess();
    }

    private static final class MixinJaninoAccess implements JaninoAccess {

        @Override
        public @Nullable ResourceFinder sourceFinder(final JavaSourceClassLoader loader) {
            final JavaSourceIClassLoader iClassLoader = ((JaninoJavaSourceClassLoaderAccessor) loader).ssoptimizer$getIClassLoader();
            if (iClassLoader == null) {
                return null;
            }
            return ((JaninoJavaSourceIClassLoaderAccessor) iClassLoader).ssoptimizer$getSourceFinder();
        }

        @Override
        public List<File> sourceRoots(final JavaSourceClassLoader loader) {
            final ResourceFinder sourceFinder = sourceFinder(loader);
            if (sourceFinder == null) {
                return List.of();
            }

            final LinkedHashSet<File> roots = new LinkedHashSet<>();
            collectSourceRoots(sourceFinder, roots);
            return new ArrayList<>(roots);
        }

        @Override
        public @Nullable Map<String, byte[]> generateBytecodes(final JavaSourceClassLoader loader,
                                                               final String className)
                throws ClassNotFoundException {
            return ((JaninoJavaSourceClassLoaderAccessor) loader).ssoptimizer$generateBytecodes(className);
        }

    }

    private static final class WarmupState {

        private final AtomicBoolean started;

        private volatile @Nullable CompletableFuture<Void> future;

        private WarmupState(final AtomicBoolean started,
                            final @Nullable CompletableFuture<Void> future) {
            this.started = started;
            this.future = future;
        }

        private AtomicBoolean started() {
            return started;
        }

        private @Nullable CompletableFuture<Void> future() {
            return future;
        }

        private void setFuture(final CompletableFuture<Void> future) {
            this.future = future;
        }

    }

    static class WarmupJavaSourceClassLoader extends JavaSourceClassLoader {

        private final ResourceFinder sourceFinder;
        private final ResourceFinder hashCacheScope;

        WarmupJavaSourceClassLoader(final @Nullable ClassLoader parentLoader,
                                    final ResourceFinder sourceFinder,
                                    final ResourceFinder hashCacheScope) {
            super(parentLoader, sourceFinder, null);
            this.sourceFinder = sourceFinder;
            this.hashCacheScope = hashCacheScope;
        }

        final ResourceFinder sourceFinder() {
            return sourceFinder;
        }

        final ResourceFinder hashCacheScope() {
            return hashCacheScope;
        }

    }

}
