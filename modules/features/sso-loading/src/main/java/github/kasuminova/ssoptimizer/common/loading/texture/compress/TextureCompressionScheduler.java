package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionSupport.Format;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.FastResourceImageDecoder;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TexturePixelConversionResult;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TexturePixelConverter;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureResourceLoader;
import github.kasuminova.ssoptimizer.util.digest.Digests;
import github.kasuminova.ssoptimizer.util.io.ResourcePaths;
import org.apache.log4j.Logger;
import org.lwjgl.BufferUtils;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.BlockingDeque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 后台 BC 纹理压缩多线程调度器。
 * 工作线程依赖平台线程优先级与任务间让步，不得迁移到虚拟线程。
 * 提交时复制像素，源缓冲在提交后即可复用。
 */
public final class TextureCompressionScheduler {
    private static final String THREAD_NAME_PREFIX = "SSOptimizer-TexCompress-";
    private static final String PREPASS_PREP_THREAD_NAME = "SSOptimizer-TexCompress-Prep";
    private static final int MAX_REUSABLE_DIRECT_BUFFER_BYTES = 16 << 20;
    private static final long PROGRESS_LOG_INTERVAL = 64L;
    private static final long FAILURE_LOG_LIMIT = 8L;

    private static final Logger LOGGER = Logger.getLogger(TextureCompressionScheduler.class);
    private static final BlockingDeque<SchedulerTask> QUEUE = new LinkedBlockingDeque<>();
    private static final ConcurrentLinkedQueue<DeferredPrepassTask> PENDING_DEFERRED_PREPASS = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<AtlasPagePrepassTask> PENDING_ATLAS_PREPASS = new ConcurrentLinkedQueue<>();
    private static final Object ATLAS_PAGE_ENCODE_LOCK = new Object();
    private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();
    private static final Set<String> IN_FLIGHT_PREPASS_PATHS = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static final AtomicBoolean HOOK_REGISTERED = new AtomicBoolean(false);
    private static final AtomicBoolean NATIVE_UNAVAILABLE_LOGGED = new AtomicBoolean(false);
    private static final AtomicBoolean DEFERRED_PREPASS_RELEASED = new AtomicBoolean(false);
    private static final AtomicBoolean PREPASS_DRAIN_RUNNING = new AtomicBoolean(false);
    private static final AtomicLong SUBMITTED = new AtomicLong();
    private static final AtomicLong COMPLETED = new AtomicLong();
    private static final AtomicLong FAILED = new AtomicLong();
    private static final AtomicLong DROPPED = new AtomicLong();
    private static final TextureCompressionProgressTracker PROGRESS_TRACKER = new TextureCompressionProgressTracker();

    public interface CompressionCompletionListener {
        void onCompressionCompleted(String resourcePath, CompressedTextureCache.Key key);
    }

    private static volatile CompressionCompletionListener completionListener;
    private static volatile boolean closed = false;
    private static volatile Thread[] workerThreads = new Thread[0];
    private static volatile Thread prepThread;

    private TextureCompressionScheduler() {
    }

    public static void setCompletionListener(final CompressionCompletionListener listener) {
        completionListener = listener;
    }

    private sealed interface SchedulerTask {
        String resourcePath();

        long workUnits();
    }

    private record CompressionTask(String resourcePath,
                                   CompressedTextureCache.Key key,
                                   int mipLevels,
                                   boolean useAlpha,
                                   byte[] rgbaPixels,
                                   long workUnits) implements SchedulerTask {
    }

    private record DeferredPrepassTask(String resourcePath,
                                       String normalizedPath,
                                       TextureSourceFingerprint sourceFingerprint,
                                       String expectedSourceHash,
                                       int width,
                                       int height,
                                       boolean mipmaps,
                                       Format estimatedFormat,
                                       Format glPreferredFormat,
                                       boolean s3tcAvailable,
                                       boolean bc1ForOpaque,
                                       boolean useAlpha,
                                       int quality,
                                       long workUnits) implements SchedulerTask {
        boolean hasExpectedHash() {
            return expectedSourceHash != null;
        }

        boolean mayFallbackToBc1() {
            return !hasExpectedHash()
                    && estimatedFormat != Format.BC1
                    && s3tcAvailable
                    && Math.max(width, height) >= TextureCompressionEligibility.BC1_MIN_MAX_DIMENSION
                    && (glPreferredFormat == Format.BC3 || bc1ForOpaque);
        }
    }

    private record AtlasPagePrepassTask(String resourcePath,
                                        CompressedTextureCache.Key key,
                                        int mipLevels,
                                        long workUnits,
                                        Supplier<ByteBuffer> pixelSupplier,
                                        Consumer<SsobcContainer> onCompressed,
                                        AtomicBoolean settled) implements SchedulerTask {
        void settle(final SsobcContainer container) {
            if (settled.compareAndSet(false, true) && onCompressed != null) {
                onCompressed.accept(container);
            }
        }
    }

    private record CompressOutcome(boolean succeeded, ByteBuffer reusableBuffer) {
    }

    private record DecodedPrepass(CompressedTextureCache.Key key,
                                  int mipLevels,
                                  boolean useAlpha,
                                  byte[] rgbaPixels) {
    }

    public static boolean submit(final String resourcePath,
                                 final String sourceHash,
                                 final int width,
                                 final int height,
                                 final boolean mipmaps,
                                 final Format format,
                                 final boolean useAlpha,
                                 final ByteBuffer pixels) {
        if (closed || format == null || format == Format.NONE
                || sourceHash == null || sourceHash.isBlank()) {
            return false;
        }

        final byte[] rgbaPixels = copyAsRgba8(pixels, width, height);
        if (rgbaPixels == null) {
            LOGGER.warn("[SSOptimizer] 纹理像素缓冲形态非法（" + resourcePath + " " + width + 'x' + height
                    + "），跳过压缩投递");
            return false;
        }

        final int quality = resolveQuality(resourcePath);
        final CompressedTextureCache.Key key =
                new CompressedTextureCache.Key(sourceHash, width, height, mipmaps, format, quality);
        if (!markInFlight(key)) {
            return false;
        }

        final int mipLevels = mipmaps ? SsobcContainer.fullChainLevels(width, height) : 1;
        final long workUnits = TextureCompressionProgressTracker.estimateWorkUnits(
                width, height, mipLevels, format, quality);
        final long submitted = SUBMITTED.incrementAndGet();
        PROGRESS_TRACKER.onTaskSubmitted(workUnits, System.nanoTime());
        QUEUE.offerFirst(new CompressionTask(resourcePath, key, mipLevels, useAlpha, rgbaPixels, workUnits));
        ensureStarted();
        if (closed) {
            drainQueue();
            return false;
        }
        logFirstSubmission(submitted, resourcePath, width, height, format);
        return true;
    }

    public static boolean submitDeferredPrepass(final String resourcePath,
                                                final String sourceHash,
                                                final int width,
                                                final int height,
                                                final boolean mipmaps,
                                                final Format format,
                                                final boolean useAlpha) {
        if (sourceHash == null || sourceHash.isBlank()) {
            return false;
        }
        return enqueueDeferredPrepass(resourcePath, null, sourceHash, width, height, mipmaps,
                format, format, false, false, useAlpha);
    }

    /**
     * 登记基于路径和文件指纹的延迟预烘焙任务，启动加载阶段不读全文件也不计算 SHA-256。
     * 在主循环调用 {@link #releaseDeferredPrepass()} 放行前仅暂存排队，避免启动期争抢 CPU 与磁盘 I/O。
     */
    public static boolean submitDeferredPrepass(final String resourcePath,
                                                final TextureSourceFingerprint sourceFingerprint,
                                                final int width,
                                                final int height,
                                                final boolean mipmaps,
                                                final Format estimatedFormat,
                                                final Format glPreferredFormat,
                                                final boolean s3tcAvailable,
                                                final boolean bc1ForOpaque) {
        return enqueueDeferredPrepass(resourcePath, sourceFingerprint, null, width, height, mipmaps,
                estimatedFormat, glPreferredFormat, s3tcAvailable, bc1ForOpaque, false);
    }

    private static boolean enqueueDeferredPrepass(final String resourcePath,
                                                  final TextureSourceFingerprint sourceFingerprint,
                                                  final String expectedSourceHash,
                                                  final int width,
                                                  final int height,
                                                  final boolean mipmaps,
                                                  final Format estimatedFormat,
                                                  final Format glPreferredFormat,
                                                  final boolean s3tcAvailable,
                                                  final boolean bc1ForOpaque,
                                                  final boolean useAlpha) {
        if (closed || resourcePath == null || resourcePath.isBlank()
                || estimatedFormat == null || estimatedFormat == Format.NONE
                || glPreferredFormat == null || glPreferredFormat == Format.NONE
                || width <= 0 || height <= 0) {
            return false;
        }

        final String normalizedPath = ResourcePaths.normalize(resourcePath);
        if (!IN_FLIGHT_PREPASS_PATHS.add(normalizedPath)) {
            return false;
        }

        final int quality = resolveQuality(resourcePath);
        final int mipLevels = mipmaps ? SsobcContainer.fullChainLevels(width, height) : 1;
        final long workUnits = TextureCompressionProgressTracker.estimateWorkUnits(
                width, height, mipLevels, estimatedFormat, quality);
        PENDING_DEFERRED_PREPASS.offer(new DeferredPrepassTask(
                resourcePath,
                normalizedPath,
                sourceFingerprint,
                expectedSourceHash,
                width,
                height,
                mipmaps,
                estimatedFormat,
                glPreferredFormat,
                s3tcAvailable,
                bc1ForOpaque,
                useAlpha,
                quality,
                workUnits
        ));
        if (closed) {
            drainPendingDeferredPrepass();
            return false;
        }
        if (DEFERRED_PREPASS_RELEASED.get()) {
            schedulePendingPrepassDrain();
        }
        return true;
    }

    /**
     * 登记舰船/武器图集页的后台 BC7 压缩任务，复用同一放行门闸与进度条。
     * 运行时通过 {@link #ATLAS_PAGE_ENCODE_LOCK} 串行合成单页像素并在 native 层多线程并行编码，
     * 将瞬时像素内存控制在单页以内。
     */
    public static boolean submitAtlasPagePrepass(final String pageLabel,
                                                 final String pageHash,
                                                 final int pageSize,
                                                 final Format format,
                                                 final int quality,
                                                 final Supplier<ByteBuffer> pixelSupplier,
                                                 final Consumer<SsobcContainer> onCompressed) {
        if (closed || pageHash == null || pageHash.isBlank()
                || pageSize <= 0
                || format == null || format == Format.NONE
                || pixelSupplier == null) {
            return false;
        }

        final CompressedTextureCache.Key key =
                new CompressedTextureCache.Key(pageHash, pageSize, pageSize, true, format, quality);
        if (!markInFlight(key)) {
            return false;
        }

        final String label = (pageLabel == null || pageLabel.isBlank()) ? ("atlas:" + pageHash) : pageLabel;
        final int mipLevels = SsobcContainer.fullChainLevels(pageSize, pageSize);
        final long workUnits = TextureCompressionProgressTracker.estimateWorkUnits(
                pageSize, pageSize, mipLevels, format, quality);
        PENDING_ATLAS_PREPASS.offer(new AtlasPagePrepassTask(
                label, key, mipLevels, workUnits, pixelSupplier, onCompressed, new AtomicBoolean(false)));
        if (closed) {
            drainPendingAtlasPrepass();
            return false;
        }
        if (DEFERRED_PREPASS_RELEASED.get()) {
            schedulePendingPrepassDrain();
        }
        return true;
    }

    public static void releaseDeferredPrepass() {
        if (!closed && DEFERRED_PREPASS_RELEASED.compareAndSet(false, true)) {
            schedulePendingPrepassDrain();
        }
    }

    public static TextureCompressionProgressTracker.ProgressSnapshot progressSnapshot() {
        return PROGRESS_TRACKER.snapshot(System.nanoTime());
    }

    public static int resolveWorkerThreadCount() {
        final int configured = SsoConfig.getInt(SsoConfigSchema.LOADING_TEX_COMPRESS_THREADS);
        if (configured > 0) {
            return configured;
        }
        return Math.max(1, Math.max(1, Runtime.getRuntime().availableProcessors()) / 2);
    }

    public static int currentQuality() {
        final String value = SsoConfig.getString(SsoConfigSchema.LOADING_TEX_COMPRESS_QUALITY);
        final String normalized = value == null ? "normal" : value.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "fast" -> NativeTextureCompressor.QUALITY_FAST;
            case "high" -> NativeTextureCompressor.QUALITY_HIGH;
            default -> NativeTextureCompressor.QUALITY_NORMAL;
        };
    }

    public static int resolveQuality(final String resourcePath) {
        return currentQuality();
    }

    static String[] splitPatterns(final String value) {
        if (value == null || value.isBlank()) {
            return new String[0];
        }
        final String[] parts = value.split(",");
        final List<String> patterns = new ArrayList<>(parts.length);
        for (final String part : parts) {
            final String trimmed = part.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) {
                patterns.add(trimmed);
            }
        }
        return patterns.toArray(new String[0]);
    }

    static boolean pathMatchesAny(final String resourcePath, final String[] patterns) {
        if (resourcePath == null || patterns.length == 0) {
            return false;
        }
        final String normalized = resourcePath.replace('\\', '/').toLowerCase(Locale.ROOT);
        for (final String pattern : patterns) {
            if (normalized.contains(pattern)) {
                return true;
            }
        }
        return false;
    }

    public static void shutdown() {
        closed = true;
        final Thread currentPrep = prepThread;
        if (currentPrep != null) {
            currentPrep.interrupt();
        }
        for (final Thread worker : workerThreads) {
            if (worker != null) {
                worker.interrupt();
            }
        }
        final int dropped = drainQueue() + drainPendingDeferredPrepass() + drainPendingAtlasPrepass();
        if (dropped > 0) {
            LOGGER.debug("[SSOptimizer] 游戏退出，丢弃 " + dropped + " 个未完成的纹理压缩任务");
        }
    }

    private static boolean markInFlight(final CompressedTextureCache.Key key) {
        return IN_FLIGHT.add(CompressedTextureCache.keyId(key));
    }

    private static void logFirstSubmission(final long submittedCount,
                                           final String resourcePath,
                                           final int width,
                                           final int height,
                                           final Format format) {
        if (submittedCount == 1L) {
            LOGGER.debug("[SSOptimizer] 后台纹理压缩调度器已启动（" + workerThreads.length
                    + " 线程），首个任务: " + resourcePath + " (" + width + 'x' + height + ", " + format.tag() + ')');
        }
    }

    private static void schedulePendingPrepassDrain() {
        if (closed || (PENDING_DEFERRED_PREPASS.isEmpty() && PENDING_ATLAS_PREPASS.isEmpty())) {
            return;
        }
        if (!PREPASS_DRAIN_RUNNING.compareAndSet(false, true)) {
            return;
        }
        final Thread thread = new Thread(TextureCompressionScheduler::runPendingPrepassDrain, PREPASS_PREP_THREAD_NAME);
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        prepThread = thread;
        thread.start();
    }

    private static void runPendingPrepassDrain() {
        try {
            if (closed) {
                drainPendingDeferredPrepass();
                drainPendingAtlasPrepass();
                return;
            }
            if (!NativeTextureCompressor.isAvailable()) {
                closed = true;
                final int dropped = drainPendingDeferredPrepass() + drainPendingAtlasPrepass() + drainQueue();
                if (NATIVE_UNAVAILABLE_LOGGED.compareAndSet(false, true)) {
                    LOGGER.warn("[SSOptimizer] native BC 压缩器不可用，后台压缩调度器停用（丢弃 "
                            + dropped + " 个待压任务），纹理解码/上传不受影响");
                }
                return;
            }

            while (!closed) {
                final List<AtlasPagePrepassTask> atlasBatch = pollAll(PENDING_ATLAS_PREPASS);
                final List<DeferredPrepassTask> batch = pollAll(PENDING_DEFERRED_PREPASS);
                if (atlasBatch.isEmpty() && batch.isEmpty()) {
                    break;
                }
                if (!atlasBatch.isEmpty()) {
                    enqueueUncachedAtlasBatch(atlasBatch);
                }
                if (!batch.isEmpty()) {
                    enqueueUncachedPrepassBatch(batch);
                }
            }
        } catch (Throwable t) {
            LOGGER.error("[SSOptimizer] 延迟纹理预烘焙筛选线程异常终止", t);
        } finally {
            prepThread = null;
            PREPASS_DRAIN_RUNNING.set(false);
            if (!closed && DEFERRED_PREPASS_RELEASED.get()
                    && (!PENDING_DEFERRED_PREPASS.isEmpty() || !PENDING_ATLAS_PREPASS.isEmpty())) {
                schedulePendingPrepassDrain();
            }
        }
    }

    private static <T> List<T> pollAll(final ConcurrentLinkedQueue<T> queue) {
        final List<T> batch = new ArrayList<>();
        T item;
        while ((item = queue.poll()) != null) {
            batch.add(item);
        }
        return batch;
    }

    private static void enqueueUncachedAtlasBatch(final List<AtlasPagePrepassTask> batch) {
        final List<AtlasPagePrepassTask> uncached = new ArrayList<>(batch.size());
        for (int i = 0; i < batch.size(); i++) {
            final AtlasPagePrepassTask task = batch.get(i);
            if (closed) {
                for (int j = i; j < batch.size(); j++) {
                    releaseTaskInFlight(batch.get(j));
                }
                for (final AtlasPagePrepassTask queued : uncached) {
                    releaseTaskInFlight(queued);
                }
                return;
            }
            if (CompressedTextureCache.hasCachedEntry(task.key())) {
                final SsobcContainer existing = CompressedTextureCache.load(task.key());
                if (existing != null) {
                    IN_FLIGHT.remove(CompressedTextureCache.keyId(task.key()));
                    task.settle(existing);
                    continue;
                }
            }
            uncached.add(task);
        }

        if (uncached.isEmpty()) {
            return;
        }

        final long firstSubmittedCount = enqueueTasks(uncached, true);
        if (closed) {
            return;
        }
        final AtlasPagePrepassTask first = uncached.get(0);
        logFirstSubmission(firstSubmittedCount, first.resourcePath(),
                first.key().width(), first.key().height(), first.key().format());
        LOGGER.info("[SSOptimizer] 舰船/武器图集页后台 BC7 压缩入队：" + uncached.size()
                + " 页，单页并行线程 " + resolveWorkerThreadCount());
    }

    private static void enqueueUncachedPrepassBatch(final List<DeferredPrepassTask> batch) {
        final List<DeferredPrepassTask> uncached = new ArrayList<>(batch.size());
        int skippedCached = 0;

        for (int i = 0; i < batch.size(); i++) {
            final DeferredPrepassTask task = batch.get(i);
            if (closed) {
                for (int j = i; j < batch.size(); j++) {
                    IN_FLIGHT_PREPASS_PATHS.remove(batch.get(j).normalizedPath());
                }
                for (final DeferredPrepassTask queued : uncached) {
                    IN_FLIGHT_PREPASS_PATHS.remove(queued.normalizedPath());
                }
                return;
            }
            if (isPrepassTaskCached(task)) {
                IN_FLIGHT_PREPASS_PATHS.remove(task.normalizedPath());
                skippedCached++;
            } else {
                uncached.add(task);
            }
        }

        if (uncached.isEmpty()) {
            if (skippedCached > 0) {
                LOGGER.debug("[SSOptimizer] 延迟纹理预烘焙筛选完成：全部 " + skippedCached + " 张纹理已命中 BC 缓存");
            }
            return;
        }

        final long firstSubmittedCount = enqueueTasks(uncached, false);
        if (closed) {
            return;
        }
        final DeferredPrepassTask first = uncached.get(0);
        logFirstSubmission(firstSubmittedCount, first.resourcePath(),
                first.width(), first.height(), first.estimatedFormat());
        LOGGER.debug("[SSOptimizer] 后台延迟预烘焙入队 " + uncached.size() + " 张纹理"
                + (skippedCached > 0 ? "（跳过 " + skippedCached + " 张已缓存纹理）" : "")
                + "，工作线程 " + workerThreads.length);
    }

    private static long enqueueTasks(final List<? extends SchedulerTask> tasks, final boolean offerFirst) {
        final long nowNanos = System.nanoTime();
        long firstSubmittedCount = 0L;
        for (int i = 0; i < tasks.size(); i++) {
            final SchedulerTask task = tasks.get(i);
            final long submitted = SUBMITTED.incrementAndGet();
            if (i == 0) {
                firstSubmittedCount = submitted;
            }
            PROGRESS_TRACKER.onTaskSubmitted(task.workUnits(), nowNanos);
            if (offerFirst) {
                QUEUE.offerFirst(task);
            } else {
                QUEUE.offerLast(task);
            }
        }
        ensureStarted();
        if (closed) {
            drainQueue();
        }
        return firstSubmittedCount;
    }

    private static boolean isPrepassTaskCached(final DeferredPrepassTask task) {
        if (task == null) {
            return false;
        }
        if (task.hasExpectedHash()) {
            final CompressedTextureCache.Key key = new CompressedTextureCache.Key(
                    task.expectedSourceHash(), task.width(), task.height(),
                    task.mipmaps(), task.estimatedFormat(), task.quality());
            return CompressedTextureCache.hasCachedEntry(key);
        }
        if (task.sourceFingerprint() == null) {
            return false;
        }
        if (CompressedTextureCache.probeMatchingCachedKey(
                task.resourcePath(), task.sourceFingerprint(), task.width(), task.height(),
                task.mipmaps(), task.estimatedFormat(), task.quality()) != null) {
            return true;
        }
        return task.mayFallbackToBc1()
                && CompressedTextureCache.probeMatchingCachedKey(
                        task.resourcePath(), task.sourceFingerprint(), task.width(), task.height(),
                        task.mipmaps(), Format.BC1, task.quality()) != null;
    }

    private static void ensureStarted() {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        if (HOOK_REGISTERED.compareAndSet(false, true)) {
            // JVM 关停阶段虚拟线程调度器已停用，shutdown hook 必须使用平台线程。
            Runtime.getRuntime().addShutdownHook(new Thread(TextureCompressionScheduler::shutdown));
        }

        final int threadCount = resolveWorkerThreadCount();
        PROGRESS_TRACKER.setWorkerThreadCount(threadCount);

        final Thread[] threads = new Thread[threadCount];
        for (int i = 0; i < threadCount; i++) {
            final Thread worker = new Thread(TextureCompressionScheduler::runWorker, THREAD_NAME_PREFIX + (i + 1));
            worker.setDaemon(true);
            worker.setPriority(Thread.MIN_PRIORITY);
            threads[i] = worker;
        }
        workerThreads = threads;
        for (final Thread worker : threads) {
            worker.start();
        }
    }

    private static void runWorker() {
        if (!NativeTextureCompressor.isAvailable()) {
            closed = true;
            final int dropped = drainQueue();
            if (NATIVE_UNAVAILABLE_LOGGED.compareAndSet(false, true)) {
                LOGGER.warn("[SSOptimizer] native BC 压缩器不可用，后台压缩调度器停用（丢弃 "
                        + dropped + " 个待压任务），纹理解码/上传不受影响");
            }
            return;
        }

        ByteBuffer reusableDirectPixels = null;

        while (!closed) {
            final SchedulerTask task;
            try {
                task = QUEUE.pollFirst(200L, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                break;
            }
            if (task == null) {
                continue;
            }

            final long taskStartNanos = System.nanoTime();
            boolean succeeded = false;
            try {
                if (task instanceof CompressionTask compressionTask) {
                    final CompressOutcome outcome = compressAndStore(
                            compressionTask.resourcePath(),
                            compressionTask.key(),
                            null,
                            compressionTask.mipLevels(),
                            compressionTask.useAlpha(),
                            compressionTask.rgbaPixels(),
                            reusableDirectPixels,
                            taskStartNanos);
                    succeeded = outcome.succeeded();
                    reusableDirectPixels = outcome.reusableBuffer();
                } else if (task instanceof DeferredPrepassTask prepassTask) {
                    final CompressOutcome outcome = processDeferredPrepass(prepassTask, reusableDirectPixels);
                    succeeded = outcome.succeeded();
                    reusableDirectPixels = outcome.reusableBuffer();
                } else {
                    succeeded = processAtlasPagePrepass((AtlasPagePrepassTask) task);
                }
            } catch (Throwable t) {
                // native Error 不得终止 worker。
                FAILED.incrementAndGet();
                LOGGER.error("[SSOptimizer] 纹理压缩任务异常终止（" + task.resourcePath() + "）", t);
            } finally {
                final long finishNanos = System.nanoTime();
                releaseTaskInFlight(task);
                PROGRESS_TRACKER.onTaskFinished(
                        task.workUnits(),
                        Math.max(1L, finishNanos - taskStartNanos),
                        succeeded,
                        finishNanos
                );
            }
            if (task instanceof DeferredPrepassTask || task instanceof AtlasPagePrepassTask) {
                Thread.yield();
            }
        }

        final int dropped = drainQueue();
        if (dropped > 0) {
            LOGGER.debug("[SSOptimizer] 纹理压缩调度器停止，丢弃 " + dropped + " 个未完成的任务");
        }
    }

    private static ByteBuffer ensureDirectBuffer(final ByteBuffer existing, final int requiredBytes) {
        if (existing != null && existing.capacity() >= requiredBytes) {
            existing.clear();
            return existing;
        }
        return BufferUtils.createByteBuffer(requiredBytes);
    }

    private static ByteBuffer trimReusableBuffer(final ByteBuffer buffer) {
        return (buffer != null && buffer.capacity() <= MAX_REUSABLE_DIRECT_BUFFER_BYTES) ? buffer : null;
    }

    private static CompressOutcome compressAndStore(final String resourcePath,
                                                    final CompressedTextureCache.Key key,
                                                    final TextureSourceFingerprint sourceFingerprint,
                                                    final int mipLevels,
                                                    final boolean useAlpha,
                                                    final byte[] rgbaPixels,
                                                    final ByteBuffer reusableBuffer,
                                                    final long startNanos) {
        final ByteBuffer directPixels = ensureDirectBuffer(reusableBuffer, rgbaPixels.length);
        directPixels.clear();
        directPixels.put(rgbaPixels);
        directPixels.flip();

        final byte[] container = NativeTextureCompressor.compress(
                key.format().nativeId(), directPixels,
                key.width(), key.height(), mipLevels, key.quality(),
                useAlpha);
        if (container == null) {
            noteCompressionReturnedNull(resourcePath, key);
            return new CompressOutcome(false, trimReusableBuffer(directPixels));
        }

        completeTask(resourcePath, key, sourceFingerprint, rgbaPixels.length, container, startNanos);
        return new CompressOutcome(true, trimReusableBuffer(directPixels));
    }

    private static CompressOutcome processDeferredPrepass(final DeferredPrepassTask task,
                                                          final ByteBuffer reusableBuffer) {
        final long startNanos = System.nanoTime();
        if (isPrepassTaskCached(task)) {
            return new CompressOutcome(true, reusableBuffer);
        }

        DecodedPrepass decoded = decodeDeferredPrepass(task);
        if (decoded == null) {
            return new CompressOutcome(false, reusableBuffer);
        }
        if (decoded.key() == null) {
            return new CompressOutcome(true, reusableBuffer);
        }

        CompressedTextureCache.Key actualKey = decoded.key();
        if (CompressedTextureCache.hasCachedEntry(actualKey)) {
            final SsobcContainer existing = CompressedTextureCache.load(actualKey);
            if (existing != null) {
                CompressedTextureCache.store(actualKey, existing.raw(), task.resourcePath(),
                        resolveFingerprintForStore(task.resourcePath(), task.sourceFingerprint()));
                return new CompressOutcome(true, reusableBuffer);
            }
            // load 返回 null 表示损坏缓存已被删除，若此前跳过了解码则补做一次解码继续重压。
            if (decoded.rgbaPixels() == null) {
                decoded = decodeDeferredPrepass(task);
                if (decoded == null) {
                    return new CompressOutcome(false, reusableBuffer);
                }
                if (decoded.key() == null) {
                    return new CompressOutcome(true, reusableBuffer);
                }
                actualKey = decoded.key();
            }
        }
        if (decoded.rgbaPixels() == null) {
            FAILED.incrementAndGet();
            LOGGER.warn("[SSOptimizer] 延迟预烘焙缓存条目在读取前失效（" + task.resourcePath() + "），跳过本次压缩");
            return new CompressOutcome(false, reusableBuffer);
        }

        if (!markInFlight(actualKey)) {
            return new CompressOutcome(true, reusableBuffer);
        }
        try {
            return compressAndStore(task.resourcePath(), actualKey, task.sourceFingerprint(),
                    decoded.mipLevels(), decoded.useAlpha(), decoded.rgbaPixels(),
                    reusableBuffer, startNanos);
        } finally {
            IN_FLIGHT.remove(CompressedTextureCache.keyId(actualKey));
        }
    }

    private static DecodedPrepass decodeDeferredPrepass(final DeferredPrepassTask task) {
        final byte[] sourceBytes = TextureResourceLoader.readRebuildSourceBytes(task.resourcePath());
        if (sourceBytes == null) {
            FAILED.incrementAndGet();
            return null;
        }

        final String actualHash = Digests.sha256Hex(sourceBytes);
        if (task.hasExpectedHash() && !actualHash.equals(task.expectedSourceHash())) {
            FAILED.incrementAndGet();
            LOGGER.warn("[SSOptimizer] 延迟预烘焙源哈希与登记键不一致（" + task.resourcePath()
                    + ": registered=" + task.expectedSourceHash() + ", actual=" + actualHash + "），跳过压缩");
            return null;
        }

        if (!task.mayFallbackToBc1()) {
            final CompressedTextureCache.Key estimatedKey = new CompressedTextureCache.Key(
                    actualHash, task.width(), task.height(), task.mipmaps(), task.estimatedFormat(), task.quality());
            if (CompressedTextureCache.hasCachedEntry(estimatedKey)) {
                return new DecodedPrepass(estimatedKey,
                        task.mipmaps() ? SsobcContainer.fullChainLevels(task.width(), task.height()) : 1,
                        task.useAlpha(),
                        null);
            }
        }

        final BufferedImage decoded;
        try {
            decoded = FastResourceImageDecoder.decodeUntracked(sourceBytes);
        } catch (IOException e) {
            FAILED.incrementAndGet();
            LOGGER.warn("[SSOptimizer] 延迟预烘焙解码失败（" + task.resourcePath() + "）", e);
            return null;
        }
        if (decoded == null) {
            FAILED.incrementAndGet();
            LOGGER.warn("[SSOptimizer] 延迟预烘焙解码无结果（" + task.resourcePath() + "），跳过压缩");
            return null;
        }

        final TexturePixelConversionResult result = TexturePixelConverter.convert(decoded);
        final int actualWidth = result.textureWidth();
        final int actualHeight = result.textureHeight();
        final Format actualFormat;
        final boolean actualUseAlpha;
        if (task.hasExpectedHash()) {
            if (actualWidth != task.width() || actualHeight != task.height()) {
                FAILED.incrementAndGet();
                LOGGER.warn("[SSOptimizer] 延迟预烘焙转换尺寸与登记键不一致（" + task.resourcePath()
                        + ": key=" + task.width() + 'x' + task.height()
                        + ", actual=" + actualWidth + 'x' + actualHeight + "），跳过压缩");
                return null;
            }
            actualFormat = task.estimatedFormat();
            actualUseAlpha = task.useAlpha();
        } else {
            actualFormat = TextureCompressionEligibility.selectFormat(
                    task.resourcePath(),
                    actualWidth,
                    actualHeight,
                    result.alphaKind(),
                    task.glPreferredFormat(),
                    task.s3tcAvailable(),
                    task.bc1ForOpaque());
            if (actualFormat == Format.NONE) {
                return new DecodedPrepass(null, 0, false, null);
            }
            actualUseAlpha = TextureCompressionEligibility.usesPunchThroughAlpha(actualFormat, result.alphaKind());
        }

        final int actualMipLevels = task.mipmaps() ? SsobcContainer.fullChainLevels(actualWidth, actualHeight) : 1;
        final CompressedTextureCache.Key actualKey = new CompressedTextureCache.Key(
                actualHash, actualWidth, actualHeight, task.mipmaps(), actualFormat, task.quality());
        if (CompressedTextureCache.hasCachedEntry(actualKey)) {
            return new DecodedPrepass(actualKey, actualMipLevels, actualUseAlpha, null);
        }

        final byte[] rgbaPixels = copyAsRgba8(result.buffer(), actualWidth, actualHeight);
        if (rgbaPixels == null) {
            FAILED.incrementAndGet();
            LOGGER.warn("[SSOptimizer] 延迟预烘焙像素缓冲形态非法（" + task.resourcePath() + "），跳过压缩");
            return null;
        }
        return new DecodedPrepass(actualKey, actualMipLevels, actualUseAlpha, rgbaPixels);
    }

    private static boolean processAtlasPagePrepass(final AtlasPagePrepassTask task) {
        synchronized (ATLAS_PAGE_ENCODE_LOCK) {
            if (closed) {
                return false;
            }
            final long startNanos = System.nanoTime();
            final CompressedTextureCache.Key key = task.key();
            if (CompressedTextureCache.hasCachedEntry(key)) {
                final SsobcContainer existing = CompressedTextureCache.load(key);
                if (existing != null) {
                    task.settle(existing);
                    return true;
                }
            }

            final ByteBuffer pagePixels = task.pixelSupplier().get();
            if (pagePixels == null || !pagePixels.isDirect()) {
                FAILED.incrementAndGet();
                LOGGER.warn("[SSOptimizer] 图集页后台压缩像素合成返回空或非 direct 缓冲: " + task.resourcePath());
                return false;
            }

            final int parallelThreads = Math.max(1, resolveWorkerThreadCount());
            final byte[] containerBytes = NativeTextureCompressor.compressParallel(
                    key.format().nativeId(),
                    pagePixels,
                    key.width(),
                    key.height(),
                    task.mipLevels(),
                    key.quality(),
                    false,
                    parallelThreads);
            if (containerBytes == null) {
                noteCompressionReturnedNull(task.resourcePath(), key);
                return false;
            }

            CompressedTextureCache.store(key, containerBytes, task.resourcePath(), null);
            final SsobcContainer parsed = SsobcContainer.parse(containerBytes);
            if (parsed == null) {
                FAILED.incrementAndGet();
                LOGGER.warn("[SSOptimizer] 图集页压缩产物解析失败: " + task.resourcePath());
                return false;
            }

            COMPLETED.incrementAndGet();
            task.settle(parsed);
            final long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;
            LOGGER.info("[SSOptimizer] 图集页 BC7 压缩完成 " + task.resourcePath()
                    + " (" + key.width() + 'x' + key.height() + ", " + parallelThreads + " 线程): "
                    + (pagePixels.capacity() / (1024 * 1024)) + " MiB -> "
                    + (containerBytes.length / (1024 * 1024)) + " MiB, " + elapsedMillis + " ms");
            return true;
        }
    }

    private static void completeTask(final String resourcePath,
                                     final CompressedTextureCache.Key key,
                                     final TextureSourceFingerprint sourceFingerprint,
                                     final int inputBytes,
                                     final byte[] container,
                                     final long startNanos) {
        CompressedTextureCache.store(key, container, resourcePath,
                resolveFingerprintForStore(resourcePath, sourceFingerprint));
        final long completed = COMPLETED.incrementAndGet();

        final CompressionCompletionListener listener = completionListener;
        if (listener != null) {
            listener.onCompressionCompleted(resourcePath, key);
        }

        final long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;
        LOGGER.debug("[SSOptimizer] 纹理压缩完成 " + resourcePath
                + ": " + inputBytes + " -> " + container.length + " bytes, "
                + elapsedMillis + " ms");
        if (completed == 1L || completed % PROGRESS_LOG_INTERVAL == 0L) {
            LOGGER.debug("[SSOptimizer] 纹理压缩进度：已完成 " + completed
                    + "，失败 " + FAILED.get() + "，在队 " + QUEUE.size());
        }
    }

    private static TextureSourceFingerprint resolveFingerprintForStore(final String resourcePath,
                                                                       final TextureSourceFingerprint existing) {
        return existing != null ? existing : TextureResourceLoader.probeManagedFingerprint(resourcePath, resourcePath);
    }

    private static void noteCompressionReturnedNull(final String resourcePath,
                                                    final CompressedTextureCache.Key key) {
        final long failures = FAILED.incrementAndGet();
        if (failures <= FAILURE_LOG_LIMIT) {
            LOGGER.warn("[SSOptimizer] native BC 压缩返回空结果（" + resourcePath
                    + " " + key.width() + 'x' + key.height()
                    + ", " + key.format().tag() + "），按压缩不可用降级");
        }
    }

    private static void releaseTaskInFlight(final SchedulerTask task) {
        if (task instanceof CompressionTask compressionTask) {
            IN_FLIGHT.remove(CompressedTextureCache.keyId(compressionTask.key()));
        } else if (task instanceof DeferredPrepassTask prepassTask) {
            IN_FLIGHT_PREPASS_PATHS.remove(prepassTask.normalizedPath());
        } else if (task instanceof AtlasPagePrepassTask atlasTask) {
            IN_FLIGHT.remove(CompressedTextureCache.keyId(atlasTask.key()));
            atlasTask.settle(null);
        }
    }

    private static int drainPendingAtlasPrepass() {
        int dropped = 0;
        AtlasPagePrepassTask task;
        while ((task = PENDING_ATLAS_PREPASS.poll()) != null) {
            releaseTaskInFlight(task);
            dropped++;
        }
        if (dropped > 0) {
            DROPPED.addAndGet(dropped);
        }
        return dropped;
    }

    private static int drainPendingDeferredPrepass() {
        int dropped = 0;
        DeferredPrepassTask task;
        while ((task = PENDING_DEFERRED_PREPASS.poll()) != null) {
            IN_FLIGHT_PREPASS_PATHS.remove(task.normalizedPath());
            dropped++;
        }
        if (dropped > 0) {
            DROPPED.addAndGet(dropped);
        }
        return dropped;
    }

    private static int drainQueue() {
        int dropped = 0;
        SchedulerTask task;
        final long nowNanos = System.nanoTime();
        while ((task = QUEUE.pollFirst()) != null) {
            releaseTaskInFlight(task);
            PROGRESS_TRACKER.onTaskDropped(task.workUnits(), nowNanos);
            dropped++;
        }
        if (dropped > 0) {
            DROPPED.addAndGet(dropped);
        }
        return dropped;
    }

    public static byte[] copyAsRgba8(final ByteBuffer pixels,
                                     final int width,
                                     final int height) {
        if (pixels == null) {
            return null;
        }
        final long pixelCount = (long) width * height;
        final int capacity = pixels.capacity();
        final ByteBuffer source = pixels.duplicate();

        if (capacity == pixelCount * 4L) {
            final byte[] rgba = new byte[capacity];
            source.position(0);
            source.get(rgba);
            return rgba;
        }
        if (capacity == pixelCount * 3L) {
            final byte[] rgba = new byte[(int) (pixelCount * 4L)];
            source.position(0);
            for (int i = 0; i < pixelCount; i++) {
                rgba[i * 4] = source.get();
                rgba[i * 4 + 1] = source.get();
                rgba[i * 4 + 2] = source.get();
                rgba[i * 4 + 3] = (byte) 0xFF;
            }
            return rgba;
        }
        return null;
    }
}
