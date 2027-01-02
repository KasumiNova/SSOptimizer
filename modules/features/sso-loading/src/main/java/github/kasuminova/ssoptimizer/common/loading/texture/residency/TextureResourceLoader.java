package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import com.fs.graphics.TextureLoader;
import com.fs.graphics.TextureManager;
import com.fs.util.ResourceLoader;
import github.kasuminova.ssoptimizer.bootstrap.ServiceRegistry;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceIndex;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceLoaderSnapshot;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.AlphaKind;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.CompressedTextureCache;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.SsobcContainer;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionEligibility;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionSupport;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureDimensionSupport;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureSourceFingerprint;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.DecodedTextureData;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.FastResourceImageDecoder;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.ImageHeaderProbe;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TexturePixelConversionResult;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TexturePixelConverter;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TextureUploader;
import github.kasuminova.ssoptimizer.common.runtime.FontResourceOverride;
import github.kasuminova.ssoptimizer.util.digest.Digests;
import github.kasuminova.ssoptimizer.util.io.ResourcePaths;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.function.Predicate;

public final class TextureResourceLoader {

    private static final Logger LOGGER = Logger.getLogger(TextureResourceLoader.class);

    private static final int TARGET_2D = 3553;

    private static final int INTERNAL_FORMAT_RGBA = 6408;

    private static final int HEADER_STREAM_BUFFER_BYTES = 8192;
    private static final int HEADER_MARK_LIMIT_BYTES    = 65536;

    private TextureResourceLoader() {
    }

    public static com.fs.graphics.TextureObject loadTexture(
            final TextureLoader loader,
            final HashMap<String, com.fs.graphics.TextureObject> textureCache,
            final String resourcePath)
            throws IOException {
        TextureCompressionSupport.preferredFormat();
        final com.fs.graphics.TextureObject cached = getCachedTexture(loader, textureCache, resourcePath);
        if (cached != null) {
            TextureContextTracker.ensureContextBoundTextureTracked(cached, resourcePath);
            return cached;
        }

        final String normalizedPath = normalizeResourcePath(resourcePath);
        final String effectivePath = normalizedPath.isEmpty() ? resourcePath : normalizedPath;
        if (!effectivePath.equals(resourcePath)) {
            final com.fs.graphics.TextureObject normalizedCached = getCachedTexture(loader, textureCache, effectivePath);
            if (normalizedCached != null) {
                cacheTexture(loader, textureCache, resourcePath, null, normalizedCached);
                TextureContextTracker.ensureContextBoundTextureTracked(normalizedCached, effectivePath);
                return normalizedCached;
            }
        }

        if (isOriginalLazyModeEnabled()) {
            final com.fs.graphics.TextureObject texture = new com.fs.graphics.TextureObject(TARGET_2D, -1, effectivePath);
            texture.setDeferredLoadingEnabled(true);
            cacheTexture(loader, textureCache, resourcePath, effectivePath, texture);
            return TextureContextTracker.markTextureLoadedInCurrentContext(texture, effectivePath);
        }

        if (effectivePath == null || effectivePath.isEmpty()) {
            return TextureContextTracker.markTextureLoadedInCurrentContext(
                    eagerLoad(loader, textureCache, resourcePath, resourcePath), resourcePath);
        }

        if (!TextureResidencyPolicy.isEnabled()) {
            if (TextureCompressionSupport.isEnabled() && !isFontOverridePath(effectivePath)) {
                final TextureSourceFingerprint fingerprint = probeManagedFingerprint(resourcePath, effectivePath);
                final SingleReadImageSource single = probeAndOptionallyReadSource(
                        effectivePath,
                        resourcePath,
                        fingerprint,
                        header -> !shouldUseCompressedUploadPath(effectivePath, header.metadata()));
                if (single != null && !single.skippedFullRead() && single.sourceBytes() != null) {
                    return loadDecodedAndUpload(
                            loader, textureCache, resourcePath, effectivePath, false, false, single.sourceBytes());
                }
                if (single == null) {
                    return loadDecodedAndUpload(loader, textureCache, resourcePath, effectivePath, false, false, null);
                }
            }
            return TextureContextTracker.markTextureLoadedInCurrentContext(
                    eagerLoad(loader, textureCache, effectivePath, resourcePath), effectivePath);
        }

        final TexturePreparationRegistry.Prepared prepared = TexturePreparationRegistry.await(effectivePath);
        if (prepared != null) {
            return loadPreparedTexture(loader, textureCache, resourcePath, effectivePath, prepared);
        }

        if (!isFontOverridePath(effectivePath)) {
            final TextureSourceFingerprint sourceFingerprint = probeManagedFingerprint(resourcePath, effectivePath);
            final SingleReadImageSource single = probeAndOptionallyReadSource(
                    effectivePath,
                    resourcePath,
                    sourceFingerprint,
                    header -> shouldDeferHeader(effectivePath, header));
            if (single != null) {
                if (single.skippedFullRead() && single.headerMetadata() != null) {
                    final LazyTextureMetadata headerMetadata = single.headerMetadata();
                    final long now = System.nanoTime();
                    final com.fs.graphics.TextureObject texture = new com.fs.graphics.TextureObject(TARGET_2D, -1, effectivePath);
                    applyMetadata(texture, headerMetadata);
                    TextureResidency.trackPending(texture, effectivePath, null, headerMetadata, now, true);
                    cacheTexture(loader, textureCache, resourcePath, effectivePath, texture);
                    TextureUploader.maybeScheduleDeferredPrepass(effectivePath, sourceFingerprint, headerMetadata);
                    return TextureContextTracker.markTextureLoadedInCurrentContext(texture, effectivePath);
                }
                if (single.sourceBytes() != null) {
                    final LazyTextureMetadata headerMetadata = single.headerMetadata();
                    final boolean trackResidency = headerMetadata == null
                            || TextureResidencyPolicy.shouldTrackResidency(
                                    effectivePath, single.sourceByteLength(), headerMetadata.estimatedGpuBytes);
                    final boolean allowDefer = headerMetadata == null;
                    return loadDecodedAndUpload(
                            loader, textureCache, resourcePath, effectivePath, trackResidency, allowDefer, single.sourceBytes());
                }
            }
        }

        return loadDecodedAndUpload(loader, textureCache, resourcePath, effectivePath, true, true, null);
    }

    private static com.fs.graphics.TextureObject loadDecodedAndUpload(
            final TextureLoader loader,
            final HashMap<String, com.fs.graphics.TextureObject> textureCache,
            final String resourcePath,
            final String effectivePath,
            final boolean allowResidencyTracking,
            final boolean allowDefer,
            final byte @Nullable [] preReadBytes)
            throws IOException {
        final byte[] sourceBytes = preReadBytes != null
                ? preReadBytes
                : readSourceBytes(effectivePath, resourcePath);
        final BufferedImage decoded = FastResourceImageDecoder.decodeBytes(effectivePath, sourceBytes);
        if (decoded == null) {
            return TextureContextTracker.markTextureLoadedInCurrentContext(
                    eagerLoad(loader, textureCache, effectivePath, resourcePath), effectivePath);
        }

        final TexturePixelConversionResult result = TexturePixelConverter.convert(decoded);
        final LazyTextureMetadata metadata = metadataFrom(
                effectivePath,
                decoded.getWidth(),
                decoded.getHeight(),
                decoded.getColorModel().hasAlpha(),
                result);
        final int sourceByteLength = sourceBytes.length;
        final boolean trackResidency = allowResidencyTracking && TextureResidencyPolicy.shouldTrackResidency(
                effectivePath, sourceByteLength, metadata.estimatedGpuBytes);
        final boolean defer = allowDefer && TextureResidencyPolicy.shouldDefer(
                effectivePath, sourceByteLength, metadata.estimatedGpuBytes);
        final long now = System.nanoTime();
        final com.fs.graphics.TextureObject texture = new com.fs.graphics.TextureObject(TARGET_2D, -1, effectivePath);
        applyMetadata(texture, metadata);

        if (trackResidency && defer) {
            final String sourceHash = TextureCompressionSupport.isEnabled() ? Digests.sha256Hex(sourceBytes) : null;
            TextureResidency.trackPending(texture, effectivePath, sourceHash, metadata, now, true);
            cacheTexture(loader, textureCache, resourcePath, effectivePath, texture);
            if (sourceHash != null) {
                TextureUploader.maybeScheduleDeferredPrepass(effectivePath, sourceHash, metadata);
            }
            return TextureContextTracker.markTextureLoadedInCurrentContext(texture, effectivePath);
        }

        final String sourceHash = TextureCompressionSupport.isEnabled() ? Digests.sha256Hex(sourceBytes) : null;
        final DecodedTextureData decodedData = new DecodedTextureData(
                metadata.imageWidth, metadata.imageHeight, metadata.hasAlpha, result);
        final TextureCompressionSupport.Format usedFormat = TextureUploader.uploadConverted(
                texture, TARGET_2D, effectivePath, sourceHash, decodedData);
        if (trackResidency) {
            TextureResidency.trackResident(texture, effectivePath, sourceHash, metadata, now, true, usedFormat);
        }
        cacheTexture(loader, textureCache, resourcePath, effectivePath, texture);
        return TextureContextTracker.markTextureLoadedInCurrentContext(texture, effectivePath);
    }

    private static boolean shouldUseCompressedUploadPath(final String effectivePath,
                                                         final @Nullable LazyTextureMetadata metadata) {
        if (!TextureCompressionSupport.isEnabled() || metadata == null) {
            return false;
        }
        return TextureCompressionEligibility.selectFormat(
                effectivePath,
                metadata.textureWidth,
                metadata.textureHeight,
                metadata.alphaKind,
                TextureCompressionSupport.preferredFormat()) != TextureCompressionSupport.Format.NONE;
    }

    public static @Nullable SingleReadImageSource probeAndOptionallyReadSource(
                                                                               final @Nullable String normalizedPath,
                                                                               final String originalPath,
                                                                               final @Nullable TextureSourceFingerprint sourceFingerprint,
                                                                               final @Nullable Predicate<HeaderProbeResult> skipFullReadPredicate) {
        if (normalizedPath == null || normalizedPath.isEmpty() || isFontOverridePath(normalizedPath)) {
            return null;
        }
        try {
            File directFile = null;
            int knownByteLength = 0;
            if (sourceFingerprint != null && sourceFingerprint.resolvedSourcePath() != null) {
                directFile = new File(sourceFingerprint.resolvedSourcePath());
                knownByteLength = sourceFingerprint.byteLength();
            } else {
                directFile = resolveManagedFile(originalPath);
                if (directFile == null && !normalizedPath.equals(originalPath)) {
                    directFile = resolveManagedFile(normalizedPath);
                }
                if (directFile != null) {
                    knownByteLength = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, directFile.length()));
                }
            }

            try (InputStream raw = openPrimaryStream(directFile, originalPath, normalizedPath)) {
                if (raw == null) {
                    return null;
                }
                if (knownByteLength == 0 && raw instanceof FileInputStream fileStream) {
                    knownByteLength = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, fileStream.getChannel().size()));
                }
                final BufferedInputStream buffered = raw instanceof BufferedInputStream bis
                        ? bis
                        : new BufferedInputStream(raw, HEADER_STREAM_BUFFER_BYTES);
                buffered.mark(HEADER_MARK_LIMIT_BYTES);

                final ImageHeaderProbe.ImageHeader header = ImageHeaderProbe.probe(buffered);
                LazyTextureMetadata headerMetadata = null;
                if (header != null) {
                    final int textureWidth = TextureDimensionSupport.textureDimension(header.width());
                    final int textureHeight = TextureDimensionSupport.textureDimension(header.height());
                    headerMetadata = LazyTextureMetadata.headerOnly(
                            header.width(),
                            header.height(),
                            header.hasAlpha(),
                            textureWidth,
                            textureHeight,
                            TextureUploader.estimateTextureGpuBytes(
                                    normalizedPath,
                                    header.width(),
                                    header.height(),
                                    textureWidth,
                                    textureHeight,
                                    TextureCompressionSupport.Format.NONE)
                    );
                    if (skipFullReadPredicate != null
                            && skipFullReadPredicate.test(new HeaderProbeResult(knownByteLength, headerMetadata))) {
                        return new SingleReadImageSource(knownByteLength, headerMetadata, true, null);
                    }
                }

                byte[] sourceBytes;
                try {
                    buffered.reset();
                    sourceBytes = buffered.readAllBytes();
                } catch (final IOException resetFailed) {
                    LOGGER.debug("[SSOptimizer] 图片头长度超出 mark 缓冲，重新读取完整字节: "
                            + normalizedPath + ": " + resetFailed.getMessage());
                    try (InputStream reopened = openPrimaryStream(directFile, originalPath, normalizedPath)) {
                        sourceBytes = reopened != null ? reopened.readAllBytes() : null;
                    }
                }

                if (sourceBytes == null) {
                    return null;
                }
                return new SingleReadImageSource(sourceBytes.length, headerMetadata, false, sourceBytes);
            }
        } catch (final IOException | RuntimeException e) {
            LOGGER.debug("[SSOptimizer] Single-read image probe failed for " + normalizedPath + ": " + e.getMessage());
            return null;
        }
    }

    private static @Nullable InputStream openPrimaryStream(final @Nullable File directFile,
                                                           final String originalPath,
                                                           final String normalizedPath)
            throws IOException {
        if (directFile != null && directFile.isFile()) {
            return new FileInputStream(directFile);
        }
        return openStream(originalPath, normalizedPath);
    }

    private static boolean isFontOverridePath(final String normalizedPath) {
        final FontResourceOverride fontOverrideService = fontResourceOverride();
        return fontOverrideService != null
                && fontOverrideService.isEnabled()
                && fontOverrideService.isOverriddenPath(fontOverrideService.normalize(normalizedPath));
    }

    public static boolean isResidencyAvailable() {
        return TextureResidencyPolicy.isEnabled() && !isOriginalLazyModeEnabled();
    }

    public static boolean shouldDeferHeader(final @Nullable String resourcePath,
                                            final @Nullable HeaderProbeResult headerResult) {
        if (resourcePath == null || headerResult == null || !isResidencyAvailable()) {
            return false;
        }
        final String effectivePath = normalizeResourcePath(resourcePath);
        final String path = effectivePath.isEmpty() ? resourcePath : effectivePath;
        final LazyTextureMetadata metadata = headerResult.metadata();
        return TextureResidencyPolicy.shouldTrackResidency(path, headerResult.sourceByteLength(), metadata.estimatedGpuBytes)
                && TextureResidencyPolicy.shouldDefer(path, headerResult.sourceByteLength(), metadata.estimatedGpuBytes);
    }

    static boolean isOriginalLazyModeEnabled() {
        return TextureManager.isLazyLoadingEnabled();
    }

    static @Nullable ResolvedDeferredTexture resolveDeferredTextureData(
                                                                        final String resourcePath,
                                                                        final @Nullable String registeredSourceHash) {
        final byte[] sourceBytes = readRebuildSourceBytes(resourcePath);
        if (sourceBytes == null) {
            LOGGER.error("[SSOptimizer] Deferred texture source unreadable: " + resourcePath);
            return null;
        }

        final String rebuiltHash = Digests.sha256Hex(sourceBytes);
        if (registeredSourceHash != null && !registeredSourceHash.isEmpty() && !rebuiltHash.equals(registeredSourceHash)) {
            LOGGER.warn("[SSOptimizer] Deferred texture source hash changed for " + resourcePath
                    + ": registered=" + registeredSourceHash + ", rebuilt=" + rebuiltHash);
        }

        final BufferedImage decoded;
        try {
            decoded = FastResourceImageDecoder.decodeUntracked(sourceBytes);
        } catch (IOException e) {
            LOGGER.error("[SSOptimizer] Failed to decode texture for deferred load: " + resourcePath, e);
            return null;
        }
        if (decoded == null) {
            LOGGER.error("[SSOptimizer] Texture decode produced no image for deferred load: " + resourcePath);
            return null;
        }

        final TexturePixelConversionResult result = TexturePixelConverter.convert(decoded);
        return new ResolvedDeferredTexture(
                new DecodedTextureData(
                        decoded.getWidth(),
                        decoded.getHeight(),
                        decoded.getColorModel().hasAlpha(),
                        result),
                rebuiltHash);
    }

    public static byte @Nullable [] readRebuildSourceBytes(final String resourcePath) {
        try (InputStream input = openStream(resourcePath, resourcePath)) {
            if (input == null) {
                return null;
            }
            return input.readAllBytes();
        } catch (IOException e) {
            LOGGER.error("[SSOptimizer] Failed to read texture source for deferred load: " + resourcePath, e);
            return null;
        }
    }

    private static byte[] readSourceBytes(final String normalizedPath,
                                          final String originalPath)
            throws IOException {
        try (InputStream input = openStream(originalPath, normalizedPath)) {
            if (input == null) {
                throw new IOException("Unable to locate texture resource: " + originalPath);
            }
            return input.readAllBytes();
        }
    }

    private static com.fs.graphics.TextureObject eagerLoad(
            final TextureLoader loader,
            final HashMap<String, com.fs.graphics.TextureObject> textureCache,
            final String loadPath,
            final String requestedPath)
            throws IOException {
        synchronized (loader) {
            final com.fs.graphics.TextureObject existing = textureCache.get(requestedPath);
            if (existing != null) {
                return existing;
            }
            if (loadPath != null && !loadPath.equals(requestedPath)) {
                final com.fs.graphics.TextureObject normalizedExisting = textureCache.get(loadPath);
                if (normalizedExisting != null) {
                    textureCache.put(requestedPath, normalizedExisting);
                    return normalizedExisting;
                }
            }
            final com.fs.graphics.TextureObject texture;
            try {
                texture = loader.loadTextureData(
                        null,
                        loadPath,
                        TARGET_2D,
                        INTERNAL_FORMAT_RGBA,
                        TextureBinding.minFilterForResourcePath(loadPath),
                        TextureBinding.magFilterForResourcePath(loadPath),
                        false
                );
            } catch (final IllegalArgumentException e) {
                LOGGER.error("[SSOptimizer] TextureLoader.loadTextureData 失败: path=" + loadPath
                        + " (requested=" + requestedPath + "), thread=" + Thread.currentThread().getName(), e);
                throw e;
            }
            cacheTextureLocked(textureCache, requestedPath, loadPath, texture);
            return texture;
        }
    }

    private static com.fs.graphics.TextureObject loadPreparedTexture(
            final TextureLoader loader,
            final HashMap<String, com.fs.graphics.TextureObject> textureCache,
            final String requestedPath,
            final String effectivePath,
            final TexturePreparationRegistry.Prepared prepared)
            throws IOException {
        try {
            final LazyTextureMetadata metadata = prepared.metadata();
            if (metadata == null) {
                return TextureContextTracker.markTextureLoadedInCurrentContext(
                        eagerLoad(loader, textureCache, effectivePath, requestedPath), effectivePath);
            }

            final int sourceBytes = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, prepared.sourceByteLength()));
            final boolean trackResidency = TextureResidencyPolicy.shouldTrackResidency(
                    effectivePath, sourceBytes, metadata.estimatedGpuBytes);
            final boolean defer = TextureResidencyPolicy.shouldDefer(
                    effectivePath, sourceBytes, metadata.estimatedGpuBytes);
            final long now = System.nanoTime();

            if (trackResidency && defer) {
                prepared.consumeReadyPixels();
                prepared.consumeReadyCompressed();
                TexturePreparationTelemetry.recordConsumedDeferred();
                final com.fs.graphics.TextureObject texture = new com.fs.graphics.TextureObject(TARGET_2D, -1, effectivePath);
                applyMetadata(texture, metadata);
                TextureResidency.trackPending(texture, effectivePath, prepared.sourceHash(), metadata, now, true);
                cacheTexture(loader, textureCache, requestedPath, effectivePath, texture);
                TextureUploader.maybeScheduleDeferredPrepass(effectivePath, prepared.sourceFingerprint(), metadata);
                return TextureContextTracker.markTextureLoadedInCurrentContext(texture, effectivePath);
            }

            final SsobcContainer readyCompressed = prepared.consumeReadyCompressed();
            if (readyCompressed != null) {
                TexturePreparationTelemetry.recordConsumedReadyHit(readyCompressed.raw().length);
                final com.fs.graphics.TextureObject texture = new com.fs.graphics.TextureObject(TARGET_2D, -1, effectivePath);
                applyMetadata(texture, metadata);
                final TextureCompressionSupport.Format usedFormat = TextureUploader.uploadPreloadedCompressed(
                        texture, TARGET_2D, effectivePath, metadata.imageWidth, metadata.imageHeight, readyCompressed);
                if (trackResidency) {
                    TextureResidency.trackResident(
                            texture, effectivePath, prepared.sourceHash(), metadata, now, true, usedFormat);
                }
                cacheTexture(loader, textureCache, requestedPath, effectivePath, texture);
                return TextureContextTracker.markTextureLoadedInCurrentContext(texture, effectivePath);
            }

            final boolean eligibleForCompression = shouldUseCompressedUploadPath(effectivePath, metadata);
            final TexturePixelConversionResult readyPixels = prepared.consumeReadyPixels();
            if (readyPixels == null) {
                if (eligibleForCompression) {
                    TexturePreparationTelemetry.recordConsumedReDecodeCompressed(effectivePath, metadata.estimatedGpuBytes);
                    return loadDecodedAndUpload(loader, textureCache, requestedPath, effectivePath, trackResidency, false, null);
                }
                TexturePreparationTelemetry.recordConsumedReDecodeEager(effectivePath, metadata.estimatedGpuBytes);
                return TextureContextTracker.markTextureLoadedInCurrentContext(
                        eagerLoad(loader, textureCache, effectivePath, requestedPath), effectivePath);
            }
            final long readyBytes = readyPixels.buffer() != null ? readyPixels.buffer().capacity() : 0L;
            TexturePreparationTelemetry.recordConsumedReadyHit(readyBytes);

            final String sourceHash = resolvePreparedSourceHash(
                    effectivePath, requestedPath, prepared, eligibleForCompression);
            final com.fs.graphics.TextureObject texture = new com.fs.graphics.TextureObject(TARGET_2D, -1, effectivePath);
            applyMetadata(texture, metadata);
            final DecodedTextureData pixels = new DecodedTextureData(
                    metadata.imageWidth, metadata.imageHeight, metadata.hasAlpha, readyPixels);
            final TextureCompressionSupport.Format usedFormat = TextureUploader.uploadConverted(
                    texture, TARGET_2D, effectivePath, sourceHash, pixels);
            if (trackResidency) {
                TextureResidency.trackResident(texture, effectivePath, sourceHash, metadata, now, true, usedFormat);
            }
            cacheTexture(loader, textureCache, requestedPath, effectivePath, texture);
            return TextureContextTracker.markTextureLoadedInCurrentContext(texture, effectivePath);
        } finally {
            prepared.releasePixelReservation();
        }
    }

    private static @Nullable String resolvePreparedSourceHash(final String effectivePath,
                                                              final String requestedPath,
                                                              final TexturePreparationRegistry.Prepared prepared,
                                                              final boolean eligibleForCompression)
            throws IOException {
        if (!eligibleForCompression) {
            return null;
        }
        final String existingHash = prepared.sourceHash();
        if (existingHash != null && !existingHash.isBlank()) {
            return existingHash;
        }
        final CompressedTextureCache.Key indexedKey = CompressedTextureCache.probeKeyByResourcePath(effectivePath, prepared.sourceFingerprint());
        if (indexedKey != null) {
            return indexedKey.sourceHash();
        }
        return Digests.sha256Hex(readSourceBytes(effectivePath, requestedPath));
    }

    private static com.fs.graphics.@Nullable TextureObject getCachedTexture(
                                                                            final TextureLoader loader,
                                                                            final HashMap<String, com.fs.graphics.TextureObject> textureCache,
                                                                            final String path) {
        synchronized (loader) {
            return textureCache.get(path);
        }
    }

    private static void cacheTexture(final TextureLoader loader,
                                     final HashMap<String, com.fs.graphics.TextureObject> textureCache,
                                     final String requestedPath,
                                     final @Nullable String normalizedPath,
                                     final com.fs.graphics.TextureObject texture) {
        synchronized (loader) {
            cacheTextureLocked(textureCache, requestedPath, normalizedPath, texture);
        }
    }

    private static void cacheTextureLocked(final HashMap<String, com.fs.graphics.TextureObject> textureCache,
                                           final String requestedPath,
                                           final @Nullable String normalizedPath,
                                           final com.fs.graphics.TextureObject texture) {
        textureCache.put(requestedPath, texture);
        if (normalizedPath != null && !normalizedPath.isEmpty() && !normalizedPath.equals(requestedPath)) {
            textureCache.put(normalizedPath, texture);
        }
    }

    private static @Nullable InputStream openStream(final String originalPath,
                                                    final String normalizedPath)
            throws IOException {
        // 合并视图保持模组目录 > CWD > res 的原版覆盖优先级。
        File managedFile = resolveManagedFile(originalPath);
        if (managedFile == null && !normalizedPath.equals(originalPath)) {
            managedFile = resolveManagedFile(normalizedPath);
        }
        if (managedFile != null) {
            return new FileInputStream(managedFile);
        }

        InputStream input = openManagedStream(originalPath);
        if (input == null && !normalizedPath.equals(originalPath)) {
            input = openManagedStream(normalizedPath);
        }
        if (input != null) {
            return input;
        }

        final File originalFile = new File(originalPath);
        if (originalFile.isFile()) {
            return new FileInputStream(originalFile);
        }

        if (!normalizedPath.equals(originalPath)) {
            final File normalizedFile = new File(normalizedPath);
            if (normalizedFile.isFile()) {
                return new FileInputStream(normalizedFile);
            }
        }

        final ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        input = contextLoader != null ? contextLoader.getResourceAsStream(originalPath) : null;
        if (input == null && contextLoader != null && !normalizedPath.equals(originalPath)) {
            input = contextLoader.getResourceAsStream(normalizedPath);
        }
        if (input == null) {
            input = TextureLoader.class.getClassLoader().getResourceAsStream(originalPath);
        }
        if (input == null && !normalizedPath.equals(originalPath)) {
            input = TextureLoader.class.getClassLoader().getResourceAsStream(normalizedPath);
        }
        return input;
    }

    private static @Nullable InputStream openManagedStream(final @Nullable String resourcePath) throws IOException {
        if (resourcePath == null || resourcePath.isBlank()) {
            return null;
        }
        try {
            return ResourceLoader.getInstance().openStream(resourcePath);
        } catch (final RuntimeException e) {
            // 原版以 RuntimeException 表示所有资源根均未命中，缺失时沿用既有查找链。
            LOGGER.debug("[SSOptimizer] 托管资源未命中: " + resourcePath + ": " + e.getMessage());
            return null;
        }
    }

    static void applyMetadata(final com.fs.graphics.TextureObject texture,
                              final LazyTextureMetadata metadata) {
        texture.setImageHeight(metadata.imageHeight);
        texture.setImageWidth(metadata.imageWidth);
        texture.setTextureWidth(metadata.textureWidth);
        texture.setTextureHeight(metadata.textureHeight);
        if (metadata.colorsResolved) {
            texture.setAverageColor(metadata.averageColor);
            texture.setUpperHalfColor(metadata.upperHalfColor);
            texture.setLowerHalfColor(metadata.lowerHalfColor);
        }
    }

    static String normalizeResourcePath(final @Nullable String resourcePath) {
        if (resourcePath == null) {
            return "";
        }
        return ResourcePaths.normalize(resourcePath);
    }

    static @Nullable File resolveManagedFile(final @Nullable String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) {
            return null;
        }
        final ResourceLoaderSnapshot snapshot = currentResourceSnapshot();
        if (snapshot != null) {
            for (int i = 0; i < snapshot.specCount(); i++) {
                final File resolved = resolveManagedFileFromSpec(snapshot.specAt(i), resourcePath);
                if (resolved != null) {
                    return resolved;
                }
            }
            return null;
        }
        for (final ResourceLoader.ResourceSpec spec : copySpecsFallback()) {
            final File resolved = resolveManagedFileFromSpec(spec, resourcePath);
            if (resolved != null) {
                return resolved;
            }
        }
        return null;
    }

    private static @Nullable File resolveManagedFileFromSpec(final ResourceLoader.@Nullable ResourceSpec spec,
                                                             final String resourcePath) {
        if (spec == null || spec.type == null) {
            return null;
        }
        return switch (spec.type) {
            case DIRECTORY -> spec.path == null ? null : ResourceIndex.fileInDirectory(spec.path, resourcePath);
            case ABSOLUTE_AND_CWD -> existingFile(new File(resourcePath));
            default -> null;
        };
    }

    public static @Nullable TextureSourceFingerprint probeManagedFingerprint(
                                                                             final @Nullable String originalPath,
                                                                             final @Nullable String normalizedPath) {
        final TextureSourceFingerprint direct = probeManagedFingerprintSingle(originalPath);
        if (direct != null) {
            return direct;
        }
        if (normalizedPath != null && !normalizedPath.equals(originalPath)) {
            return probeManagedFingerprintSingle(normalizedPath);
        }
        return null;
    }

    private static @Nullable TextureSourceFingerprint probeManagedFingerprintSingle(final @Nullable String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) {
            return null;
        }
        final ResourceLoaderSnapshot snapshot = currentResourceSnapshot();
        if (snapshot != null) {
            final ResourceIndex.FileMetadata meta = snapshot.routeTable().findFirstFileMetadata(resourcePath);
            if (meta != null) {
                return new TextureSourceFingerprint(
                        meta.normalizedAbsolutePath(),
                        meta.lastModifiedMillis(),
                        meta.sizeBytes()
                );
            }
            for (int i = 0; i < snapshot.specCount(); i++) {
                final TextureSourceFingerprint fingerprint = probeFingerprintFromSpec(snapshot.specAt(i), resourcePath);
                if (fingerprint != null) {
                    return fingerprint;
                }
            }
            return null;
        }
        for (final ResourceLoader.ResourceSpec spec : copySpecsFallback()) {
            final TextureSourceFingerprint fingerprint = probeFingerprintFromSpec(spec, resourcePath);
            if (fingerprint != null) {
                return fingerprint;
            }
        }
        return null;
    }

    private static @Nullable TextureSourceFingerprint probeFingerprintFromSpec(final ResourceLoader.@Nullable ResourceSpec spec,
                                                                               final String resourcePath) {
        if (spec == null || spec.type == null) {
            return null;
        }
        return switch (spec.type) {
            case DIRECTORY -> {
                if (spec.path == null) {
                    yield null;
                }
                final ResourceIndex.FileMetadata meta = ResourceIndex.statDirectory(spec.path, resourcePath);
                yield meta == null
                        ? null
                        : new TextureSourceFingerprint(
                                meta.normalizedAbsolutePath(),
                                meta.lastModifiedMillis(),
                                meta.sizeBytes()
                        );
            }
            case ABSOLUTE_AND_CWD -> TextureSourceFingerprint.probe(resourcePath);
            default -> null;
        };
    }

    private static @Nullable File existingFile(final File file) {
        return file.exists() ? file : null;
    }

    private static @Nullable ResourceLoaderSnapshot currentResourceSnapshot() {
        final ResourceLoader loader = ResourceLoader.getInstance();
        if (loader instanceof ResourceLoaderSnapshot.Access access) {
            return access.ssoptimizer$currentSnapshot();
        }
        return null;
    }

    private static ResourceLoader.ResourceSpec[] copySpecsFallback() {
        final ResourceLoader loader = ResourceLoader.getInstance();
        synchronized (loader) {
            return loader.getResourceSpecs().toArray(new ResourceLoader.ResourceSpec[0]);
        }
    }

    public static LazyTextureMetadata metadataFrom(final String resourcePath,
                                                   final int imageWidth,
                                                   final int imageHeight,
                                                   final boolean hasAlpha,
                                                   final TexturePixelConversionResult result) {
        return new LazyTextureMetadata(
                imageWidth,
                imageHeight,
                hasAlpha,
                result.alphaKind(),
                result.textureWidth(),
                result.textureHeight(),
                result.averageColor(),
                result.upperHalfColor(),
                result.lowerHalfColor(),
                TextureUploader.estimateTextureGpuBytes(resourcePath,
                        imageWidth,
                        imageHeight,
                        result.textureWidth(),
                        result.textureHeight(),
                        TextureCompressionSupport.Format.NONE)
        );
    }

    public record HeaderProbeResult(
            int sourceByteLength,
            LazyTextureMetadata metadata
    ) {
    }

    public record SingleReadImageSource(
            int sourceByteLength,
            @Nullable LazyTextureMetadata headerMetadata,
            boolean skippedFullRead,
            byte @Nullable [] sourceBytes
    ) {
    }

    record ResolvedDeferredTexture(
            DecodedTextureData data,
            String sourceHash
    ) {
    }

    public static final class LazyTextureMetadata {

        public final int       imageWidth;
        public final int       imageHeight;
        public final boolean   hasAlpha;
        public final AlphaKind alphaKind;
        public final int       textureWidth;
        public final int       textureHeight;

        public final @Nullable Color averageColor;
        public final @Nullable Color upperHalfColor;
        public final @Nullable Color lowerHalfColor;

        public final long    estimatedGpuBytes;
        public final boolean colorsResolved;

        public LazyTextureMetadata(final int imageWidth,
                                   final int imageHeight,
                                   final boolean hasAlpha,
                                   final AlphaKind alphaKind,
                                   final int textureWidth,
                                   final int textureHeight,
                                   final @Nullable Color averageColor,
                                   final @Nullable Color upperHalfColor,
                                   final @Nullable Color lowerHalfColor,
                                   final long estimatedGpuBytes) {
            this(imageWidth, imageHeight, hasAlpha, alphaKind, textureWidth, textureHeight,
                    averageColor, upperHalfColor, lowerHalfColor, estimatedGpuBytes, true);
        }

        public LazyTextureMetadata(final int imageWidth,
                                   final int imageHeight,
                                   final boolean hasAlpha,
                                   final AlphaKind alphaKind,
                                   final int textureWidth,
                                   final int textureHeight,
                                   final @Nullable Color averageColor,
                                   final @Nullable Color upperHalfColor,
                                   final @Nullable Color lowerHalfColor,
                                   final long estimatedGpuBytes,
                                   final boolean colorsResolved) {
            this.imageWidth = imageWidth;
            this.imageHeight = imageHeight;
            this.hasAlpha = hasAlpha;
            this.alphaKind = alphaKind;
            this.textureWidth = textureWidth;
            this.textureHeight = textureHeight;
            this.averageColor = averageColor;
            this.upperHalfColor = upperHalfColor;
            this.lowerHalfColor = lowerHalfColor;
            this.estimatedGpuBytes = estimatedGpuBytes;
            this.colorsResolved = colorsResolved;
        }

        public static LazyTextureMetadata headerOnly(final int imageWidth,
                                                     final int imageHeight,
                                                     final boolean hasAlpha,
                                                     final int textureWidth,
                                                     final int textureHeight,
                                                     final long estimatedGpuBytes) {
            return new LazyTextureMetadata(
                    imageWidth,
                    imageHeight,
                    hasAlpha,
                    hasAlpha ? AlphaKind.FULL : AlphaKind.OPAQUE,
                    textureWidth,
                    textureHeight,
                    null,
                    null,
                    null,
                    estimatedGpuBytes,
                    false
            );
        }

    }

    private static @Nullable FontResourceOverride fontResourceOverride() {
        return ServiceRegistry.getOrNull(FontResourceOverride.class);
    }

}
