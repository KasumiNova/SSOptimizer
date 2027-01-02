package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import github.kasuminova.ssoptimizer.common.loading.texture.compress.SsobcContainer;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureSourceFingerprint;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TexturePixelConversionResult;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public final class TexturePreparationRegistry {

    private static final Logger LOGGER = Logger.getLogger(TexturePreparationRegistry.class);

    private static final long MIN_READY_PIXELS_BYTES = 128L << 20;
    private static final long MAX_READY_PIXELS_BYTES = 1024L << 20;
    private static final long READY_PIXELS_MAX_BYTES = computeReadyPixelBudget(Runtime.getRuntime().maxMemory());

    static long computeReadyPixelBudget(final long maxHeapBytes) {
        if (maxHeapBytes <= 0L || maxHeapBytes == Long.MAX_VALUE) {
            return MIN_READY_PIXELS_BYTES;
        }
        return Math.clamp(maxHeapBytes / 8L, MIN_READY_PIXELS_BYTES, MAX_READY_PIXELS_BYTES);
    }

    private static final ConcurrentMap<String, TrackedEntry> PENDING = new ConcurrentHashMap<>();

    private static final AtomicLong SESSION_GENERATION = new AtomicLong(1L);
    private static final AtomicLong READY_PIXEL_BYTES  = new AtomicLong(0L);

    private static volatile @Nullable ForegroundClaimer foregroundClaimer;

    @FunctionalInterface
    public interface ForegroundClaimer { boolean tryClaimAndPrepare(String normalizedKey, long expectedGeneration); }

    private record TrackedEntry(long generation, CompletableFuture<@Nullable Prepared> future) {
    }

    private TexturePreparationRegistry() {
    }

    public static final class Prepared {

        private final long sourceByteLength;
        private final int  reservedPixelBytes;

        private final @Nullable String sourceHash;

        private final @Nullable TextureSourceFingerprint sourceFingerprint;

        private final TextureResourceLoader.@Nullable LazyTextureMetadata metadata;

        private final AtomicBoolean pixelBytesReleased = new AtomicBoolean(false);

        private final AtomicReference<@Nullable SsobcContainer> readyCompressed;

        private final AtomicReference<@Nullable TexturePixelConversionResult> readyPixels;

        private Prepared(final long sourceByteLength,
                         final TextureResourceLoader.@Nullable LazyTextureMetadata metadata,
                         final @Nullable TextureSourceFingerprint sourceFingerprint,
                         final @Nullable String sourceHash,
                         final @Nullable TexturePixelConversionResult readyPixels,
                         final @Nullable SsobcContainer readyCompressed,
                         final int reservedPixelBytes) {
            this.sourceByteLength = sourceByteLength;
            this.metadata = metadata;
            this.sourceFingerprint = sourceFingerprint;
            this.sourceHash = sourceHash;
            this.readyPixels = new AtomicReference<>(readyPixels);
            this.readyCompressed = new AtomicReference<>(readyCompressed);
            this.reservedPixelBytes = reservedPixelBytes;
        }

        public static Prepared headerOnly(final long sourceByteLength,
                                          final TextureResourceLoader.@Nullable LazyTextureMetadata headerMetadata) {
            return headerOnly(sourceByteLength, headerMetadata, null);
        }

        public static Prepared headerOnly(final long sourceByteLength,
                                          final TextureResourceLoader.@Nullable LazyTextureMetadata headerMetadata,
                                          final @Nullable TextureSourceFingerprint sourceFingerprint) {
            return new Prepared(sourceByteLength, headerMetadata, sourceFingerprint, null, null, null, 0);
        }

        public static Prepared converted(final long sourceByteLength,
                                         final TextureResourceLoader.@Nullable LazyTextureMetadata metadata,
                                         final @Nullable TexturePixelConversionResult pixels) {
            return converted(sourceByteLength, metadata, null, null, pixels);
        }

        public static Prepared converted(final long sourceByteLength,
                                         final TextureResourceLoader.@Nullable LazyTextureMetadata metadata,
                                         final @Nullable TextureSourceFingerprint sourceFingerprint,
                                         final @Nullable String sourceHash,
                                         final @Nullable TexturePixelConversionResult pixels) {
            return converted(null, sourceByteLength, metadata, sourceFingerprint, sourceHash, pixels, false);
        }

        public static Prepared converted(final @Nullable String path,
                                         final long sourceByteLength,
                                         final TextureResourceLoader.@Nullable LazyTextureMetadata metadata,
                                         final @Nullable TextureSourceFingerprint sourceFingerprint,
                                         final @Nullable String sourceHash,
                                         final @Nullable TexturePixelConversionResult pixels,
                                         final boolean allowOverBudget) {
            if (pixels == null || pixels.buffer() == null) {
                return new Prepared(sourceByteLength, metadata, sourceFingerprint, sourceHash, null, null, 0);
            }
            final int bytes = pixels.buffer().capacity();
            if (bytes > 0) {
                final long updated = allowOverBudget
                        ? READY_PIXEL_BYTES.addAndGet(bytes)
                        : tryReserveReadyPixelBytes(bytes);
                if (updated >= 0L) {
                    TexturePreparationTelemetry.recordPreparedReady(bytes, updated);
                    return new Prepared(sourceByteLength, metadata, sourceFingerprint, sourceHash, pixels, null, bytes);
                }
                TexturePreparationTelemetry.recordDroppedAfterDecode(path, bytes);
            }
            return new Prepared(sourceByteLength, metadata, sourceFingerprint, sourceHash, null, null, 0);
        }

        public static Prepared compressed(final @Nullable String path,
                                          final long sourceByteLength,
                                          final TextureResourceLoader.@Nullable LazyTextureMetadata metadata,
                                          final @Nullable TextureSourceFingerprint sourceFingerprint,
                                          final @Nullable String sourceHash,
                                          final @Nullable SsobcContainer compressed,
                                          final boolean allowOverBudget) {
            if (compressed == null || compressed.raw() == null) {
                return new Prepared(sourceByteLength, metadata, sourceFingerprint, sourceHash, null, null, 0);
            }
            final int bytes = compressed.raw().length;
            if (bytes > 0) {
                final long updated = allowOverBudget
                        ? READY_PIXEL_BYTES.addAndGet(bytes)
                        : tryReserveReadyPixelBytes(bytes);
                if (updated >= 0L) {
                    TexturePreparationTelemetry.recordPreparedReady(bytes, updated);
                    return new Prepared(sourceByteLength, metadata, sourceFingerprint, sourceHash, null, compressed, bytes);
                }
                TexturePreparationTelemetry.recordDroppedAfterDecode(path, bytes);
            }
            return new Prepared(sourceByteLength, metadata, sourceFingerprint, sourceHash, null, null, 0);
        }

        public long sourceByteLength() {
            return sourceByteLength;
        }

        public TextureResourceLoader.@Nullable LazyTextureMetadata metadata() {
            return metadata;
        }

        public @Nullable TextureSourceFingerprint sourceFingerprint() {
            return sourceFingerprint;
        }

        public @Nullable String sourceHash() {
            return sourceHash;
        }

        public @Nullable TexturePixelConversionResult consumeReadyPixels() {
            final TexturePixelConversionResult pixels = this.readyPixels.getAndSet(null);
            if (pixels != null) {
                releasePixelReservation();
            }
            return pixels;
        }

        public @Nullable SsobcContainer consumeReadyCompressed() {
            final SsobcContainer compressed = this.readyCompressed.getAndSet(null);
            if (compressed != null) {
                releasePixelReservation();
            }
            return compressed;
        }

        public void releasePixelReservation() {
            this.readyPixels.set(null);
            this.readyCompressed.set(null);
            if (reservedPixelBytes > 0 && pixelBytesReleased.compareAndSet(false, true)) {
                READY_PIXEL_BYTES.addAndGet(-reservedPixelBytes);
            }
        }

        int releaseUnconsumedPixelBytes() {
            final TexturePixelConversionResult pixels = this.readyPixels.getAndSet(null);
            final SsobcContainer compressed = this.readyCompressed.getAndSet(null);
            releasePixelReservation();
            return (pixels != null || compressed != null) ? reservedPixelBytes : 0;
        }

    }

    public static boolean isEnabled() {
        return TextureResourceLoader.isResidencyAvailable();
    }

    public static long readyPixelBudgetBytes() {
        return READY_PIXELS_MAX_BYTES;
    }

    public static boolean wouldExceedReadyPixelBudget(final long estimatedBytes) {
        return estimatedBytes > 0L && READY_PIXEL_BYTES.get() + estimatedBytes > READY_PIXELS_MAX_BYTES;
    }

    public static long currentGeneration() {
        return SESSION_GENERATION.get();
    }

    public static void setForegroundClaimer(final @Nullable ForegroundClaimer claimer) {
        foregroundClaimer = claimer;
    }

    public static void track(final @Nullable String path) {
        if (path == null || !isEnabled()) {
            return;
        }
        trackForGeneration(SESSION_GENERATION.get(), path);
    }

    public static void trackForGeneration(final long generation, final @Nullable String path) {
        if (path == null || generation != SESSION_GENERATION.get()) {
            return;
        }
        PENDING.putIfAbsent(normalizeKey(path), new TrackedEntry(generation, new CompletableFuture<>()));
    }

    public static void complete(final @Nullable String path, final @Nullable Prepared prepared) {
        complete(SESSION_GENERATION.get(), path, prepared);
    }

    public static void complete(final long expectedGeneration, final @Nullable String path, final @Nullable Prepared prepared) {
        if (path == null) {
            if (prepared != null) {
                prepared.releasePixelReservation();
            }
            return;
        }
        if (expectedGeneration != SESSION_GENERATION.get()) {
            if (prepared != null) {
                prepared.releasePixelReservation();
            }
            return;
        }
        final TrackedEntry entry = PENDING.get(normalizeKey(path));
        if (entry != null && entry.generation() == expectedGeneration) {
            if (!entry.future().complete(prepared) && prepared != null) {
                prepared.releasePixelReservation();
            }
        } else if (prepared != null) {
            prepared.releasePixelReservation();
        }
    }

    public static @Nullable Prepared await(final @Nullable String path) {
        if (path == null || !isEnabled()) {
            return null;
        }
        return awaitTracked(path);
    }

    static @Nullable Prepared awaitTracked(final @Nullable String path) {
        if (path == null) {
            return null;
        }
        final String key = normalizeKey(path);
        final TrackedEntry entry = PENDING.get(key);
        if (entry == null) {
            return null;
        }
        final CompletableFuture<@Nullable Prepared> future = entry.future();

        if (!future.isDone()) {
            final ForegroundClaimer claimer = foregroundClaimer;
            if (claimer != null) {
                try {
                    if (claimer.tryClaimAndPrepare(key, entry.generation())) {
                        TexturePreparationTelemetry.recordForegroundClaimed();
                    }
                } catch (final Error error) {
                    PENDING.remove(key, entry);
                    releaseCompletedFuture(future);
                    throw error;
                } catch (final RuntimeException e) {
                    LOGGER.warn("[SSOptimizer] 前台认领纹理准备失败: " + path, e);
                }
            }
        }

        Prepared result = null;
        try {
            result = future.get();
            return result;
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.debug("[SSOptimizer] Interrupted while awaiting prepared texture: " + path, e);
            releaseCompletedFuture(future);
            return null;
        } catch (final CancellationException e) {
            LOGGER.debug("[SSOptimizer] Prepared texture wait cancelled for " + path);
            return null;
        } catch (final ExecutionException e) {
            LOGGER.warn("[SSOptimizer] Texture preparation failed for " + path + ": " + e.getCause());
            return null;
        } finally {
            PENDING.remove(key, entry);
            if (result == null) {
                releaseCompletedFuture(future);
            }
        }
    }

    public static long advanceGeneration() {
        return SESSION_GENERATION.getAndIncrement();
    }

    public static void clearUpTo(final long clearedGeneration) {
        final Iterator<Map.Entry<String, TrackedEntry>> it = PENDING.entrySet().iterator();
        while (it.hasNext()) {
            final Map.Entry<String, TrackedEntry> entry = it.next();
            if (entry.getValue().generation() > clearedGeneration) {
                continue;
            }
            it.remove();
            final CompletableFuture<@Nullable Prepared> future = entry.getValue().future();
            if (!future.cancel(false)) {
                releaseCompletedFutureAsUnconsumed(entry.getKey(), future);
            }
        }
        TexturePreparationTelemetry.emitSnapshot(
                "preload_shutdown", READY_PIXELS_MAX_BYTES, READY_PIXEL_BYTES.get(), true);
        TexturePreparationTelemetry.reset();
    }

    public static long clear() {
        final long previousGeneration = advanceGeneration();
        clearUpTo(previousGeneration);
        return previousGeneration;
    }

    static long readyPixelBytesForTests() {
        return READY_PIXEL_BYTES.get();
    }

    private static void releaseCompletedFuture(final CompletableFuture<@Nullable Prepared> future) {
        if (future.isDone() && !future.isCompletedExceptionally() && !future.isCancelled()) {
            final Prepared prepared = future.getNow(null);
            if (prepared != null) {
                prepared.releasePixelReservation();
            }
        }
    }

    private static void releaseCompletedFutureAsUnconsumed(final String key,
                                                           final CompletableFuture<@Nullable Prepared> future) {
        if (future.isDone() && !future.isCompletedExceptionally() && !future.isCancelled()) {
            final Prepared prepared = future.getNow(null);
            if (prepared != null) {
                final int unconsumedBytes = prepared.releaseUnconsumedPixelBytes();
                if (unconsumedBytes > 0) {
                    TexturePreparationTelemetry.recordUnconsumedCleared(key, unconsumedBytes);
                }
            }
        }
    }

    private static String normalizeKey(final String path) {
        final String normalized = TextureResourceLoader.normalizeResourcePath(path);
        return normalized.isEmpty() ? path : normalized;
    }

    private static long tryReserveReadyPixelBytes(final int bytes) {
        final long updated = READY_PIXEL_BYTES.addAndGet(bytes);
        if (updated <= READY_PIXELS_MAX_BYTES) {
            return updated;
        }
        READY_PIXEL_BYTES.addAndGet(-bytes);
        return -1L;
    }

}
