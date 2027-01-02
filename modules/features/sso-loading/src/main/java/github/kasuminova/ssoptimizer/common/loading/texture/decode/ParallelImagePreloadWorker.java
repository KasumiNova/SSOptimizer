package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import github.kasuminova.ssoptimizer.bootstrap.ServiceRegistry;
import github.kasuminova.ssoptimizer.common.concurrent.StartupWorkers;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.CompressedTextureCache;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.SsobcContainer;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionEligibility;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionSupport;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureSourceFingerprint;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TexturePreparationRegistry;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TexturePreparationTelemetry;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureResourceLoader;
import github.kasuminova.ssoptimizer.common.runtime.FontResourceOverride;
import github.kasuminova.ssoptimizer.util.digest.Digests;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

public final class ParallelImagePreloadWorker implements Runnable {

    private static final Logger LOGGER = Logger.getLogger(ParallelImagePreloadWorker.class);

    private static volatile @Nullable LoaderAccess cachedAccess;

    private final LoaderAccess    access;
    private final BooleanSupplier cancelled;

    private final long sessionGeneration;

    public ParallelImagePreloadWorker() {
        this(() -> false, TexturePreparationRegistry.currentGeneration());
    }

    public ParallelImagePreloadWorker(final BooleanSupplier cancelled) {
        this(cancelled, TexturePreparationRegistry.currentGeneration());
    }

    public ParallelImagePreloadWorker(final BooleanSupplier cancelled, final long sessionGeneration) {
        final LoaderAccess installed = cachedAccess;
        if (installed == null) {
            throw new IllegalStateException("Parallel image preload access is not installed");
        }
        this.access = installed;
        this.cancelled = Objects.requireNonNull(cancelled, "cancelled");
        this.sessionGeneration = sessionGeneration;
    }

    public static void installAccess(final List<String> imageQueue,
                                     final Map<String, BufferedImage> imageResults,
                                     final List<String> byteQueue,
                                     final Map<String, byte[]> byteResults,
                                     final BufferedImage imageSentinel,
                                     final byte[] byteSentinel,
                                     final ImageLoader imageLoader,
                                     final ByteLoader byteLoader) {
        cachedAccess = new LoaderAccess(imageQueue, imageResults, byteQueue, byteResults,
                imageSentinel, byteSentinel, imageLoader, byteLoader);
    }

    /**
     * 当请求的图片仍在同代预加载队列中尚未出队时，由当前调用线程直接摘除并立即完成解码准备，
     * 避免前台排在后台队列末尾等待。若已被后台工作线程出队或不属于该会话代号则返回 false。
     */
    public static boolean tryClaimAndProcessNow(final @Nullable String normalizedOrRawPath, final long expectedGeneration) {
        final LoaderAccess installed = cachedAccess;
        if (installed == null || normalizedOrRawPath == null) {
            return false;
        }
        final ParallelImagePreloadQueueTracker.QueuedImage claimed = ParallelImagePreloadQueueTracker.claimQueuedImage(
                installed.imageQueue(),
                installed.imageResults(),
                installed.imageSentinel(),
                normalizedOrRawPath,
                expectedGeneration);
        if (claimed == null) {
            return false;
        }
        try {
            processImage(installed, claimed, true);
            return true;
        } catch (final Throwable throwable) {
            removeSentinelIfCurrentGeneration(installed, claimed.normalizedKey(), claimed.generation());
            TexturePreparationRegistry.complete(claimed.generation(), claimed.normalizedKey(), null);
            if (throwable instanceof Error error) {
                throw error;
            }
            if (isInterruptedFailure(throwable)) {
                Thread.currentThread().interrupt();
                LOGGER.warn("[SSOptimizer] Foreground claimed image decode interrupted for " + claimed.rawPath(), throwable);
                return true;
            }
            LOGGER.error("[SSOptimizer] Foreground claimed image decode failed for " + claimed.rawPath(), throwable);
            return true;
        } finally {
            ParallelImagePreloadQueueTracker.completeImage(claimed.normalizedKey(), claimed.generation());
        }
    }

    private static boolean isInterruptedFailure(final Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof InterruptedException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    @Override
    public void run() {
        try {
            processByteQueue();
            if (isStopped()) {
                return;
            }
            processImageQueue();
        } finally {
            if (StartupWorkers.isStartupWorkerThread()) {
                Thread.interrupted();
            }
        }
    }

    private boolean isStopped() {
        return cancelled.getAsBoolean()
                || sessionGeneration != TexturePreparationRegistry.currentGeneration()
                || Thread.currentThread().isInterrupted();
    }

    private void processByteQueue() {
        while (!isStopped()) {
            final String path = ParallelImagePreloadQueueTracker.dequeueBytes(
                    access.byteQueue(),
                    access.byteResults(),
                    access.byteSentinel()
            );
            if (path == null) {
                return;
            }

            try {
                final byte[] loaded = access.loadBytes(path);
                if (loaded != null) {
                    access.byteResults().put(path, loaded);
                } else {
                    access.byteResults().remove(path);
                }
            } catch (final Exception exception) {
                access.byteResults().remove(path);
                if (isInterruptedFailure(exception)) {
                    if (!cancelled.getAsBoolean()) {
                        LOGGER.warn("[SSOptimizer] Image preload byte load interrupted unexpectedly for " + path, exception);
                    }
                    Thread.currentThread().interrupt();
                    return;
                }
                LOGGER.error("[SSOptimizer] Image preload byte load failed for " + path, exception);
            } finally {
                ParallelImagePreloadQueueTracker.completeBytes(path);
            }

            if (isStopped()) {
                return;
            }
        }
    }

    private void processImageQueue() {
        while (!isStopped()) {
            final ParallelImagePreloadQueueTracker.QueuedImage queued = ParallelImagePreloadQueueTracker.dequeueImage(
                    access.imageQueue(),
                    access.imageResults(),
                    access.imageSentinel(),
                    sessionGeneration
            );
            if (queued == null) {
                return;
            }

            try {
                processImage(access, queued, false);
            } catch (final Throwable throwable) {
                removeSentinelIfCurrentGeneration(access, queued.normalizedKey(), queued.generation());
                TexturePreparationRegistry.complete(queued.generation(), queued.normalizedKey(), null);
                if (throwable instanceof Error error) {
                    throw error;
                }
                if (isInterruptedFailure(throwable)) {
                    if (!cancelled.getAsBoolean()) {
                        LOGGER.warn("[SSOptimizer] Image preload decode interrupted unexpectedly for " + queued.rawPath(), throwable);
                    }
                    Thread.currentThread().interrupt();
                    return;
                }
                LOGGER.error("[SSOptimizer] Image preload decode failed for " + queued.rawPath(), throwable);
            } finally {
                ParallelImagePreloadQueueTracker.completeImage(queued.normalizedKey(), queued.generation());
            }

            if (isStopped()) {
                return;
            }
        }
    }

    private static void processImage(final LoaderAccess access,
                                     final ParallelImagePreloadQueueTracker.QueuedImage queued,
                                     final boolean foregroundClaim)
            throws IOException {
        final String rawPath = queued.rawPath();
        final String effectivePath = queued.normalizedKey();
        final long expectedGeneration = queued.generation();

        if (!TexturePreparationRegistry.isEnabled() || isFontOverridePath(effectivePath)) {
            final BufferedImage decoded = access.loadImage(rawPath);
            if (decoded != null && expectedGeneration == TexturePreparationRegistry.currentGeneration()) {
                access.imageResults().put(effectivePath, decoded);
            } else {
                removeSentinelIfCurrentGeneration(access, effectivePath, expectedGeneration);
            }
            TexturePreparationRegistry.complete(expectedGeneration, effectivePath, null);
            return;
        }

        final TextureSourceFingerprint probedFingerprint = TextureResourceLoader.probeManagedFingerprint(rawPath, effectivePath);
        final AtomicBoolean skippedForBudget = new AtomicBoolean(false);
        final TextureResourceLoader.SingleReadImageSource single = TextureResourceLoader.probeAndOptionallyReadSource(
                effectivePath,
                rawPath,
                probedFingerprint,
                header -> {
                    if (TextureResourceLoader.shouldDeferHeader(effectivePath, header)) {
                        return true;
                    }
                    if (!foregroundClaim
                            && TexturePreparationRegistry.wouldExceedReadyPixelBudget(
                                    header.metadata().estimatedGpuBytes)) {
                        skippedForBudget.set(true);
                        return true;
                    }
                    return false;
                });
        if (single != null && single.skippedFullRead() && single.headerMetadata() != null) {
            if (expectedGeneration != TexturePreparationRegistry.currentGeneration()) {
                return;
            }
            if (skippedForBudget.get()) {
                TexturePreparationTelemetry.recordDroppedBeforeDecode(
                        effectivePath, single.headerMetadata().estimatedGpuBytes);
            } else {
                TexturePreparationTelemetry.recordPreparedDeferred();
            }
            TexturePreparationRegistry.complete(
                    expectedGeneration,
                    effectivePath,
                    TexturePreparationRegistry.Prepared.headerOnly(
                            single.sourceByteLength(),
                            single.headerMetadata(),
                            probedFingerprint));
            removeSentinelIfCurrentGeneration(access, effectivePath, expectedGeneration);
            return;
        }

        final byte[] sourceBytes = single != null ? single.sourceBytes() : null;
        final BufferedImage image = sourceBytes != null
                ? FastResourceImageDecoder.decodeBytes(effectivePath, sourceBytes)
                : access.loadImage(rawPath);
        if (image == null) {
            removeSentinelIfCurrentGeneration(access, effectivePath, expectedGeneration);
            TexturePreparationRegistry.complete(expectedGeneration, effectivePath, null);
            return;
        }

        final long byteLength = sourceBytes != null
                ? sourceBytes.length
                : (probedFingerprint != null ? probedFingerprint.byteLength() : 0L);
        final TexturePixelConversionResult result = TexturePixelConverter.convert(image);
        final TextureResourceLoader.LazyTextureMetadata convertedMetadata = TextureResourceLoader.metadataFrom(
                effectivePath,
                image.getWidth(),
                image.getHeight(),
                image.getColorModel().hasAlpha(),
                result);
        if (expectedGeneration != TexturePreparationRegistry.currentGeneration()) {
            return;
        }
        final String sourceHash = resolvePreloadSourceHash(effectivePath, probedFingerprint, convertedMetadata, sourceBytes);
        if (expectedGeneration != TexturePreparationRegistry.currentGeneration()) {
            return;
        }
        final SsobcContainer preloadedCompressed = tryPreloadCompressed(
                effectivePath, convertedMetadata, result, sourceHash);
        if (expectedGeneration != TexturePreparationRegistry.currentGeneration()) {
            return;
        }
        final TexturePreparationRegistry.Prepared prepared = preloadedCompressed != null
                ? TexturePreparationRegistry.Prepared.compressed(
                        effectivePath, byteLength, convertedMetadata, probedFingerprint,
                        sourceHash, preloadedCompressed, foregroundClaim)
                : TexturePreparationRegistry.Prepared.converted(
                        effectivePath, byteLength, convertedMetadata, probedFingerprint,
                        sourceHash, result, foregroundClaim);
        TexturePreparationRegistry.complete(expectedGeneration, effectivePath, prepared);
        removeSentinelIfCurrentGeneration(access, effectivePath, expectedGeneration);
    }

    private static @Nullable SsobcContainer tryPreloadCompressed(
                                                                 final String effectivePath,
                                                                 final TextureResourceLoader.LazyTextureMetadata metadata,
                                                                 final TexturePixelConversionResult result,
                                                                 final @Nullable String sourceHash) {
        if (sourceHash == null || !TextureCompressionSupport.isEnabled()) {
            return null;
        }
        final TextureCompressionSupport.Format preferredFormat = TextureCompressionSupport.preferredFormat();
        if (preferredFormat == TextureCompressionSupport.Format.NONE) {
            return null;
        }
        final boolean generateMipmaps = TextureUploader.shouldGenerateMipmaps(
                effectivePath, metadata.imageWidth, metadata.imageHeight);
        return TextureCompressionEligibility.resolveCompressedUpload(
                effectivePath,
                result.textureWidth(),
                result.textureHeight(),
                result.alphaKind(),
                preferredFormat,
                TextureCompressionSupport.isS3tcAvailable(),
                sourceHash,
                generateMipmaps,
                CompressedTextureCache::loadForPreload);
    }

    private static void removeSentinelIfCurrentGeneration(final LoaderAccess access,
                                                          final String effectivePath,
                                                          final long expectedGeneration) {
        if (expectedGeneration == TexturePreparationRegistry.currentGeneration()) {
            access.imageResults().remove(effectivePath, access.imageSentinel());
        }
    }

    private static @Nullable String resolvePreloadSourceHash(final String effectivePath,
                                                             final @Nullable TextureSourceFingerprint fingerprint,
                                                             final TextureResourceLoader.LazyTextureMetadata metadata,
                                                             final byte @Nullable [] preReadSourceBytes) {
        if (!TextureCompressionSupport.isEnabled()
                || !TextureCompressionEligibility.isPotentiallyEligible(
                        effectivePath, metadata.textureWidth, metadata.textureHeight)) {
            return null;
        }
        final CompressedTextureCache.Key indexedKey = CompressedTextureCache.probeKeyByResourcePath(effectivePath, fingerprint);
        if (indexedKey != null) {
            return indexedKey.sourceHash();
        }
        final byte[] sourceBytes = preReadSourceBytes != null
                ? preReadSourceBytes
                : TextureResourceLoader.readRebuildSourceBytes(effectivePath);
        return sourceBytes != null ? Digests.sha256Hex(sourceBytes) : null;
    }

    private static boolean isFontOverridePath(final String normalizedPath) {
        final FontResourceOverride fontOverrideService = fontResourceOverride();
        return fontOverrideService != null
                && fontOverrideService.isEnabled()
                && fontOverrideService.isOverriddenPath(fontOverrideService.normalize(normalizedPath));
    }

    @FunctionalInterface
    public interface ImageLoader {

        @Nullable
        BufferedImage load(String path) throws IOException;

    }

    @FunctionalInterface
    public interface ByteLoader { byte @Nullable [] load(String path) throws IOException; }

    private record LoaderAccess(
            List<String> imageQueue,
            Map<String, BufferedImage> imageResults,
            List<String> byteQueue,
            Map<String, byte[]> byteResults,
            BufferedImage imageSentinel,
            byte[] byteSentinel,
            ImageLoader imageLoader,
            ByteLoader byteLoader
    ) {

        private @Nullable BufferedImage loadImage(final String path) throws IOException {
            return imageLoader.load(path);
        }

        private byte @Nullable [] loadBytes(final String path) throws IOException {
            return byteLoader.load(path);
        }

    }

    private static @Nullable FontResourceOverride fontResourceOverride() {
        return ServiceRegistry.getOrNull(FontResourceOverride.class);
    }

}
