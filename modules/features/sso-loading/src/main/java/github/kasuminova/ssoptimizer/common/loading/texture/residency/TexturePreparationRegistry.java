package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureSourceFingerprint;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TexturePixelConversionResult;
import org.apache.log4j.Logger;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

public final class TexturePreparationRegistry {
    private static final Logger LOGGER = Logger.getLogger(TexturePreparationRegistry.class);
    private static final long READY_PIXELS_MAX_BYTES = 128L << 20;

    private static final ConcurrentMap<String, CompletableFuture<Prepared>> PENDING = new ConcurrentHashMap<>();
    private static final AtomicLong READY_PIXEL_BYTES = new AtomicLong(0L);

    private TexturePreparationRegistry() {
    }

    public static final class Prepared {
        private final long sourceByteLength;
        private final TextureResourceLoader.LazyTextureMetadata metadata;
        private final TextureSourceFingerprint sourceFingerprint;
        private final String sourceHash;
        private final int reservedPixelBytes;
        private final AtomicBoolean pixelBytesReleased = new AtomicBoolean(false);
        private volatile TexturePixelConversionResult readyPixels;

        private Prepared(final long sourceByteLength,
                         final TextureResourceLoader.LazyTextureMetadata metadata,
                         final TextureSourceFingerprint sourceFingerprint,
                         final String sourceHash,
                         final TexturePixelConversionResult readyPixels,
                         final int reservedPixelBytes) {
            this.sourceByteLength = sourceByteLength;
            this.metadata = metadata;
            this.sourceFingerprint = sourceFingerprint;
            this.sourceHash = sourceHash;
            this.readyPixels = readyPixels;
            this.reservedPixelBytes = reservedPixelBytes;
        }

        public static Prepared headerOnly(final long sourceByteLength,
                                          final TextureResourceLoader.LazyTextureMetadata headerMetadata) {
            return headerOnly(sourceByteLength, headerMetadata, null);
        }

        public static Prepared headerOnly(final long sourceByteLength,
                                          final TextureResourceLoader.LazyTextureMetadata headerMetadata,
                                          final TextureSourceFingerprint sourceFingerprint) {
            return new Prepared(sourceByteLength, headerMetadata, sourceFingerprint, null, null, 0);
        }

        public static Prepared converted(final long sourceByteLength,
                                         final TextureResourceLoader.LazyTextureMetadata metadata,
                                         final TexturePixelConversionResult pixels) {
            return converted(sourceByteLength, metadata, null, null, pixels);
        }

        public static Prepared converted(final long sourceByteLength,
                                         final TextureResourceLoader.LazyTextureMetadata metadata,
                                         final TextureSourceFingerprint sourceFingerprint,
                                         final String sourceHash,
                                         final TexturePixelConversionResult pixels) {
            if (pixels == null || pixels.buffer() == null) {
                return new Prepared(sourceByteLength, metadata, sourceFingerprint, sourceHash, null, 0);
            }
            final int bytes = pixels.buffer().capacity();
            if (bytes > 0 && reserveReadyPixelBytes(bytes)) {
                return new Prepared(sourceByteLength, metadata, sourceFingerprint, sourceHash, pixels, bytes);
            }
            return new Prepared(sourceByteLength, metadata, sourceFingerprint, sourceHash, null, 0);
        }

        public long sourceByteLength() {
            return sourceByteLength;
        }

        public TextureResourceLoader.LazyTextureMetadata metadata() {
            return metadata;
        }

        public TextureSourceFingerprint sourceFingerprint() {
            return sourceFingerprint;
        }

        public String sourceHash() {
            return sourceHash;
        }

        public TexturePixelConversionResult consumeReadyPixels() {
            final TexturePixelConversionResult pixels = this.readyPixels;
            this.readyPixels = null;
            releasePixelReservation();
            return pixels;
        }

        void releasePixelReservation() {
            this.readyPixels = null;
            if (reservedPixelBytes > 0 && pixelBytesReleased.compareAndSet(false, true)) {
                READY_PIXEL_BYTES.addAndGet(-reservedPixelBytes);
            }
        }
    }

    public static boolean isEnabled() {
        return TextureResourceLoader.isResidencyAvailable();
    }

    public static void track(final String path) {
        if (path == null || !isEnabled()) {
            return;
        }
        PENDING.putIfAbsent(normalizeKey(path), new CompletableFuture<>());
    }

    public static void complete(final String path, final Prepared prepared) {
        if (path == null) {
            if (prepared != null) {
                prepared.releasePixelReservation();
            }
            return;
        }
        final CompletableFuture<Prepared> future = PENDING.get(normalizeKey(path));
        if (future != null) {
            if (!future.complete(prepared) && prepared != null) {
                prepared.releasePixelReservation();
            }
        } else if (prepared != null) {
            prepared.releasePixelReservation();
        }
    }

    public static Prepared await(final String path) {
        if (path == null || !isEnabled()) {
            return null;
        }

        final String key = normalizeKey(path);
        final CompletableFuture<Prepared> future = PENDING.get(key);
        if (future == null) {
            return null;
        }

        Prepared result = null;
        try {
            result = future.get();
            return result;
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            releaseCompletedFuture(future);
            return null;
        } catch (final CancellationException e) {
            return null;
        } catch (final ExecutionException e) {
            LOGGER.warn("[SSOptimizer] Texture preparation failed for " + path + ": " + e.getCause());
            return null;
        } finally {
            PENDING.remove(key, future);
            if (result == null) {
                releaseCompletedFuture(future);
            }
        }
    }

    public static void clear() {
        final Iterator<Map.Entry<String, CompletableFuture<Prepared>>> it = PENDING.entrySet().iterator();
        while (it.hasNext()) {
            final Map.Entry<String, CompletableFuture<Prepared>> entry = it.next();
            it.remove();
            final CompletableFuture<Prepared> future = entry.getValue();
            if (!future.cancel(false)) {
                releaseCompletedFuture(future);
            }
        }
    }

    private static void releaseCompletedFuture(final CompletableFuture<Prepared> future) {
        if (future.isDone() && !future.isCompletedExceptionally() && !future.isCancelled()) {
            final Prepared prepared = future.getNow(null);
            if (prepared != null) {
                prepared.releasePixelReservation();
            }
        }
    }

    private static String normalizeKey(final String path) {
        final String normalized = TextureResourceLoader.normalizeResourcePath(path);
        return normalized.isEmpty() ? path : normalized;
    }

    private static boolean reserveReadyPixelBytes(final int bytes) {
        final long updated = READY_PIXEL_BYTES.addAndGet(bytes);
        if (updated <= READY_PIXELS_MAX_BYTES) {
            return true;
        }
        READY_PIXEL_BYTES.addAndGet(-bytes);
        return false;
    }
}
