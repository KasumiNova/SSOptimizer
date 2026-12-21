package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdInputStream;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionSupport.Format;
import github.kasuminova.ssoptimizer.util.digest.Digests;
import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;
import org.apache.log4j.Logger;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 编码器版本参与缓存键；损坏或指纹不匹配的条目删除并视为未命中。
 */
public final class CompressedTextureCache {
    static final String DIRECTORY_PROPERTY = "ssoptimizer.bctexcache.dir";
    static final int    ENCODER_VERSION    = 2;

    private static final Logger                      LOGGER           = Logger.getLogger(CompressedTextureCache.class);
    private static final String                      INDEX_MAGIC      = "SSOBCIDX";
    private static final int                         INDEX_VERSION    = 1;
    private static final String                      FILE_EXTENSION   = ".ssobc.zst";
    private static final String                      INDEX_EXTENSION  = ".ssobcidx";
    private static final long                        MEMORY_MAX_BYTES = 64L << 20;
    private static final Map<String, Object>         LOCKS                    = new ConcurrentHashMap<>();
    private static final Object                      MEMORY_CACHE_LOCK        = new Object();
    private static final LinkedHashMap<String, SsobcContainer> MEMORY_CACHE   = new LinkedHashMap<>(16, 0.75f, true);
    private static final Map<String, ResourceIndexEntry> RESOURCE_INDEX_CACHE = new ConcurrentHashMap<>();
    private static       long                        memoryCacheBytes         = 0L;

    private CompressedTextureCache() {
    }

    public record Key(String sourceHash,
               int width,
               int height,
               boolean mipmaps,
               Format format,
               int quality) {
    }

    public static boolean isEnabled() {
        return TextureCompressionSupport.isEnabled();
    }

    public static SsobcContainer load(final Key key) {
        if (!isEnabled() || !isUsableKey(key)) {
            return null;
        }

        final String keyId = keyId(key);
        final SsobcContainer inMemory = lookupMemory(keyId);
        if (inMemory != null) {
            return inMemory;
        }

        final Path cacheFile = cacheFile(key, keyId);
        if (!Files.isRegularFile(cacheFile)) {
            return null;
        }

        synchronized (lockFor(keyId)) {
            final SsobcContainer cachedInMemory = lookupMemory(keyId);
            if (cachedInMemory != null) {
                return cachedInMemory;
            }
            if (!Files.isRegularFile(cacheFile)) {
                return null;
            }

            final byte[] containerBytes;
            try {
                containerBytes = zstdDecompress(Files.readAllBytes(cacheFile), maxContainerBytes(key));
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("[SSOptimizer] 压缩纹理缓存读取失败（" + cacheFile + "），删除并按 miss 处理", e);
                deleteQuietly(cacheFile);
                return null;
            }
            if (containerBytes == null) {
                LOGGER.warn("[SSOptimizer] 压缩纹理缓存解压长度超限（" + cacheFile + "），删除并按 miss 处理");
                deleteQuietly(cacheFile);
                return null;
            }

            final SsobcContainer container = SsobcContainer.parse(containerBytes);
            if (container == null || !matchesKey(container, key)) {
                LOGGER.warn("[SSOptimizer] 压缩纹理缓存内容与键不符（" + cacheFile + "），删除并按 miss 处理");
                deleteQuietly(cacheFile);
                return null;
            }

            rememberMemory(keyId, container);
            return container;
        }
    }

    public static void store(final Key key,
                      final byte[] containerBytes,
                      final String resourcePath,
                      final TextureSourceFingerprint sourceFingerprint) {
        if (!isEnabled() || !isUsableKey(key) || containerBytes == null) {
            return;
        }

        final SsobcContainer container = SsobcContainer.parse(containerBytes);
        if (container == null || !matchesKey(container, key)) {
            LOGGER.warn("[SSOptimizer] native 压缩输出与键不符（" + resourcePath + "），拒绝写入缓存");
            return;
        }

        final String keyId = keyId(key);
        final Path cacheFile = cacheFile(key, keyId);
        synchronized (lockFor(keyId)) {
            if (Files.isRegularFile(cacheFile)) {
                rememberMemory(keyId, container);
                storeResourceIndex(resourcePath, sourceFingerprint, key, keyId);
                return;
            }

            try {
                AtomicFileWriter.write(cacheFile, zstdCompress(containerBytes), false);
                rememberMemory(keyId, container);
                storeResourceIndex(resourcePath, sourceFingerprint, key, keyId);
            } catch (IOException | RuntimeException e) {
                LOGGER.error("[SSOptimizer] Failed to write compressed texture cache entry for " + resourcePath, e);
                deleteQuietly(cacheFile);
                forgetMemory(keyId);
            }
        }
    }

    public static void clearMemoryCache() {
        synchronized (MEMORY_CACHE_LOCK) {
            MEMORY_CACHE.clear();
            memoryCacheBytes = 0L;
        }
        RESOURCE_INDEX_CACHE.clear();
    }

    public static boolean hasCachedEntry(final Key key) {
        if (!isEnabled() || !isUsableKey(key)) {
            return false;
        }
        final String keyId = keyId(key);
        if (lookupMemory(keyId) != null) {
            return true;
        }
        return Files.isRegularFile(cacheFile(key, keyId));
    }

    public static Key probeMatchingCachedKey(final String resourcePath,
                                             final TextureSourceFingerprint sourceFingerprint,
                                             final int width,
                                             final int height,
                                             final boolean mipmaps,
                                             final Format expectedFormat,
                                             final int expectedQuality) {
        if (!isEnabled() || resourcePath == null || resourcePath.isBlank()
                || sourceFingerprint == null || expectedFormat == null || expectedFormat == Format.NONE) {
            return null;
        }

        final String normalizedPath = normalizeResourcePath(resourcePath);
        final ResourceIndexEntry indexEntry = loadResourceIndex(expectedFormat, normalizedPath);
        if (indexEntry == null
                || !indexEntry.matches(sourceFingerprint)
                || indexEntry.width() != width
                || indexEntry.height() != height
                || indexEntry.mipmaps() != mipmaps
                || indexEntry.format() != expectedFormat) {
            return null;
        }
        final Key key = new Key(
                indexEntry.sourceHash(),
                indexEntry.width(),
                indexEntry.height(),
                indexEntry.mipmaps(),
                indexEntry.format(),
                expectedQuality
        );
        return hasCachedEntry(key) ? key : null;
    }

    public static Key probeKeyByResourcePath(final String resourcePath,
                                      final TextureSourceFingerprint sourceFingerprint) {
        if (!isEnabled() || resourcePath == null || resourcePath.isBlank() || sourceFingerprint == null) {
            return null;
        }

        final String normalizedPath = normalizeResourcePath(resourcePath);
        final ResourceIndexEntry indexEntry = loadResourceIndex(normalizedPath);
        if (indexEntry == null || !indexEntry.matches(sourceFingerprint)) {
            return null;
        }
        return new Key(indexEntry.sourceHash(),
                indexEntry.width(),
                indexEntry.height(),
                indexEntry.mipmaps(),
                indexEntry.format(),
                TextureCompressionScheduler.resolveQuality(normalizedPath));
    }

    public static String keyId(final Key key) {
        final String material = key.sourceHash() + '|'
                + key.width() + 'x' + key.height() + '|'
                + (key.mipmaps() ? "m1" : "m0") + '|'
                + key.format().tag() + "|q" + key.quality() + "|enc" + ENCODER_VERSION;
        return Digests.sha256Hex(material);
    }

    private static boolean isUsableKey(final Key key) {
        return key != null
                && key.format() != null && key.format() != Format.NONE
                && key.sourceHash() != null && !key.sourceHash().isBlank()
                && key.width() > 0 && key.height() > 0;
    }

    private static boolean matchesKey(final SsobcContainer container, final Key key) {
        if (container.format() != key.format()
                || container.width() != key.width()
                || container.height() != key.height()) {
            return false;
        }
        final int expectedLevels = key.mipmaps()
                ? SsobcContainer.fullChainLevels(key.width(), key.height())
                : 1;
        return container.levels().size() == expectedLevels;
    }

    private static int maxContainerBytes(final Key key) {
        final int mipCount = key.mipmaps()
                ? SsobcContainer.fullChainLevels(key.width(), key.height())
                : 1;
        return SsobcContainer.expectedContainerLength(
                key.format().nativeId(), key.width(), key.height(), mipCount);
    }

    private static byte[] zstdCompress(final byte[] containerBytes) {
        return Zstd.compress(containerBytes, 1);
    }

    private static byte[] zstdDecompress(final byte[] compressedBytes,
                                         final int maxExpected) throws IOException {
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(
                new ZstdInputStream(new ByteArrayInputStream(compressedBytes))))) {
            final byte[] bytes = input.readNBytes(maxExpected + 1);
            return bytes.length > maxExpected ? null : bytes;
        }
    }

    private static void storeResourceIndex(final String resourcePath,
                                           final TextureSourceFingerprint sourceFingerprint,
                                           final Key key,
                                           final String keyId) {
        if (sourceFingerprint == null || resourcePath == null || resourcePath.isBlank()) {
            return;
        }

        final String normalizedResourcePath = normalizeResourcePath(resourcePath);
        final ResourceIndexEntry indexEntry = new ResourceIndexEntry(
                normalizedResourcePath,
                sourceFingerprint.resolvedSourcePath(),
                sourceFingerprint.lastModifiedMillis(),
                sourceFingerprint.sizeBytes(),
                key.sourceHash(),
                key.width(),
                key.height(),
                key.mipmaps(),
                key.format()
        );

        final Path indexFile = indexFile(key, normalizedResourcePath);
        final String cacheKey = resourceIndexCacheKey(key.format(), normalizedResourcePath);
        try {
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(new BufferedOutputStream(bytes))) {
                output.writeUTF(INDEX_MAGIC);
                output.writeInt(INDEX_VERSION);
                output.writeUTF(indexEntry.normalizedResourcePath());
                output.writeUTF(indexEntry.resolvedSourcePath());
                output.writeLong(indexEntry.lastModifiedMillis());
                output.writeLong(indexEntry.sizeBytes());
                output.writeUTF(indexEntry.sourceHash());
                output.writeInt(indexEntry.width());
                output.writeInt(indexEntry.height());
                output.writeBoolean(indexEntry.mipmaps());
                output.writeUTF(indexEntry.format().tag());
                output.flush();
            }
            AtomicFileWriter.write(indexFile, bytes.toByteArray(), false);
            RESOURCE_INDEX_CACHE.put(cacheKey, indexEntry);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[SSOptimizer] 压缩纹理资源索引写入失败（" + resourcePath + "）", e);
            deleteQuietly(indexFile);
            RESOURCE_INDEX_CACHE.remove(cacheKey);
        }
    }

    private static ResourceIndexEntry loadResourceIndex(final String normalizedResourcePath) {
        for (final Format format : new Format[]{Format.BC7, Format.BC3, Format.BC1}) {
            final ResourceIndexEntry entry = loadResourceIndex(format, normalizedResourcePath);
            if (entry != null) {
                return entry;
            }
        }
        return null;
    }

    private static ResourceIndexEntry loadResourceIndex(final Format format,
                                                        final String normalizedResourcePath) {
        final String cacheKey = resourceIndexCacheKey(format, normalizedResourcePath);
        final ResourceIndexEntry cached = RESOURCE_INDEX_CACHE.get(cacheKey);
        if (cached != null) {
            return cached;
        }

        final Path indexFile = indexFile(format, normalizedResourcePath);
        if (!Files.isRegularFile(indexFile)) {
            return null;
        }

        try (DataInputStream input = new DataInputStream(new BufferedInputStream(Files.newInputStream(indexFile)))) {
            final String magic = input.readUTF();
            final int version = input.readInt();
            final ResourceIndexEntry loaded = new ResourceIndexEntry(
                    input.readUTF(),
                    input.readUTF(),
                    input.readLong(),
                    input.readLong(),
                    input.readUTF(),
                    input.readInt(),
                    input.readInt(),
                    input.readBoolean(),
                    formatFromTag(input.readUTF())
            );
            if (!INDEX_MAGIC.equals(magic)
                    || version != INDEX_VERSION
                    || loaded.format() != format
                    || !normalizedResourcePath.equals(loaded.normalizedResourcePath())) {
                throw new IOException("Compressed texture resource index header mismatch");
            }

            RESOURCE_INDEX_CACHE.put(cacheKey, loaded);
            return loaded;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[SSOptimizer] 压缩纹理资源索引损坏（" + indexFile + "），删除", e);
            deleteQuietly(indexFile);
            RESOURCE_INDEX_CACHE.remove(cacheKey);
            return null;
        }
    }

    private static String resourceIndexCacheKey(final Format format, final String normalizedResourcePath) {
        return format.tag() + ':' + normalizedResourcePath;
    }

    private static Format formatFromTag(final String tag) {
        for (final Format format : Format.values()) {
            if (format != Format.NONE && format.tag().equals(tag)) {
                return format;
            }
        }
        return null;
    }

    private static Object lockFor(final String keyId) {
        return LOCKS.computeIfAbsent(keyId, ignored -> new Object());
    }

    private static Path cacheFile(final Key key, final String keyId) {
        final String prefix = keyId.substring(0, 2);
        return cacheDirectory(key.format()).resolve(prefix).resolve(keyId + FILE_EXTENSION);
    }

    private static Path indexFile(final Key key, final String normalizedResourcePath) {
        return indexFile(key.format(), normalizedResourcePath);
    }

    private static Path indexFile(final Format format, final String normalizedResourcePath) {
        final String pathHash = stableHash(normalizedResourcePath);
        final String prefix = pathHash.substring(0, 2);
        return cacheDirectory(format).resolve("index").resolve(prefix).resolve(pathHash + INDEX_EXTENSION);
    }

    private static Path cacheDirectory(final Format format) {
        return cacheRoot().resolve(format.tag()).resolve("v1");
    }

    private static Path cacheRoot() {
        final String override = System.getProperty(DIRECTORY_PROPERTY);
        if (override != null && !override.isBlank()) {
            return Path.of(override).toAbsolutePath();
        }

        final Path modsDir = Path.of(System.getProperty("com.fs.starfarer.settings.paths.mods", "./mods"));
        return modsDir.resolve("ssoptimizer")
                      .resolve("cache")
                      .resolve("textures-bc")
                      .toAbsolutePath();
    }

    private static long maximumMemoryBytes() {
        return MEMORY_MAX_BYTES;
    }

    private static SsobcContainer lookupMemory(final String keyId) {
        synchronized (MEMORY_CACHE_LOCK) {
            return MEMORY_CACHE.get(keyId);
        }
    }

    private static void rememberMemory(final String keyId, final SsobcContainer container) {
        final long maxBytes = maximumMemoryBytes();
        final int entryBytes = container.raw().length;
        if (maxBytes <= 0L || entryBytes > maxBytes) {
            forgetMemory(keyId);
            return;
        }

        synchronized (MEMORY_CACHE_LOCK) {
            final SsobcContainer previous = MEMORY_CACHE.remove(keyId);
            if (previous != null) {
                memoryCacheBytes -= previous.raw().length;
            }

            MEMORY_CACHE.put(keyId, container);
            memoryCacheBytes += entryBytes;

            while (memoryCacheBytes > maxBytes && !MEMORY_CACHE.isEmpty()) {
                final Map.Entry<String, SsobcContainer> eldest = MEMORY_CACHE.entrySet().iterator().next();
                MEMORY_CACHE.remove(eldest.getKey());
                memoryCacheBytes -= eldest.getValue().raw().length;
            }
        }
    }

    private static void forgetMemory(final String keyId) {
        synchronized (MEMORY_CACHE_LOCK) {
            final SsobcContainer removed = MEMORY_CACHE.remove(keyId);
            if (removed != null) {
                memoryCacheBytes -= removed.raw().length;
            }
        }
    }

    private static void deleteQuietly(final Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            LOGGER.warn("[SSOptimizer] 压缩纹理缓存残件删除失败（" + path + "）", e);
        }
    }

    private static String normalizeResourcePath(final String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) {
            return "";
        }

        final String normalized = resourcePath.startsWith("/") ? resourcePath.substring(1) : resourcePath;
        return normalized.replace('\\', '/');
    }

    private static String stableHash(final String value) {
        return Digests.sha256Hex(value);
    }

    private record ResourceIndexEntry(String normalizedResourcePath,
                                      String resolvedSourcePath,
                                      long lastModifiedMillis,
                                      long sizeBytes,
                                      String sourceHash,
                                      int width,
                                      int height,
                                      boolean mipmaps,
                                      Format format) {
        private boolean matches(final TextureSourceFingerprint sourceFingerprint) {
            return sourceFingerprint != null
                    && resolvedSourcePath.equals(sourceFingerprint.resolvedSourcePath())
                    && lastModifiedMillis == sourceFingerprint.lastModifiedMillis()
                    && sizeBytes == sourceFingerprint.sizeBytes();
        }
    }
}
