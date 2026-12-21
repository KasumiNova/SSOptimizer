package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionSupport.Format;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class CompressedTextureCacheTest {
    @TempDir
    Path tempDir;

    @BeforeEach
    void enableCompression() throws IOException {
        final Path configFile = tempDir.resolve("texcompress-on.json");
        Files.writeString(configFile, """
                {
                  "schemaVersion": 1,
                  "values": {
                    "loading.texCompress": true
                  }
                }
                """, StandardCharsets.UTF_8);
        SsoConfig.reloadFrom(configFile);
    }

    @AfterEach
    void tearDown() {
        SsoConfig.resetForTests();
        System.clearProperty(CompressedTextureCache.DIRECTORY_PROPERTY);
        CompressedTextureCache.clearMemoryCache();
    }

    @Test
    void storeLoadRoundtrip() {
        useTempCacheDir();

        final CompressedTextureCache.Key key =
                new CompressedTextureCache.Key("hash-ship", 64, 64, true, Format.BC7, NativeTextureCompressor.QUALITY_NORMAL);
        final byte[] container = SsobcTestContainers.buildFullChain(
                NativeTextureCompressor.FORMAT_BC7, 64, 64);
        CompressedTextureCache.store(key, container, "graphics/ships/kite.png", null);

        final SsobcContainer loaded = CompressedTextureCache.load(key);
        assertNotNull(loaded, "Stored entry should load back");
        assertEquals(Format.BC7, loaded.format());
        assertEquals(64, loaded.width());
        assertEquals(64, loaded.height());
        assertEquals(SsobcContainer.fullChainLevels(64, 64), loaded.levels().size());
        assertArrayEquals(container, loaded.raw(), "Container bytes should survive the zstd roundtrip");
    }

    @Test
    void keyFieldsAreAllSignificant() {
        useTempCacheDir();

        final byte[] container = SsobcTestContainers.build(
                NativeTextureCompressor.FORMAT_BC7, 64, 64, 1);
        CompressedTextureCache.store(
                new CompressedTextureCache.Key("hash-ship", 64, 64, false, Format.BC7, NativeTextureCompressor.QUALITY_NORMAL),
                container, "graphics/ships/kite.png", null);

        assertNull(CompressedTextureCache.load(
                new CompressedTextureCache.Key("hash-ship", 64, 64, true, Format.BC7, NativeTextureCompressor.QUALITY_NORMAL)));
        assertNull(CompressedTextureCache.load(
                new CompressedTextureCache.Key("hash-ship", 64, 64, false, Format.BC3, NativeTextureCompressor.QUALITY_NORMAL)));
        assertNull(CompressedTextureCache.load(
                new CompressedTextureCache.Key("hash-ship", 128, 64, false, Format.BC7, NativeTextureCompressor.QUALITY_NORMAL)));
        assertNull(CompressedTextureCache.load(
                new CompressedTextureCache.Key("hash-other", 64, 64, false, Format.BC7, NativeTextureCompressor.QUALITY_NORMAL)));
    }

    @Test
    void corruptedEntryIsDeletedAndReportedAsMiss() throws Exception {
        useTempCacheDir();

        final CompressedTextureCache.Key key =
                new CompressedTextureCache.Key("hash-corrupt", 64, 64, true, Format.BC3, NativeTextureCompressor.QUALITY_NORMAL);
        CompressedTextureCache.store(key, SsobcTestContainers.buildFullChain(
                NativeTextureCompressor.FORMAT_BC3, 64, 64), "graphics/ships/eagle.png", null);

        final Path cacheFile = findCacheFile();
        Files.write(cacheFile, new byte[]{1, 2, 3, 4, 5});
        CompressedTextureCache.clearMemoryCache();

        assertNull(CompressedTextureCache.load(key), "Corrupted entry must be a miss");
        assertFalse(Files.exists(cacheFile), "Corrupted entry should be deleted for re-compression");
    }

    @Test
    void containerMismatchingKeyIsRejectedOnStore() throws Exception {
        useTempCacheDir();

        CompressedTextureCache.store(
                new CompressedTextureCache.Key("hash-mismatch", 64, 64, true, Format.BC3, NativeTextureCompressor.QUALITY_NORMAL),
                SsobcTestContainers.buildFullChain(NativeTextureCompressor.FORMAT_BC7, 64, 64),
                "graphics/ships/eagle.png", null);

        assertNull(CompressedTextureCache.load(
                new CompressedTextureCache.Key("hash-mismatch", 64, 64, true, Format.BC3, NativeTextureCompressor.QUALITY_NORMAL)));
        assertTrue(findCacheFiles().isEmpty(), "Mismatching container must not reach disk");
    }

    @Test
    void resourceIndexInvalidatesWhenFingerprintChanges() throws Exception {
        useTempCacheDir();

        final Path sourceFile = tempDir.resolve("graphics/kite.png");
        Files.createDirectories(sourceFile.getParent());
        Files.write(sourceFile, new byte[]{9, 8, 7, 6});

        TextureSourceFingerprint fingerprint =
                TextureSourceFingerprint.probe(sourceFile.toString());
        assertNotNull(fingerprint);

        final CompressedTextureCache.Key key =
                new CompressedTextureCache.Key("hash-indexed", 64, 64, false, Format.BC1, NativeTextureCompressor.QUALITY_NORMAL);
        CompressedTextureCache.store(key, SsobcTestContainers.build(
                NativeTextureCompressor.FORMAT_BC1, 64, 64, 1), sourceFile.toString(), fingerprint);

        final CompressedTextureCache.Key probed =
                CompressedTextureCache.probeKeyByResourcePath(sourceFile.toString(), fingerprint);
        assertNotNull(probed, "Index probe should resolve the stored key");
        assertEquals(key, probed);

        Files.write(sourceFile, new byte[]{9, 8, 7, 6, 5, 4, 3});
        Files.setLastModifiedTime(sourceFile,
                FileTime.fromMillis(Files.getLastModifiedTime(sourceFile).toMillis() + 1_000L));
        final TextureSourceFingerprint changed =
                TextureSourceFingerprint.probe(sourceFile.toString());
        assertNull(CompressedTextureCache.probeKeyByResourcePath(sourceFile.toString(), changed),
                "Changed fingerprint must invalidate the index entry");
    }

    @Test
    void memoryLruSatisfiesLoadAfterDiskEviction() throws Exception {
        useTempCacheDir();

        final CompressedTextureCache.Key key =
                new CompressedTextureCache.Key("hash-memory", 64, 64, true, Format.BC7, NativeTextureCompressor.QUALITY_NORMAL);
        CompressedTextureCache.store(key, SsobcTestContainers.buildFullChain(
                NativeTextureCompressor.FORMAT_BC7, 64, 64), "graphics/ships/kite.png", null);
        Files.delete(findCacheFile());

        assertNotNull(CompressedTextureCache.load(key),
                "Memory LRU should satisfy reload after disk eviction");
    }

    @Test
    void probeMatchingCachedKeyChecksFormatQualityDimensionsAndDataPresence() throws Exception {
        useTempCacheDir();

        final Path sourceFile = tempDir.resolve("graphics/ships/frigate.png");
        Files.createDirectories(sourceFile.getParent());
        Files.write(sourceFile, new byte[]{1, 2, 3, 4});
        final TextureSourceFingerprint fingerprint = TextureSourceFingerprint.probe(sourceFile.toString());
        assertNotNull(fingerprint);

        final CompressedTextureCache.Key key = new CompressedTextureCache.Key(
                "hash-frigate", 128, 128, true, Format.BC7, NativeTextureCompressor.QUALITY_HIGH);
        CompressedTextureCache.store(key, SsobcTestContainers.buildFullChain(
                NativeTextureCompressor.FORMAT_BC7, 128, 128), "graphics/ships/frigate.png", fingerprint);

        assertEquals(key, CompressedTextureCache.probeMatchingCachedKey(
                "graphics/ships/frigate.png", fingerprint, 128, 128, true, Format.BC7, NativeTextureCompressor.QUALITY_HIGH));
        assertNull(CompressedTextureCache.probeMatchingCachedKey(
                "graphics/ships/frigate.png", fingerprint, 128, 128, true, Format.BC7, NativeTextureCompressor.QUALITY_NORMAL),
                "质量档不匹配时对应 .ssobc.zst 不存在，必须按未命中处理");
        assertNull(CompressedTextureCache.probeMatchingCachedKey(
                "graphics/ships/frigate.png", fingerprint, 128, 128, true, Format.BC3, NativeTextureCompressor.QUALITY_HIGH),
                "目标格式不匹配必须按未命中处理");
        assertNull(CompressedTextureCache.probeMatchingCachedKey(
                "graphics/ships/frigate.png", fingerprint, 64, 128, true, Format.BC7, NativeTextureCompressor.QUALITY_HIGH));

        // 相同内容对应另一资源路径时，重复 store 必须补写该路径的资源索引。
        CompressedTextureCache.store(key, SsobcTestContainers.buildFullChain(
                NativeTextureCompressor.FORMAT_BC7, 128, 128), "graphics/ships/frigate_alias.png", fingerprint);
        assertEquals(key, CompressedTextureCache.probeMatchingCachedKey(
                "graphics/ships/frigate_alias.png", fingerprint, 128, 128, true, Format.BC7, NativeTextureCompressor.QUALITY_HIGH));

        Files.delete(findCacheFile());
        CompressedTextureCache.clearMemoryCache();
        assertNull(CompressedTextureCache.probeMatchingCachedKey(
                "graphics/ships/frigate.png", fingerprint, 128, 128, true, Format.BC7, NativeTextureCompressor.QUALITY_HIGH),
                "底层 .ssobc.zst 数据文件缺失时必须按未命中处理");
    }

    private void useTempCacheDir() {
        System.setProperty(CompressedTextureCache.DIRECTORY_PROPERTY, tempDir.toString());
    }

    private Path findCacheFile() throws IOException {
        final List<Path> files = findCacheFiles();
        assertEquals(1, files.size(), "Expected exactly one cache data file");
        return files.get(0);
    }

    private List<Path> findCacheFiles() throws IOException {
        return findAllFiles().stream()
                .filter(p -> p.getFileName().toString().endsWith(".ssobc.zst"))
                .toList();
    }

    private List<Path> findAllFiles() throws IOException {
        try (Stream<Path> paths = Files.walk(tempDir)) {
            return paths.filter(Files::isRegularFile).toList();
        }
    }
}
