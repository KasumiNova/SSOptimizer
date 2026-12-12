package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import github.kasuminova.ssoptimizer.common.loading.texture.decode.TexturePixelConversionResult;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TexturePixelConverter;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TrackedResourceImage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class TextureConversionCacheTest {
    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        System.clearProperty(TextureConversionCache.DIRECTORY_PROPERTY);
        TextureConversionCache.clearMemoryCache();
    }

    @Test
    void canReloadFromInMemoryCompressedCacheAfterDiskEntryIsDeleted() throws Exception {
        System.setProperty(TextureConversionCache.DIRECTORY_PROPERTY, tempDir.toString());

        final String sourceHash = seedTrackedConversion("graphics/portraits/test_captain.png", new byte[]{1, 2, 3, 4});
        final Path cacheFile = findCacheFile(sourceHash);
        Files.delete(cacheFile);

        final TextureConversionCache.CachedTextureData cached = TextureConversionCache.load(sourceHash);

        assertNotNull(cached, "Compressed in-memory cache should satisfy reload after disk eviction");
        assertEquals(2, cached.imageWidth());
        assertEquals(2, cached.imageHeight());
    }

    @Test
    void canResolveCachedTextureByResourcePathFingerprint() throws Exception {
        final Path cacheDir = tempDir.resolve("cache");
        System.setProperty(TextureConversionCache.DIRECTORY_PROPERTY, cacheDir.toString());

        final Path sourceFile = tempDir.resolve("graphics/test_resource.png");
        Files.createDirectories(sourceFile.getParent());
        final byte[] sourceBytes = new byte[]{1, 2, 3, 4, 5, 6};
        Files.write(sourceFile, sourceBytes);

        final String sourceHash = seedTrackedConversion(sourceFile.toString(), sourceBytes, sourceFile.toString());
        final TextureConversionCache.TextureSourceFingerprint fingerprint = TextureConversionCache.probeFingerprint(sourceFile.toString());

        assertNotNull(fingerprint);

        final TextureConversionCache.ResourceMetadataHit hit =
                TextureConversionCache.probeMetadataByResourcePath(sourceFile.toString(), fingerprint);

        assertNotNull(hit, "Resource-path lookup should resolve the persisted zstd texture cache");
        assertEquals(sourceHash, hit.sourceHash());
        assertEquals(sourceBytes.length, hit.sourceByteLength());
        assertEquals(2, hit.metadata().imageWidth());
        assertEquals(2, hit.metadata().imageHeight());
    }

    @Test
    void binaryAlphaKindSurvivesCacheRoundtrip() throws Exception {
        System.setProperty(TextureConversionCache.DIRECTORY_PROPERTY, tempDir.toString());

        final BufferedImage source = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        source.setRGB(0, 0, new Color(10, 20, 30, 255).getRGB());
        source.setRGB(1, 0, new Color(40, 50, 60, 0).getRGB());
        source.setRGB(0, 1, new Color(70, 80, 90, 255).getRGB());
        source.setRGB(1, 1, new Color(100, 110, 120, 255).getRGB());

        final String sourceHash = TrackedResourceImage.computeSourceHash(new byte[]{7, 7, 7, 7});
        TexturePixelConverter.convert(TrackedResourceImage.wrap(
                "graphics/portraits/test_binary_alpha.png", sourceHash, source));

        TextureConversionCache.clearMemoryCache();

        final TextureConversionCache.CachedTextureMetadata metadata = TextureConversionCache.loadMetadata(sourceHash);
        assertNotNull(metadata);
        assertTrue(metadata.hasAlpha(), "声明的 alpha 通道保持 true");
        assertEquals(AlphaKind.BINARY, metadata.alphaKind(), "alpha 仅 0/255 应回读为 BINARY");

        final TextureConversionCache.CachedTextureData decoded = TextureConversionCache.load(sourceHash);
        assertNotNull(decoded);
        assertEquals(AlphaKind.BINARY, decoded.conversionResult().alphaKind(),
                "完整解码路径的转换结果同样携带 BINARY");
    }

    @Test
    void metadataMatchesFullyDecodedEntry() throws Exception {
        System.setProperty(TextureConversionCache.DIRECTORY_PROPERTY, tempDir.toString());

        final String sourceHash = seedTrackedConversion("graphics/portraits/test_consistency.png", new byte[]{1, 1, 2, 3});

        final TextureConversionCache.CachedTextureMetadata metadata = TextureConversionCache.loadMetadata(sourceHash);
        final TextureConversionCache.CachedTextureData decoded = TextureConversionCache.load(sourceHash);

        assertNotNull(metadata);
        assertNotNull(decoded);
        assertEquals(decoded.imageWidth(), metadata.imageWidth());
        assertEquals(decoded.imageHeight(), metadata.imageHeight());
        assertEquals(decoded.hasAlpha(), metadata.hasAlpha());
        assertEquals(decoded.conversionResult().alphaKind(), metadata.alphaKind());
        assertEquals(decoded.conversionResult().textureWidth(), metadata.textureWidth());
        assertEquals(decoded.conversionResult().textureHeight(), metadata.textureHeight());
        assertEquals(decoded.conversionResult().averageColor().getRGB(), metadata.averageColor().getRGB());
        assertEquals(decoded.conversionResult().buffer().capacity(), metadata.bufferLength());
    }

    @Test
    void resourcePathLookupInvalidatesWhenFingerprintChanges() throws Exception {
        final Path cacheDir = tempDir.resolve("cache");
        System.setProperty(TextureConversionCache.DIRECTORY_PROPERTY, cacheDir.toString());

        final Path sourceFile = tempDir.resolve("graphics/test_resource_changed.png");
        Files.createDirectories(sourceFile.getParent());
        final byte[] originalBytes = new byte[]{9, 8, 7, 6};
        Files.write(sourceFile, originalBytes);
        seedTrackedConversion(sourceFile.toString(), originalBytes, sourceFile.toString());

        final long changedLastModified = Files.getLastModifiedTime(sourceFile).toMillis() + 1_000L;
        Files.write(sourceFile, new byte[]{9, 8, 7, 6, 5, 4, 3});
        Files.setLastModifiedTime(sourceFile, FileTime.fromMillis(changedLastModified));

        final TextureConversionCache.TextureSourceFingerprint changedFingerprint = TextureConversionCache.probeFingerprint(sourceFile.toString());
        assertNotNull(changedFingerprint);
        assertNull(TextureConversionCache.probeMetadataByResourcePath(sourceFile.toString(), changedFingerprint),
                "Changed source file metadata should invalidate the resource-path index entry");
    }

    @Test
    void atomicWriteLeavesNoTempFiles() throws Exception {
        System.setProperty(TextureConversionCache.DIRECTORY_PROPERTY, tempDir.toString());

        seedTrackedConversion("graphics/portraits/test_atomic.png", new byte[]{3, 1, 4, 1});
        TextureConversionCache.flushMetadataIndex();

        try (Stream<Path> paths = Files.walk(tempDir)) {
            final List<Path> files = paths.filter(Files::isRegularFile).toList();
            assertFalse(files.isEmpty(), "Cache entry should be on disk");
            for (final Path file : files) {
                assertFalse(file.getFileName().toString().endsWith(".tmp"),
                        "Temp file residue after atomic write: " + file);
                assertFalse(file.getFileName().toString().endsWith(".ssotexidx"),
                        "Legacy per-file index should not be created: " + file);
            }
        }
    }

    @Test
    void singleFileMetadataIndexResolvesAfterRestartWithoutDecodingZstdHeader() throws Exception {
        final Path cacheDir = tempDir.resolve("cache");
        System.setProperty(TextureConversionCache.DIRECTORY_PROPERTY, cacheDir.toString());

        final Path sourceFile = tempDir.resolve("graphics/ships/index_hit.png");
        Files.createDirectories(sourceFile.getParent());
        final byte[] sourceBytes = new byte[]{5, 4, 3, 2, 1};
        Files.write(sourceFile, sourceBytes);

        final String sourceHash = seedTrackedConversion("graphics/ships/index_hit.png", sourceBytes, sourceFile.toString());
        TextureConversionCache.flushMetadataIndex();

        final Path indexFile = TextureConversionCache.metadataIndexFileForTests();
        assertTrue(Files.isRegularFile(indexFile), "Single metadata index file must be written");

        // 模拟重启并破坏 .ssotex.zst 内容（仅保持文件存在），证明查元数据完全不读取也不解压 Zstd 流头。
        TextureConversionCache.clearMemoryCache();
        final Path zstdFile = findCacheFile(cacheDir, sourceHash);
        Files.write(zstdFile, new byte[]{0x01, 0x02, 0x03});

        final TextureConversionCache.TextureSourceFingerprint fingerprint =
                TextureConversionCache.probeFingerprint(sourceFile.toString());
        final TextureConversionCache.ResourceMetadataHit hit =
                TextureConversionCache.probeMetadataByResourcePath("graphics/ships/index_hit.png", fingerprint);

        assertNotNull(hit, "Single metadata index should serve metadata without decompressing zstd payload");
        assertEquals(sourceHash, hit.sourceHash());
        assertEquals(2, hit.metadata().imageWidth());
        assertEquals(2, hit.metadata().imageHeight());
        assertEquals(AlphaKind.OPAQUE, hit.metadata().alphaKind());
    }

    @Test
    void corruptMetadataIndexFileIsDiscardedAndRecovers() throws Exception {
        final Path cacheDir = tempDir.resolve("cache");
        System.setProperty(TextureConversionCache.DIRECTORY_PROPERTY, cacheDir.toString());

        final Path indexFile = TextureConversionCache.metadataIndexFileForTests();
        Files.createDirectories(indexFile.getParent());
        Files.write(indexFile, new byte[]{0x53, 0x53, 0x4D, 0x49, 0x00, 0x00, 0x00, 0x05, 0x01});

        final Path sourceFile = tempDir.resolve("graphics/ships/recover.png");
        Files.createDirectories(sourceFile.getParent());
        final byte[] sourceBytes = new byte[]{11, 22, 33};
        Files.write(sourceFile, sourceBytes);

        final TextureConversionCache.TextureSourceFingerprint fingerprint =
                TextureConversionCache.probeFingerprint(sourceFile.toString());
        assertNull(TextureConversionCache.probeMetadataByResourcePath("graphics/ships/recover.png", fingerprint));
        assertFalse(Files.exists(indexFile), "Corrupt metadata index should be deleted");

        seedTrackedConversion("graphics/ships/recover.png", sourceBytes, sourceFile.toString());
        TextureConversionCache.flushMetadataIndex();
        assertTrue(Files.isRegularFile(indexFile), "New valid metadata index should be written cleanly");
    }

    @Test
    void onLoadingFinishedFlushesIndexReleasesMemoryAndPreventsRefill() throws Exception {
        final Path cacheDir = tempDir.resolve("cache");
        System.setProperty(TextureConversionCache.DIRECTORY_PROPERTY, cacheDir.toString());

        final Path sourceFileA = tempDir.resolve("graphics/ships/startup_a.png");
        final Path sourceFileB = tempDir.resolve("graphics/ships/runtime_b.png");
        Files.createDirectories(sourceFileA.getParent());
        final byte[] bytesA = new byte[]{1, 3, 5, 7};
        final byte[] bytesB = new byte[]{2, 4, 6, 8};
        Files.write(sourceFileA, bytesA);
        Files.write(sourceFileB, bytesB);

        final String hashA = seedTrackedConversion("graphics/ships/startup_a.png", bytesA, sourceFileA.toString());
        assertTrue(TextureConversionCache.memoryCacheBytesForTests() > 0L);
        assertEquals(1, TextureConversionCache.resourceIndexSizeForTests());

        TextureConversionCache.onLoadingFinished();

        assertTrue(TextureConversionCache.isMemoryCacheReleasedForTests());
        assertTrue(TextureConversionCache.isIndexReleasedForTests());
        assertEquals(0L, TextureConversionCache.memoryCacheBytesForTests());
        assertEquals(0, TextureConversionCache.memoryCacheSizeForTests());
        assertEquals(0, TextureConversionCache.metadataCacheSizeForTests());
        assertEquals(0, TextureConversionCache.resourceIndexSizeForTests());
        assertTrue(Files.isRegularFile(TextureConversionCache.metadataIndexFileForTests()),
                "onLoadingFinished should flush dirty metadata index before releasing memory");

        // 加载完成后按需读盘仍然可用，但不得回填内存字节缓存或元数据缓存。
        final TextureConversionCache.CachedTextureData reloaded = TextureConversionCache.load(hashA);
        assertNotNull(reloaded);
        assertEquals(0L, TextureConversionCache.memoryCacheBytesForTests());
        assertEquals(0, TextureConversionCache.metadataCacheSizeForTests());

        // 加载完成后写入的新贴图不回填内存，也不覆盖磁盘全量索引。
        seedTrackedConversion("graphics/ships/runtime_b.png", bytesB, sourceFileB.toString());
        assertEquals(0L, TextureConversionCache.memoryCacheBytesForTests());
        assertEquals(0, TextureConversionCache.resourceIndexSizeForTests());

        // 模拟下次重启，启动期保存的条目仍完整可命中。
        TextureConversionCache.clearMemoryCache();
        final TextureConversionCache.TextureSourceFingerprint fpA =
                TextureConversionCache.probeFingerprint(sourceFileA.toString());
        final TextureConversionCache.ResourceMetadataHit hitA =
                TextureConversionCache.probeMetadataByResourcePath("graphics/ships/startup_a.png", fpA);
        assertNotNull(hitA);
        assertEquals(hashA, hitA.sourceHash());
    }

    private String seedTrackedConversion(final String resourcePath,
                                         final byte[] sourceBytes) {
        return seedTrackedConversion(resourcePath, sourceBytes, null);
    }
    private String seedTrackedConversion(final String resourcePath,
                                         final byte[] sourceBytes,
                                         final String fingerprintPath) {
        final BufferedImage source = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        source.setRGB(0, 0, new Color(10, 20, 30, 255).getRGB());
        source.setRGB(1, 0, new Color(40, 50, 60, 255).getRGB());
        source.setRGB(0, 1, new Color(70, 80, 90, 255).getRGB());
        source.setRGB(1, 1, new Color(100, 110, 120, 255).getRGB());

        final String sourceHash = TrackedResourceImage.computeSourceHash(sourceBytes);
        final TextureConversionCache.TextureSourceFingerprint sourceFingerprint = fingerprintPath == null
                ? null
                : TextureConversionCache.probeFingerprint(fingerprintPath);
        final BufferedImage tracked = TrackedResourceImage.wrap(resourcePath, sourceHash, source, sourceFingerprint);

        TexturePixelConversionResult result = TexturePixelConverter.convert(tracked);
        assertNotNull(result);
        return sourceHash;
    }

    private Path findCacheFile(final String sourceHash) throws IOException {
        return findCacheFile(tempDir, sourceHash);
    }

    private Path findCacheFile(final Path root, final String sourceHash) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths
                    .filter(path -> path.getFileName().toString().startsWith(sourceHash))
                    .findFirst()
                    .orElseThrow(() -> new IOException("Missing cache file for " + sourceHash));
        }
    }
}