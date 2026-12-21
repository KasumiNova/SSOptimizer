package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import github.kasuminova.ssoptimizer.common.loading.texture.compress.CompressedTextureCache;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionEligibility;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionSupport;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureSourceFingerprint;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.LazyTextureManager;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TexturePreparationRegistry;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureResourceLoader;
import github.kasuminova.ssoptimizer.common.runtime.FontResourceOverride;
import github.kasuminova.ssoptimizer.bootstrap.ServiceRegistry;
import github.kasuminova.ssoptimizer.util.digest.Digests;
import org.apache.log4j.Logger;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.List;
import java.util.Map;

public final class ParallelImagePreloadWorker implements Runnable {
    private static final Logger LOGGER = Logger.getLogger(ParallelImagePreloadWorker.class);

    private static volatile LoaderAccess cachedAccess;

    private final LoaderAccess access;

    public ParallelImagePreloadWorker() {
        final LoaderAccess installed = cachedAccess;
        if (installed == null) {
            throw new IllegalStateException("Parallel image preload access is not installed");
        }
        this.access = installed;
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
        processByteQueue();
        if (Thread.currentThread().isInterrupted()) {
            return;
        }
        processImageQueue();
    }

    private void processByteQueue() {
        while (true) {
            String path = ParallelImagePreloadQueueTracker.dequeueBytes(
                    access.byteQueue(),
                    access.byteResults(),
                    access.byteSentinel()
            );
            if (path == null) {
                return;
            }

            try {
                access.byteResults().put(path, access.loadBytes(path));
            } catch (Exception exception) {
                access.byteResults().remove(path);
                if (isInterruptedFailure(exception)) {
                    Thread.currentThread().interrupt();
                    return;
                }
                LOGGER.error("[SSOptimizer] Image preload byte load failed for " + path, exception);
            } finally {
                ParallelImagePreloadQueueTracker.completeBytes(path);
            }

            if (Thread.interrupted()) {
                return;
            }
        }
    }

    private void processImageQueue() {
        while (true) {
            String path = ParallelImagePreloadQueueTracker.dequeueImage(
                    access.imageQueue(),
                    access.imageResults(),
                    access.imageSentinel()
            );
            if (path == null) {
                return;
            }

            try {
                processImage(path);
            } catch (Throwable throwable) {
                access.imageResults().remove(path);
                TexturePreparationRegistry.complete(path, null);
                if (throwable instanceof Error error) {
                    throw error;
                }
                if (isInterruptedFailure(throwable)) {
                    Thread.currentThread().interrupt();
                    return;
                }
                LOGGER.error("[SSOptimizer] Image preload decode failed for " + path, throwable);
            } finally {
                ParallelImagePreloadQueueTracker.completeImage(path);
            }

            if (Thread.interrupted()) {
                return;
            }
        }
    }

    private void processImage(final String path) throws IOException {
        if (!TexturePreparationRegistry.isEnabled() || isFontOverridePath(path)) {
            access.imageResults().put(path, access.loadImage(path));
            TexturePreparationRegistry.complete(path, null);
            return;
        }

        final TextureSourceFingerprint probedFingerprint = LazyTextureManager.probeManagedFingerprint(path, path);
        final TextureResourceLoader.HeaderProbeResult headerResult =
                TextureResourceLoader.probeHeaderMetadata(path, path, probedFingerprint);
        if (headerResult != null && LazyTextureManager.shouldDeferHeader(path, headerResult)) {
            TexturePreparationRegistry.complete(path, TexturePreparationRegistry.Prepared.headerOnly(
                    headerResult.sourceByteLength(),
                    headerResult.metadata(),
                    probedFingerprint));
            access.imageResults().remove(path);
            return;
        }

        final BufferedImage image = access.loadImage(path);
        if (image == null) {
            TexturePreparationRegistry.complete(path, null);
            return;
        }

        final long byteLength = probedFingerprint != null ? probedFingerprint.byteLength() : 0L;
        final TexturePixelConversionResult result = TexturePixelConverter.convert(image);
        final TextureResourceLoader.LazyTextureMetadata convertedMetadata = TextureResourceLoader.metadataFrom(
                path,
                image.getWidth(),
                image.getHeight(),
                image.getColorModel().hasAlpha(),
                result);
        final String sourceHash = resolvePreloadSourceHash(path, probedFingerprint, convertedMetadata);
        TexturePreparationRegistry.complete(path, TexturePreparationRegistry.Prepared.converted(
                byteLength, convertedMetadata, probedFingerprint, sourceHash, result));
        access.imageResults().remove(path);
    }

    private static String resolvePreloadSourceHash(final String path,
                                                   final TextureSourceFingerprint fingerprint,
                                                   final TextureResourceLoader.LazyTextureMetadata metadata) {
        if (!TextureCompressionSupport.isEnabled()
                || !TextureCompressionEligibility.isPotentiallyEligible(
                        path, metadata.textureWidth, metadata.textureHeight)) {
            return null;
        }
        final CompressedTextureCache.Key indexedKey =
                CompressedTextureCache.probeKeyByResourcePath(path, fingerprint);
        if (indexedKey != null) {
            return indexedKey.sourceHash();
        }
        final byte[] sourceBytes = LazyTextureManager.readRebuildSourceBytes(path);
        return sourceBytes != null ? Digests.sha256Hex(sourceBytes) : null;
    }

    private static boolean isFontOverridePath(final String path) {
        final FontResourceOverride fontOverrideService = fontResourceOverride();
        return fontOverrideService != null
                && fontOverrideService.isEnabled()
                && fontOverrideService.isOverriddenPath(fontOverrideService.normalize(path));
    }

    @FunctionalInterface
    public interface ImageLoader {
        BufferedImage load(String path) throws IOException;
    }

    @FunctionalInterface
    public interface ByteLoader {
        byte[] load(String path) throws IOException;
    }

    private record LoaderAccess(List<String> imageQueue,
                                Map<String, BufferedImage> imageResults,
                                List<String> byteQueue,
                                Map<String, byte[]> byteResults,
                                BufferedImage imageSentinel,
                                byte[] byteSentinel,
                                ImageLoader imageLoader,
                                ByteLoader byteLoader) {
        private BufferedImage loadImage(final String path) throws IOException {
            return imageLoader.load(path);
        }

        private byte[] loadBytes(final String path) throws IOException {
            return byteLoader.load(path);
        }
    }

    private static FontResourceOverride fontResourceOverride() {
        return ServiceRegistry.getOrNull(FontResourceOverride.class);
    }
}
