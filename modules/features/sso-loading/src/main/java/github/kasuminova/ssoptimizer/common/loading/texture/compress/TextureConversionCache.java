package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import com.github.luben.zstd.ZstdInputStream;
import com.github.luben.zstd.ZstdOutputStream;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TexturePixelConversionResult;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TrackedResourceImage;
import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;
import org.apache.log4j.Logger;
import org.lwjgl.BufferUtils;

import java.awt.Color;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 缓存以源内容哈希校验；路径元数据查询直接读取单文件二进制索引，无需解压 .ssotex.zst。
 * 启动加载完成后释放启动期内存缓存与路径索引并阻止后续回填，将运行期堆占用压至极低。
 */
public final class TextureConversionCache {
    public static final String DIRECTORY_PROPERTY = "ssoptimizer.texturecache.dir";

    private static final Logger LOGGER = Logger.getLogger(TextureConversionCache.class);
    private static final String MAGIC = "SSOTEX";
    private static final int VERSION = 4;
    private static final String FILE_EXTENSION = ".ssotex.zst";
    private static final long MEMORY_MAX_BYTES = 128L << 20;
    private static final int STRIPE_LOCK_COUNT = 128;

    private static final Object[] STRIPE_LOCKS = createStripeLocks();
    private static final Object MEMORY_CACHE_LOCK = new Object();
    private static final Object INDEX_STATE_LOCK = new Object();
    private static final LinkedHashMap<String, byte[]> MEMORY_CACHE = new LinkedHashMap<>(16, 0.75f, true);
    private static final Map<String, CachedTextureMetadata> METADATA_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, IndexEntry> RESOURCE_INDEX_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, String> ROOT_PREFIX_POOL = new ConcurrentHashMap<>();
    private static final Set<String> AVAILABLE_DISK_PAYLOADS = ConcurrentHashMap.newKeySet();
    private static final Set<String> LOGGED_CACHE_WARNING_KEYS = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean WARMUP_STARTED = new AtomicBoolean(false);
    private static final AtomicBoolean INDEX_DIRTY = new AtomicBoolean(false);

    private static volatile CompletableFuture<Void> warmupFuture;
    private static volatile Path loadedIndexDirectory;
    private static volatile Path scannedPayloadDirectory;
    private static volatile boolean indexLoaded;
    private static volatile boolean diskPayloadsScanned;
    private static volatile boolean memoryCacheReleased;
    private static volatile boolean indexReleased;
    private static long memoryCacheBytes;

    private TextureConversionCache() {
    }

    private static Object[] createStripeLocks() {
        final Object[] locks = new Object[STRIPE_LOCK_COUNT];
        for (int i = 0; i < locks.length; i++) {
            locks[i] = new Object();
        }
        return locks;
    }

    public static boolean isEnabled() {
        return SsoConfig.getBoolean(SsoConfigSchema.LOADING_TEX_CONVERSION_CACHE);
    }

    public static CachedTextureData load(final String sourceHash) {
        final byte[] compressedBytes = loadCompressedBytes(sourceHash);
        if (compressedBytes == null) {
            return null;
        }

        synchronized (lockFor(sourceHash)) {
            try {
                return decodeCompressed(sourceHash, compressedBytes);
            } catch (IOException | RuntimeException e) {
                final Path cacheFile = cacheFile(sourceHash);
                logCacheWarning("Discarding corrupt texture cache entry", cacheFile.toString(), e);
                deleteWithWarning(cacheFile);
                AVAILABLE_DISK_PAYLOADS.remove(sourceHash);
                forgetCompressed(sourceHash);
                METADATA_CACHE.remove(sourceHash);
                return null;
            }
        }
    }

    /** 后台预加载线程提前将启动期立即上传纹理的压缩缓存读入启动期内存缓存，避免主线程同步串行打开碎文件。 */
    public static void prefetchCompressedBytes(final String sourceHash) {
        if (memoryCacheReleased || !isEnabled() || sourceHash == null || sourceHash.isEmpty()) {
            return;
        }
        loadCompressedBytes(sourceHash);
    }

    public static CachedTextureMetadata loadMetadata(final String sourceHash) {
        if (!isEnabled()) {
            return null;
        }

        if (!indexReleased) {
            final CachedTextureMetadata cached = METADATA_CACHE.get(sourceHash);
            if (cached != null) {
                return cached;
            }
        }

        final byte[] compressedBytes = loadCompressedBytes(sourceHash);
        if (compressedBytes == null) {
            return null;
        }

        synchronized (lockFor(sourceHash)) {
            try {
                final CachedTextureMetadata metadata = decodeHeader(sourceHash, compressedBytes);
                if (!indexReleased) {
                    METADATA_CACHE.put(sourceHash, metadata);
                }
                return metadata;
            } catch (IOException | RuntimeException e) {
                final Path cacheFile = cacheFile(sourceHash);
                logCacheWarning("Discarding corrupt texture cache metadata", cacheFile.toString(), e);
                deleteWithWarning(cacheFile);
                AVAILABLE_DISK_PAYLOADS.remove(sourceHash);
                forgetCompressed(sourceHash);
                METADATA_CACHE.remove(sourceHash);
                return null;
            }
        }
    }

    private static byte[] loadCompressedBytes(final String sourceHash) {
        if (!isEnabled()) {
            return null;
        }

        final byte[] inMemory = lookupCompressed(sourceHash);
        if (inMemory != null) {
            return inMemory;
        }

        final Path currentDir = cacheDirectory();
        if (diskPayloadsScanned && currentDir.equals(scannedPayloadDirectory)
                && !AVAILABLE_DISK_PAYLOADS.contains(sourceHash)) {
            return null;
        }

        final Path cacheFile = cacheFile(currentDir, sourceHash);
        synchronized (lockFor(sourceHash)) {
            final byte[] cachedInMemory = lookupCompressed(sourceHash);
            if (cachedInMemory != null) {
                return cachedInMemory;
            }

            try {
                final byte[] compressedBytes = Files.readAllBytes(cacheFile);
                if (diskPayloadsScanned && currentDir.equals(scannedPayloadDirectory)) {
                    AVAILABLE_DISK_PAYLOADS.add(sourceHash);
                }
                rememberCompressed(sourceHash, compressedBytes);
                return compressedBytes;
            } catch (NoSuchFileException e) {
                if (AVAILABLE_DISK_PAYLOADS.remove(sourceHash)) {
                    LOGGER.debug("[SSOptimizer] Texture cache entry missing on disk: " + cacheFile);
                }
                return null;
            } catch (IOException | RuntimeException e) {
                logCacheWarning("Discarding unreadable texture cache entry", cacheFile.toString(), e);
                deleteWithWarning(cacheFile);
                AVAILABLE_DISK_PAYLOADS.remove(sourceHash);
                forgetCompressed(sourceHash);
                METADATA_CACHE.remove(sourceHash);
                return null;
            }
        }
    }

    public static ResourceMetadataHit probeMetadataByResourcePath(final String resourcePath,
                                                                  final TextureSourceFingerprint sourceFingerprint) {
        if (!isEnabled() || indexReleased || resourcePath == null || resourcePath.isBlank() || sourceFingerprint == null) {
            return null;
        }

        ensureIndexLoaded();
        if (indexReleased) {
            return null;
        }

        final String normalizedPath = normalizeResourcePath(resourcePath);
        final IndexEntry indexEntry = RESOURCE_INDEX_CACHE.get(normalizedPath);
        if (indexEntry == null || !indexEntry.matches(sourceFingerprint)) {
            return null;
        }

        if (!hasAvailableCachePayload(indexEntry.sourceHash())) {
            if (RESOURCE_INDEX_CACHE.remove(normalizedPath, indexEntry)) {
                INDEX_DIRTY.set(true);
            }
            return null;
        }

        return new ResourceMetadataHit(indexEntry.sourceHash(), sourceFingerprint.byteLength(), indexEntry.metadata());
    }

    public static TextureSourceFingerprint probeFingerprint(final String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) {
            return null;
        }

        for (final String candidate : candidatePaths(resourcePath)) {
            try {
                final Path path = Path.of(candidate).toAbsolutePath().normalize();
                final BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
                if (!attrs.isRegularFile()) {
                    continue;
                }
                return new TextureSourceFingerprint(
                        path.toString(),
                        attrs.lastModifiedTime().toMillis(),
                        attrs.size()
                );
            } catch (NoSuchFileException e) {
                LOGGER.trace("[SSOptimizer] Texture source candidate missing: " + candidate);
            } catch (IOException | RuntimeException e) {
                logCacheWarning("Failed to probe texture source fingerprint", candidate, e);
            }
        }

        return null;
    }

    public static void store(final TrackedResourceImage image,
                             final TexturePixelConversionResult result) {
        if (!isEnabled()) {
            return;
        }

        final int imageWidth = image.getWidth();
        final int imageHeight = image.getHeight();
        final boolean hasAlpha = image.getColorModel().hasAlpha();
        final long expectedBytes = expectedBufferLength(result.textureWidth(), result.textureHeight(), hasAlpha);
        final int actualBytes = result.buffer().capacity();
        if (imageWidth <= 0 || imageHeight <= 0 || expectedBytes <= 0L || (long) actualBytes != expectedBytes) {
            LOGGER.error("[SSOptimizer] Refusing to store inconsistent texture cache entry for " + image.resourcePath()
                    + " (image=" + imageWidth + 'x' + imageHeight
                    + ", texture=" + result.textureWidth() + 'x' + result.textureHeight()
                    + ", hasAlpha=" + hasAlpha
                    + ", expectedBytes=" + expectedBytes
                    + ", actualBytes=" + actualBytes + ')');
            return;
        }

        final String sourceHash = image.sourceHash();
        final Path currentDir = cacheDirectory();
        final Path cacheFile = cacheFile(currentDir, sourceHash);
        final CachedTextureMetadata metadata = CachedTextureMetadata.of(
                imageWidth,
                imageHeight,
                hasAlpha,
                result);

        synchronized (lockFor(sourceHash)) {
            final boolean alreadyOnDisk = diskPayloadsScanned && currentDir.equals(scannedPayloadDirectory)
                    ? AVAILABLE_DISK_PAYLOADS.contains(sourceHash)
                    : Files.isRegularFile(cacheFile);
            if (!alreadyOnDisk) {
                try {
                    final byte[] compressedBytes = encodeCompressed(image, imageWidth, imageHeight, hasAlpha, result);
                    AtomicFileWriter.write(cacheFile, compressedBytes, true);
                    if (!indexReleased && (scannedPayloadDirectory == null || currentDir.equals(scannedPayloadDirectory))) {
                        AVAILABLE_DISK_PAYLOADS.add(sourceHash);
                    }
                    rememberCompressed(sourceHash, compressedBytes);
                } catch (IOException | RuntimeException e) {
                    LOGGER.error("[SSOptimizer] Failed to write texture cache entry for " + image.resourcePath(), e);
                    deleteWithWarning(cacheFile);
                    AVAILABLE_DISK_PAYLOADS.remove(sourceHash);
                    forgetCompressed(sourceHash);
                    return;
                }
            }

            if (!indexReleased) {
                METADATA_CACHE.put(sourceHash, metadata);
            }
        }

        recordResourceIndex(image.resourcePath(), image.sourceFingerprint(), sourceHash, metadata);
    }

    public static void recordResourceIndex(final String resourcePath,
                                           final TextureSourceFingerprint sourceFingerprint,
                                           final String sourceHash,
                                           final CachedTextureMetadata metadata) {
        if (!isEnabled()
                || indexReleased
                || resourcePath == null
                || resourcePath.isBlank()
                || sourceFingerprint == null
                || sourceHash == null
                || sourceHash.isBlank()
                || metadata == null) {
            return;
        }

        ensureIndexLoaded();
        if (indexReleased) {
            return;
        }

        final String normalizedPath = normalizeResourcePath(resourcePath);
        if (normalizedPath.isEmpty()) {
            return;
        }

        final IndexEntry entry = IndexEntry.create(
                normalizedPath,
                sourceFingerprint.resolvedSourcePath(),
                sourceFingerprint.lastModifiedMillis(),
                sourceFingerprint.sizeBytes(),
                sourceHash,
                metadata,
                TextureConversionCache::internRootPrefix
        );
        synchronized (INDEX_STATE_LOCK) {
            if (indexReleased) {
                return;
            }
            final IndexEntry previous = RESOURCE_INDEX_CACHE.put(normalizedPath, entry);
            if (!entry.equals(previous)) {
                INDEX_DIRTY.set(true);
            }
        }
    }

    public static void flushMetadataIndex() {
        if (!isEnabled() || indexReleased || !INDEX_DIRTY.get()) {
            return;
        }

        synchronized (INDEX_STATE_LOCK) {
            if (indexReleased || !INDEX_DIRTY.compareAndSet(true, false)) {
                return;
            }

            final Path indexFile = metadataIndexFile();
            final List<IndexEntry> snapshot = new ArrayList<>(RESOURCE_INDEX_CACHE.values());
            try {
                final byte[] encoded = TextureMetadataIndexCodec.encode(snapshot);
                AtomicFileWriter.write(indexFile, encoded, true);
                LOGGER.debug("[SSOptimizer] Saved texture metadata index: "
                        + snapshot.size() + " entry(ies), " + (encoded.length >> 10) + " KiB");
            } catch (IOException | RuntimeException e) {
                INDEX_DIRTY.set(true);
                LOGGER.warn("[SSOptimizer] Failed to write texture metadata index at " + indexFile, e);
            }
        }
    }

    /**
     * 启动加载完成时调用：先原子写回新增或更新的元数据索引，再释放启动期字节缓存与内存索引，并阻止后续回填。
     */
    public static void onLoadingFinished() {
        final long releasedMemoryBytes;
        final int releasedIndexEntries;
        final int releasedMetadataEntries;

        synchronized (INDEX_STATE_LOCK) {
            if (isEnabled() && !indexReleased && INDEX_DIRTY.get()) {
                flushMetadataIndex();
            }

            memoryCacheReleased = true;
            indexReleased = true;

            synchronized (MEMORY_CACHE_LOCK) {
                releasedMemoryBytes = memoryCacheBytes;
                MEMORY_CACHE.clear();
                memoryCacheBytes = 0L;
            }

            releasedIndexEntries = RESOURCE_INDEX_CACHE.size();
            releasedMetadataEntries = METADATA_CACHE.size();
            diskPayloadsScanned = false;
            scannedPayloadDirectory = null;
            RESOURCE_INDEX_CACHE.clear();
            METADATA_CACHE.clear();
            ROOT_PREFIX_POOL.clear();
            AVAILABLE_DISK_PAYLOADS.clear();
            LOGGED_CACHE_WARNING_KEYS.clear();
            INDEX_DIRTY.set(false);
        }

        if (releasedMemoryBytes > 0L || releasedIndexEntries > 0 || releasedMetadataEntries > 0) {
            LOGGER.debug("[SSOptimizer] Released TextureConversionCache startup memory: "
                    + (releasedMemoryBytes >> 10) + " KiB compressed cache, "
                    + releasedIndexEntries + " index entry(ies), "
                    + releasedMetadataEntries + " metadata entry(ies)");
        }
    }

    public static void clearMemoryCache() {
        synchronized (INDEX_STATE_LOCK) {
            synchronized (MEMORY_CACHE_LOCK) {
                MEMORY_CACHE.clear();
                memoryCacheBytes = 0L;
            }
            diskPayloadsScanned = false;
            scannedPayloadDirectory = null;
            indexLoaded = false;
            loadedIndexDirectory = null;
            METADATA_CACHE.clear();
            RESOURCE_INDEX_CACHE.clear();
            ROOT_PREFIX_POOL.clear();
            AVAILABLE_DISK_PAYLOADS.clear();
            LOGGED_CACHE_WARNING_KEYS.clear();
            INDEX_DIRTY.set(false);
            memoryCacheReleased = false;
            indexReleased = false;
            WARMUP_STARTED.set(false);
            warmupFuture = null;
        }
    }

    public static void warmupMemoryCache() {
        if (!isEnabled() || indexReleased || !WARMUP_STARTED.compareAndSet(false, true)) {
            return;
        }

        warmupFuture = CompletableFuture.runAsync(TextureConversionCache::doWarmup);
    }

    public static boolean awaitWarmup(final long timeoutMillis) {
        final CompletableFuture<Void> future = warmupFuture;
        if (future == null) {
            return true;
        }
        try {
            future.get(timeoutMillis, TimeUnit.MILLISECONDS);
            return true;
        } catch (TimeoutException e) {
            LOGGER.warn("[SSOptimizer] Texture cache warmup timed out after " + timeoutMillis + " ms", e);
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.warn("[SSOptimizer] Texture cache warmup was interrupted", e);
            return false;
        } catch (ExecutionException e) {
            final Throwable cause = e.getCause() != null ? e.getCause() : e;
            LOGGER.warn("[SSOptimizer] Texture cache warmup failed", cause);
            return false;
        }
    }

    static void resetWarmupForTests() {
        WARMUP_STARTED.set(false);
        warmupFuture = null;
    }

    static Path metadataIndexFileForTests() {
        return metadataIndexFile();
    }

    static long memoryCacheBytesForTests() {
        synchronized (MEMORY_CACHE_LOCK) {
            return memoryCacheBytes;
        }
    }

    static int memoryCacheSizeForTests() {
        synchronized (MEMORY_CACHE_LOCK) {
            return MEMORY_CACHE.size();
        }
    }

    static int metadataCacheSizeForTests() {
        return METADATA_CACHE.size();
    }

    static int resourceIndexSizeForTests() {
        return RESOURCE_INDEX_CACHE.size();
    }

    static boolean isMemoryCacheReleasedForTests() {
        return memoryCacheReleased;
    }

    static boolean isIndexReleasedForTests() {
        return indexReleased;
    }

    private static void doWarmup() {
        if (indexReleased) {
            return;
        }
        final long startNanos = System.nanoTime();
        ensureIndexLoaded();
        final long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        LOGGER.debug("[SSOptimizer] Texture metadata index warmup complete: "
                + RESOURCE_INDEX_CACHE.size() + " entry(ies), " + elapsedMs + " ms");
    }

    private static void ensureIndexLoaded() {
        final Path currentDir = cacheDirectory();
        if (indexLoaded && currentDir.equals(loadedIndexDirectory)) {
            return;
        }

        synchronized (INDEX_STATE_LOCK) {
            if (indexReleased) {
                return;
            }
            if (indexLoaded && currentDir.equals(loadedIndexDirectory)) {
                return;
            }

            if (loadedIndexDirectory != null && !currentDir.equals(loadedIndexDirectory)) {
                diskPayloadsScanned = false;
                scannedPayloadDirectory = null;
                RESOURCE_INDEX_CACHE.clear();
                METADATA_CACHE.clear();
                ROOT_PREFIX_POOL.clear();
                AVAILABLE_DISK_PAYLOADS.clear();
                INDEX_DIRTY.set(false);
            }

            final Path indexFile = currentDir.resolve(TextureMetadataIndexCodec.FILE_NAME);
            if (Files.isRegularFile(indexFile)) {
                try {
                    final byte[] raw = Files.readAllBytes(indexFile);
                    final List<IndexEntry> loaded = TextureMetadataIndexCodec.decode(raw);
                    for (final IndexEntry entry : loaded) {
                        final IndexEntry interned = entry.withInternedRoot(TextureConversionCache::internRootPrefix);
                        RESOURCE_INDEX_CACHE.putIfAbsent(interned.normalizedResourcePath(), interned);
                    }
                } catch (IOException | RuntimeException e) {
                    logCacheWarning("Discarding corrupt texture metadata index", indexFile.toString(), e);
                    deleteWithWarning(indexFile);
                }
            }

            scanDiskPayloads(currentDir);
            loadedIndexDirectory = currentDir;
            indexLoaded = true;
        }
    }

    private static void scanDiskPayloads(final Path currentDir) {
        if (scannedPayloadDirectory != null && !currentDir.equals(scannedPayloadDirectory)) {
            AVAILABLE_DISK_PAYLOADS.clear();
        }
        final List<String> discovered = new ArrayList<>();
        if (Files.isDirectory(currentDir)) {
            try (DirectoryStream<Path> buckets = Files.newDirectoryStream(currentDir)) {
                for (final Path bucket : buckets) {
                    final Path bucketNamePath = bucket.getFileName();
                    if (bucketNamePath == null || bucketNamePath.toString().length() != 2 || !Files.isDirectory(bucket)) {
                        continue;
                    }
                    try (DirectoryStream<Path> entries = Files.newDirectoryStream(bucket)) {
                        for (final Path entry : entries) {
                            final Path fileNamePath = entry.getFileName();
                            if (fileNamePath == null) {
                                continue;
                            }
                            final String fileName = fileNamePath.toString();
                            if (fileName.endsWith(FILE_EXTENSION) && fileName.length() > FILE_EXTENSION.length()) {
                                discovered.add(fileName.substring(0, fileName.length() - FILE_EXTENSION.length()));
                            }
                        }
                    } catch (IOException e) {
                        logCacheWarning("Failed to scan texture cache bucket", bucket.toString(), e);
                    }
                }
            } catch (IOException e) {
                logCacheWarning("Failed to scan texture cache directory", currentDir.toString(), e);
            }
        }
        AVAILABLE_DISK_PAYLOADS.addAll(discovered);
        scannedPayloadDirectory = currentDir;
        diskPayloadsScanned = true;
    }

    private static boolean hasAvailableCachePayload(final String sourceHash) {
        if (lookupCompressed(sourceHash) != null) {
            return true;
        }
        final Path currentDir = cacheDirectory();
        if (diskPayloadsScanned && currentDir.equals(scannedPayloadDirectory)) {
            return AVAILABLE_DISK_PAYLOADS.contains(sourceHash);
        }
        return Files.isRegularFile(cacheFile(currentDir, sourceHash));
    }

    private static String internRootPrefix(final String rootPrefix) {
        if (rootPrefix == null) {
            return null;
        }
        return ROOT_PREFIX_POOL.computeIfAbsent(rootPrefix, key -> key);
    }

    private static Object lockFor(final String sourceHash) {
        final int hash = sourceHash == null ? 0 : sourceHash.hashCode();
        return STRIPE_LOCKS[hash & (STRIPE_LOCK_COUNT - 1)];
    }

    private static Path cacheFile(final String sourceHash) {
        return cacheFile(cacheDirectory(), sourceHash);
    }

    private static Path cacheFile(final Path baseDir, final String sourceHash) {
        final String prefix = sourceHash.substring(0, 2);
        return baseDir.resolve(prefix).resolve(sourceHash + FILE_EXTENSION);
    }

    private static Path metadataIndexFile() {
        return cacheDirectory().resolve(TextureMetadataIndexCodec.FILE_NAME);
    }

    private static Path cacheDirectory() {
        final String override = System.getProperty(DIRECTORY_PROPERTY);
        if (override != null && !override.isBlank()) {
            return Path.of(override).toAbsolutePath();
        }

        final Path modsDir = Path.of(System.getProperty("com.fs.starfarer.settings.paths.mods", "./mods"));
        return modsDir.resolve("ssoptimizer")
                .resolve("cache")
                .resolve("textures")
                .resolve("zstd")
                .resolve("v4")
                .toAbsolutePath();
    }

    private static long maximumMemoryBytes() {
        return MEMORY_MAX_BYTES;
    }

    private static byte[] lookupCompressed(final String sourceHash) {
        if (memoryCacheReleased) {
            return null;
        }
        synchronized (MEMORY_CACHE_LOCK) {
            return MEMORY_CACHE.get(sourceHash);
        }
    }

    private static void rememberCompressed(final String sourceHash,
                                           final byte[] compressedBytes) {
        if (memoryCacheReleased) {
            return;
        }
        final long maxBytes = maximumMemoryBytes();
        if (maxBytes <= 0L || compressedBytes.length > maxBytes) {
            forgetCompressed(sourceHash);
            return;
        }

        synchronized (MEMORY_CACHE_LOCK) {
            if (memoryCacheReleased) {
                return;
            }
            final byte[] previous = MEMORY_CACHE.remove(sourceHash);
            if (previous != null) {
                memoryCacheBytes -= previous.length;
            }

            MEMORY_CACHE.put(sourceHash, compressedBytes);
            memoryCacheBytes += compressedBytes.length;

            while (memoryCacheBytes > maxBytes && !MEMORY_CACHE.isEmpty()) {
                final Map.Entry<String, byte[]> eldest = MEMORY_CACHE.entrySet().iterator().next();
                MEMORY_CACHE.remove(eldest.getKey());
                memoryCacheBytes -= eldest.getValue().length;
            }
        }
    }

    private static void forgetCompressed(final String sourceHash) {
        synchronized (MEMORY_CACHE_LOCK) {
            final byte[] removed = MEMORY_CACHE.remove(sourceHash);
            if (removed != null) {
                memoryCacheBytes -= removed.length;
            }
        }
    }

    private static byte[] encodeCompressed(final TrackedResourceImage image,
                                           final int imageWidth,
                                           final int imageHeight,
                                           final boolean hasAlpha,
                                           final TexturePixelConversionResult result) throws IOException {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             DataOutputStream output = new DataOutputStream(new BufferedOutputStream(new ZstdOutputStream(bytes)))) {
            final byte[] bufferBytes = copyBufferBytes(result.buffer());
            output.writeUTF(MAGIC);
            output.writeInt(VERSION);
            output.writeUTF(image.sourceHash());
            output.writeUTF(image.resourcePath());
            output.writeInt(imageWidth);
            output.writeInt(imageHeight);
            output.writeBoolean(hasAlpha);
            output.writeByte(result.alphaKind().ordinal());
            output.writeInt(result.textureWidth());
            output.writeInt(result.textureHeight());
            output.writeInt(result.averageColor().getRGB());
            output.writeInt(result.upperHalfColor().getRGB());
            output.writeInt(result.lowerHalfColor().getRGB());
            output.writeInt(bufferBytes.length);
            output.write(bufferBytes);
            output.flush();
            return bytes.toByteArray();
        }
    }

    private static CachedTextureMetadata decodeHeader(final String sourceHash,
                                                      final byte[] compressedBytes) throws IOException {
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(
                new ZstdInputStream(new ByteArrayInputStream(compressedBytes))))) {
            return readHeader(input, sourceHash);
        }
    }

    private static CachedTextureMetadata readHeader(final DataInputStream input,
                                                    final String sourceHash) throws IOException {
        final String magic = input.readUTF();
        final int version = input.readInt();
        final String storedHash = input.readUTF();
        input.readUTF();

        if (!MAGIC.equals(magic) || version != VERSION || !sourceHash.equals(storedHash)) {
            throw new IOException("Texture cache header mismatch");
        }

        final int imageWidth = input.readInt();
        final int imageHeight = input.readInt();
        final boolean hasAlpha = input.readBoolean();
        final AlphaKind alphaKind;
        try {
            alphaKind = AlphaKind.fromOrdinal(input.readByte());
        } catch (IllegalArgumentException e) {
            throw new IOException("Texture cache alpha kind is invalid", e);
        }
        final int textureWidth = input.readInt();
        final int textureHeight = input.readInt();
        final int averageColor = input.readInt();
        final int upperHalfColor = input.readInt();
        final int lowerHalfColor = input.readInt();
        final int bufferLength = input.readInt();
        final long expectedBufferLength = expectedBufferLength(textureWidth, textureHeight, hasAlpha);
        if (imageWidth <= 0
                || imageHeight <= 0
                || expectedBufferLength <= 0L
                || (long) bufferLength != expectedBufferLength) {
            throw new IOException("Texture cache dimensions/buffer length mismatch: image="
                    + imageWidth + 'x' + imageHeight
                    + ", texture=" + textureWidth + 'x' + textureHeight
                    + ", hasAlpha=" + hasAlpha
                    + ", expected=" + expectedBufferLength
                    + ", actual=" + bufferLength);
        }

        return new CachedTextureMetadata(
                imageWidth,
                imageHeight,
                hasAlpha,
                alphaKind,
                textureWidth,
                textureHeight,
                averageColor,
                upperHalfColor,
                lowerHalfColor,
                bufferLength
        );
    }

    static long expectedBufferLength(final int textureWidth,
                                     final int textureHeight,
                                     final boolean hasAlpha) {
        if (textureWidth <= 0 || textureHeight <= 0) {
            return -1L;
        }
        return (long) textureWidth * (long) textureHeight * (hasAlpha ? 4L : 3L);
    }

    private static CachedTextureData decodeCompressed(final String sourceHash,
                                                      final byte[] compressedBytes) throws IOException {
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(
                new ZstdInputStream(new ByteArrayInputStream(compressedBytes))))) {
            final CachedTextureMetadata metadata = readHeader(input, sourceHash);
            final int bufferLength = metadata.bufferLength();

            final byte[] bytes = input.readNBytes(bufferLength);
            if (bytes.length != bufferLength) {
                throw new IOException("Texture cache payload truncated");
            }

            final ByteBuffer buffer = BufferUtils.createByteBuffer(bufferLength);
            buffer.put(bytes);
            buffer.flip();
            return new CachedTextureData(
                    metadata.imageWidth(),
                    metadata.imageHeight(),
                    metadata.hasAlpha(),
                    new TexturePixelConversionResult(
                            buffer,
                            metadata.textureWidth(),
                            metadata.textureHeight(),
                            metadata.averageColor(),
                            metadata.upperHalfColor(),
                            metadata.lowerHalfColor(),
                            metadata.alphaKind()
                    )
            );
        }
    }

    private static byte[] copyBufferBytes(final ByteBuffer buffer) {
        final ByteBuffer duplicate = buffer.duplicate();
        duplicate.position(0);
        duplicate.limit(buffer.capacity());

        final byte[] bytes = new byte[duplicate.remaining()];
        duplicate.get(bytes);
        return bytes;
    }

    private static void deleteWithWarning(final Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[SSOptimizer] Failed to delete texture cache file at " + path + ": " + e.getMessage(), e);
        }
    }

    private static void logCacheWarning(final String action,
                                        final String path,
                                        final Exception error) {
        if (!LOGGED_CACHE_WARNING_KEYS.add(action + '|' + path)) {
            return;
        }
        LOGGER.warn("[SSOptimizer] " + action + " at " + path + ": " + error.getMessage(), error);
    }

    private static String normalizeResourcePath(final String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) {
            return "";
        }

        final String normalized = resourcePath.startsWith("/") ? resourcePath.substring(1) : resourcePath;
        return normalized.replace('\\', '/');
    }

    private static String[] candidatePaths(final String resourcePath) {
        final String normalized = normalizeResourcePath(resourcePath);
        if (normalized.equals(resourcePath)) {
            return new String[]{resourcePath};
        }
        return new String[]{resourcePath, normalized};
    }

    public static final class CachedTextureMetadata {
        private final int imageWidth;
        private final int imageHeight;
        private final int textureWidth;
        private final int textureHeight;
        private final int averageColorRgb;
        private final int upperHalfColorRgb;
        private final int lowerHalfColorRgb;
        private final int bufferLength;
        private final byte flags;

        public CachedTextureMetadata(final int imageWidth,
                                     final int imageHeight,
                                     final boolean hasAlpha,
                                     final AlphaKind alphaKind,
                                     final int textureWidth,
                                     final int textureHeight,
                                     final Color averageColor,
                                     final Color upperHalfColor,
                                     final Color lowerHalfColor,
                                     final int bufferLength) {
            this(
                    imageWidth,
                    imageHeight,
                    hasAlpha,
                    alphaKind,
                    textureWidth,
                    textureHeight,
                    averageColor.getRGB(),
                    upperHalfColor.getRGB(),
                    lowerHalfColor.getRGB(),
                    bufferLength
            );
        }

        public CachedTextureMetadata(final int imageWidth,
                                     final int imageHeight,
                                     final boolean hasAlpha,
                                     final AlphaKind alphaKind,
                                     final int textureWidth,
                                     final int textureHeight,
                                     final int averageColorRgb,
                                     final int upperHalfColorRgb,
                                     final int lowerHalfColorRgb,
                                     final int bufferLength) {
            this.imageWidth = imageWidth;
            this.imageHeight = imageHeight;
            this.textureWidth = textureWidth;
            this.textureHeight = textureHeight;
            this.averageColorRgb = averageColorRgb;
            this.upperHalfColorRgb = upperHalfColorRgb;
            this.lowerHalfColorRgb = lowerHalfColorRgb;
            this.bufferLength = bufferLength;
            this.flags = (byte) ((hasAlpha ? 1 : 0) | ((alphaKind.ordinal() & 0x07) << 1));
        }

        public static CachedTextureMetadata of(final int imageWidth,
                                               final int imageHeight,
                                               final boolean hasAlpha,
                                               final TexturePixelConversionResult result) {
            return new CachedTextureMetadata(
                    imageWidth,
                    imageHeight,
                    hasAlpha,
                    result.alphaKind(),
                    result.textureWidth(),
                    result.textureHeight(),
                    result.averageColor().getRGB(),
                    result.upperHalfColor().getRGB(),
                    result.lowerHalfColor().getRGB(),
                    result.buffer().capacity()
            );
        }

        public int imageWidth() {
            return imageWidth;
        }

        public int imageHeight() {
            return imageHeight;
        }

        public boolean hasAlpha() {
            return (flags & 1) != 0;
        }

        public AlphaKind alphaKind() {
            return AlphaKind.fromOrdinal((flags >>> 1) & 0x07);
        }

        public int textureWidth() {
            return textureWidth;
        }

        public int textureHeight() {
            return textureHeight;
        }

        public int averageColorRgb() {
            return averageColorRgb;
        }

        public int upperHalfColorRgb() {
            return upperHalfColorRgb;
        }

        public int lowerHalfColorRgb() {
            return lowerHalfColorRgb;
        }

        public Color averageColor() {
            return new Color(averageColorRgb, true);
        }

        public Color upperHalfColor() {
            return new Color(upperHalfColorRgb, true);
        }

        public Color lowerHalfColor() {
            return new Color(lowerHalfColorRgb, true);
        }

        public int bufferLength() {
            return bufferLength;
        }

        @Override
        public boolean equals(final Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof CachedTextureMetadata other)) {
                return false;
            }
            return imageWidth == other.imageWidth
                    && imageHeight == other.imageHeight
                    && textureWidth == other.textureWidth
                    && textureHeight == other.textureHeight
                    && averageColorRgb == other.averageColorRgb
                    && upperHalfColorRgb == other.upperHalfColorRgb
                    && lowerHalfColorRgb == other.lowerHalfColorRgb
                    && bufferLength == other.bufferLength
                    && flags == other.flags;
        }

        @Override
        public int hashCode() {
            int result = imageWidth;
            result = 31 * result + imageHeight;
            result = 31 * result + textureWidth;
            result = 31 * result + textureHeight;
            result = 31 * result + averageColorRgb;
            result = 31 * result + upperHalfColorRgb;
            result = 31 * result + lowerHalfColorRgb;
            result = 31 * result + bufferLength;
            result = 31 * result + flags;
            return result;
        }
    }

    public record CachedTextureData(int imageWidth,
                                    int imageHeight,
                                    boolean hasAlpha,
                                    TexturePixelConversionResult conversionResult) {
    }

    public record ResourceMetadataHit(String sourceHash,
                                      int sourceByteLength,
                                      CachedTextureMetadata metadata) {
    }

    public record TextureSourceFingerprint(String resolvedSourcePath,
                                           long lastModifiedMillis,
                                           long sizeBytes) {
        public int byteLength() {
            return sizeBytes > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) Math.max(0L, sizeBytes);
        }
    }

    static final class IndexEntry {
        private final String normalizedResourcePath;
        private final String rootPrefix;
        private final String sourceSuffix;
        private final long lastModifiedMillis;
        private final long sizeBytes;
        private final String sourceHash;
        private final CachedTextureMetadata metadata;

        IndexEntry(final String normalizedResourcePath,
                   final String rootPrefix,
                   final String sourceSuffix,
                   final long lastModifiedMillis,
                   final long sizeBytes,
                   final String sourceHash,
                   final CachedTextureMetadata metadata) {
            this.normalizedResourcePath = normalizedResourcePath;
            this.rootPrefix = rootPrefix;
            this.sourceSuffix = sourceSuffix;
            this.lastModifiedMillis = lastModifiedMillis;
            this.sizeBytes = sizeBytes;
            this.sourceHash = sourceHash;
            this.metadata = metadata;
        }

        static IndexEntry create(final String normalizedResourcePath,
                                 final String resolvedSourcePath,
                                 final long lastModifiedMillis,
                                 final long sizeBytes,
                                 final String sourceHash,
                                 final CachedTextureMetadata metadata,
                                 final java.util.function.UnaryOperator<String> rootInterner) {
            final String rootPrefix;
            final String sourceSuffix;
            if (resolvedSourcePath.endsWith(normalizedResourcePath)
                    && resolvedSourcePath.length() > normalizedResourcePath.length()) {
                final int prefixLength = resolvedSourcePath.length() - normalizedResourcePath.length();
                final char boundary = resolvedSourcePath.charAt(prefixLength - 1);
                if (boundary == '/' || boundary == '\\') {
                    rootPrefix = rootInterner.apply(resolvedSourcePath.substring(0, prefixLength));
                    sourceSuffix = null;
                } else {
                    final int lastSep = Math.max(resolvedSourcePath.lastIndexOf('/'), resolvedSourcePath.lastIndexOf('\\'));
                    if (lastSep >= 0) {
                        rootPrefix = rootInterner.apply(resolvedSourcePath.substring(0, lastSep + 1));
                        sourceSuffix = resolvedSourcePath.substring(lastSep + 1);
                    } else {
                        rootPrefix = null;
                        sourceSuffix = resolvedSourcePath;
                    }
                }
            } else {
                final int lastSep = Math.max(resolvedSourcePath.lastIndexOf('/'), resolvedSourcePath.lastIndexOf('\\'));
                if (lastSep >= 0) {
                    rootPrefix = rootInterner.apply(resolvedSourcePath.substring(0, lastSep + 1));
                    sourceSuffix = resolvedSourcePath.substring(lastSep + 1);
                } else {
                    rootPrefix = null;
                    sourceSuffix = resolvedSourcePath;
                }
            }
            return new IndexEntry(
                    normalizedResourcePath,
                    rootPrefix,
                    sourceSuffix,
                    lastModifiedMillis,
                    sizeBytes,
                    sourceHash,
                    metadata
            );
        }

        IndexEntry withInternedRoot(final java.util.function.UnaryOperator<String> rootInterner) {
            if (rootPrefix == null) {
                return this;
            }
            final String interned = rootInterner.apply(rootPrefix);
            if (interned == rootPrefix) {
                return this;
            }
            return new IndexEntry(
                    normalizedResourcePath,
                    interned,
                    sourceSuffix,
                    lastModifiedMillis,
                    sizeBytes,
                    sourceHash,
                    metadata
            );
        }

        String normalizedResourcePath() {
            return normalizedResourcePath;
        }

        String rootPrefix() {
            return rootPrefix;
        }

        String sourceSuffix() {
            return sourceSuffix;
        }

        String resolvedSourcePath() {
            if (rootPrefix == null) {
                return sourceSuffix;
            }
            return rootPrefix + (sourceSuffix != null ? sourceSuffix : normalizedResourcePath);
        }

        long lastModifiedMillis() {
            return lastModifiedMillis;
        }

        long sizeBytes() {
            return sizeBytes;
        }

        String sourceHash() {
            return sourceHash;
        }

        CachedTextureMetadata metadata() {
            return metadata;
        }

        boolean matches(final TextureSourceFingerprint sourceFingerprint) {
            if (sourceFingerprint == null
                    || lastModifiedMillis != sourceFingerprint.lastModifiedMillis()
                    || sizeBytes != sourceFingerprint.sizeBytes()) {
                return false;
            }
            final String candidate = sourceFingerprint.resolvedSourcePath();
            if (candidate == null) {
                return false;
            }
            if (rootPrefix == null) {
                return sourceSuffix.equals(candidate);
            }
            final String suffix = sourceSuffix != null ? sourceSuffix : normalizedResourcePath;
            return candidate.length() == rootPrefix.length() + suffix.length()
                    && candidate.startsWith(rootPrefix)
                    && candidate.endsWith(suffix);
        }

        @Override
        public boolean equals(final Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof IndexEntry other)) {
                return false;
            }
            return lastModifiedMillis == other.lastModifiedMillis
                    && sizeBytes == other.sizeBytes
                    && normalizedResourcePath.equals(other.normalizedResourcePath)
                    && Objects.equals(rootPrefix, other.rootPrefix)
                    && Objects.equals(sourceSuffix, other.sourceSuffix)
                    && sourceHash.equals(other.sourceHash)
                    && metadata.equals(other.metadata);
        }

        @Override
        public int hashCode() {
            return Objects.hash(normalizedResourcePath, rootPrefix, sourceSuffix,
                    lastModifiedMillis, sizeBytes, sourceHash, metadata);
        }
    }
}
