package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionSupport.Format;
import github.kasuminova.ssoptimizer.util.digest.Digests;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.BufferUtils;

import java.io.IOException;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class TextureCompressionSchedulerTest {
    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        System.setProperty(CompressedTextureCache.DIRECTORY_PROPERTY, tempDir.toString());
        TextureCompressionScheduler.resetForTests();
    }

    @AfterEach
    void tearDown() {
        TextureCompressionScheduler.resetForTests();
        SsoConfig.resetForTests();
        System.clearProperty(CompressedTextureCache.DIRECTORY_PROPERTY);
    }

    @Test
    void sameKeyIsDeduplicatedWhileInFlight() {
        final boolean first = TextureCompressionScheduler.submit(
                "graphics/ships/kite.png", "hash-a", 64, 64, true, Format.BC7, false, rgba8(64, 64));
        final boolean second = TextureCompressionScheduler.submit(
                "graphics/ships/kite.png", "hash-a", 64, 64, true, Format.BC7, false, rgba8(64, 64));

        if (first) {
            assertFalse(second, "同键在队/在压必须跳过（去重）");
            assertEquals(1L, TextureCompressionScheduler.submittedCount());
        }
        assertFalse(second);
        assertTrue(TextureCompressionScheduler.awaitIdle(10_000L), "调度器应在超时前清空队列");
    }

    @Test
    void invalidPixelBufferIsRejected() {
        final ByteBuffer oddBuffer = BufferUtils.createByteBuffer(100);
        assertFalse(TextureCompressionScheduler.submit(
                "graphics/ships/kite.png", "hash-bad", 64, 64, true, Format.BC7, false, oddBuffer));
        assertTrue(TextureCompressionScheduler.awaitIdle(10_000L));
    }

    @Test
    void rgbBufferIsAcceptedAndNothingIsPersistedWithoutNative() throws IOException {
        TextureCompressionScheduler.submit(
                "graphics/ships/eagle.png", "hash-rgb", 64, 64, false, Format.BC3, false, rgb8(64, 64));
        TextureCompressionScheduler.submit(
                "graphics/ships/kite.png", "hash-rgba", 64, 64, true, Format.BC7, false, rgba8(64, 64));

        assertTrue(TextureCompressionScheduler.awaitIdle(10_000L));
        try (Stream<Path> paths = Files.walk(tempDir)) {
            assertTrue(paths.noneMatch(p -> p.getFileName().toString().endsWith(".ssobc.zst")),
                    "Without native compressor no cache entry may be written");
        }
    }

    @Test
    void deferredPrepassDecodesAndConvertsPixelsToRgba8() throws IOException {
        final Path png = tempDir.resolve("graphics/prepass_opaque.png");
        Files.createDirectories(png.getParent());
        final BufferedImage image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 64; x++) {
            for (int y = 0; y < 64; y++) {
                image.setRGB(x, y, new Color(x * 4 % 256, y * 4 % 256, (x + y) % 256).getRGB());
            }
        }
        javax.imageio.ImageIO.write(image, "png", png.toFile());
        final String sourceHash = Digests.sha256Hex(Files.readAllBytes(png));

        final CompressedTextureCache.Key key =
                new CompressedTextureCache.Key(sourceHash, 64, 64, false, Format.BC7, NativeTextureCompressor.QUALITY_NORMAL);
        final byte[] pixels = TextureCompressionScheduler.decodePrepassPixels(png.toString(), key);

        assertNotNull(pixels, "prepass 应完成解码与像素转换");
        assertEquals(64 * 64 * 4, pixels.length, "转换输出应规整为 RGBA8");
    }

    @Test
    void deferredPrepassSkipsWhenSourceHashMismatches() throws IOException {
        final Path png = tempDir.resolve("graphics/prepass_mismatch.png");
        Files.createDirectories(png.getParent());
        javax.imageio.ImageIO.write(new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB), "png", png.toFile());

        final long failuresBefore = TextureCompressionScheduler.failedCount();
        final CompressedTextureCache.Key staleKey =
                new CompressedTextureCache.Key("stale-hash", 64, 64, false, Format.BC7, NativeTextureCompressor.QUALITY_NORMAL);
        assertNull(TextureCompressionScheduler.decodePrepassPixels(png.toString(), staleKey),
                "源哈希与登记键不一致必须跳过（源已变更，压缩旧键无意义）");
        assertEquals(failuresBefore + 1, TextureCompressionScheduler.failedCount());
    }

    @Test
    void parsesQualityConfigValues() throws IOException {
        assertEquals(NativeTextureCompressor.QUALITY_FAST, TextureCompressionScheduler.parseQuality("fast"));
        assertEquals(NativeTextureCompressor.QUALITY_NORMAL, TextureCompressionScheduler.parseQuality("normal"));
        assertEquals(NativeTextureCompressor.QUALITY_HIGH, TextureCompressionScheduler.parseQuality("high"));
        assertEquals(NativeTextureCompressor.QUALITY_NORMAL, TextureCompressionScheduler.parseQuality(null));
        assertEquals(NativeTextureCompressor.QUALITY_NORMAL, TextureCompressionScheduler.parseQuality("garbage"));

        final Path configFile = tempDir.resolve("quality-high.json");
        Files.writeString(configFile, """
                {
                  "schemaVersion": 1,
                  "values": {
                    "loading.texCompressQuality": "high"
                  }
                }
                """, StandardCharsets.UTF_8);
        SsoConfig.reloadFrom(configFile);
        assertEquals(NativeTextureCompressor.QUALITY_HIGH, TextureCompressionScheduler.currentQuality());
    }

    @Test
    void resolveQualityForcesHighForConfiguredPatterns() {
        final String[] patterns = TextureCompressionScheduler.splitPatterns(
                "background,starscape,nebula,illustration,/fx/");
        assertEquals(NativeTextureCompressor.QUALITY_HIGH,
                TextureCompressionScheduler.resolveQuality("graphics/backgrounds/nebula01.jpg",
                        NativeTextureCompressor.QUALITY_NORMAL, patterns));
        assertEquals(NativeTextureCompressor.QUALITY_HIGH,
                TextureCompressionScheduler.resolveQuality("graphics/illustrations/rat_genesis.jpg",
                        NativeTextureCompressor.QUALITY_NORMAL, patterns));
        assertEquals(NativeTextureCompressor.QUALITY_HIGH,
                TextureCompressionScheduler.resolveQuality("graphics/starscape/bg.png",
                        NativeTextureCompressor.QUALITY_NORMAL, patterns));
        assertEquals(NativeTextureCompressor.QUALITY_HIGH,
                TextureCompressionScheduler.resolveQuality("graphics/aEP_Background/x.png",
                        NativeTextureCompressor.QUALITY_NORMAL, patterns));
        assertEquals(NativeTextureCompressor.QUALITY_NORMAL,
                TextureCompressionScheduler.resolveQuality("graphics/ships/kite.png",
                        NativeTextureCompressor.QUALITY_NORMAL, patterns));
        assertEquals(NativeTextureCompressor.QUALITY_NORMAL,
                TextureCompressionScheduler.resolveQuality("graphics/sfx/explosion.png",
                        NativeTextureCompressor.QUALITY_NORMAL, patterns));
    }

    @Test
    void resolveQualityDefaultsToGlobalQualityWhenPatternsEmpty() {
        assertEquals(NativeTextureCompressor.QUALITY_NORMAL,
                TextureCompressionScheduler.resolveQuality("graphics/backgrounds/nebula01.jpg"));
    }

    @Test
    void resolveQualityPrefersPathTierOverGlobalQuality() {
        final String[] patterns = TextureCompressionScheduler.splitPatterns("background");
        assertEquals(NativeTextureCompressor.QUALITY_FAST,
                TextureCompressionScheduler.resolveQuality("graphics/ships/kite.png",
                        NativeTextureCompressor.QUALITY_FAST, patterns));
        assertEquals(NativeTextureCompressor.QUALITY_HIGH,
                TextureCompressionScheduler.resolveQuality("graphics/backgrounds/nebula01.jpg",
                        NativeTextureCompressor.QUALITY_FAST, patterns));
    }

    @Test
    void highQualityPathPatternsAreConfigurable() {
        final String[] patterns = TextureCompressionScheduler.splitPatterns("precious/");
        assertEquals(NativeTextureCompressor.QUALITY_HIGH,
                TextureCompressionScheduler.resolveQuality("graphics/precious/x.png",
                        NativeTextureCompressor.QUALITY_NORMAL, patterns));
        assertEquals(NativeTextureCompressor.QUALITY_NORMAL,
                TextureCompressionScheduler.resolveQuality("graphics/backgrounds/nebula01.jpg",
                        NativeTextureCompressor.QUALITY_NORMAL, patterns));
    }

    @Test
    void qualityIsPartOfCompressionCacheKey() {
        assertNotEquals(
                CompressedTextureCache.keyId(new CompressedTextureCache.Key(
                        "hash-a", 64, 64, true, Format.BC7, NativeTextureCompressor.QUALITY_NORMAL)),
                CompressedTextureCache.keyId(new CompressedTextureCache.Key(
                        "hash-a", 64, 64, true, Format.BC7, NativeTextureCompressor.QUALITY_HIGH)),
                "质量档变更必须使旧压缩缓存条目 miss（无需手动清缓存）");
    }

    @Test
    void resolvesWorkerThreadCountToHalfLogicalCoresByDefaultAndHonorsOverride() {
        assertEquals(1, TextureCompressionScheduler.resolveWorkerThreadCount(0, 1));
        assertEquals(1, TextureCompressionScheduler.resolveWorkerThreadCount(0, 2));
        assertEquals(2, TextureCompressionScheduler.resolveWorkerThreadCount(0, 4));
        assertEquals(8, TextureCompressionScheduler.resolveWorkerThreadCount(0, 16));
        assertEquals(16, TextureCompressionScheduler.resolveWorkerThreadCount(0, 32));
        assertEquals(6, TextureCompressionScheduler.resolveWorkerThreadCount(6, 32));
        assertEquals(1, TextureCompressionScheduler.resolveWorkerThreadCount(1, 32));
    }

    @Test
    void deferredPathPrepassHoldsUntilReleasedAndDeduplicatesPaths() {
        assertFalse(TextureCompressionScheduler.isDeferredPrepassReleased());
        assertTrue(TextureCompressionScheduler.submitDeferredPrepassPath(
                "graphics/ships/kite.png", null, 128, 128, true,
                Format.BC7, Format.BC7, true, false));
        assertFalse(TextureCompressionScheduler.submitDeferredPrepassPath(
                "/graphics\\ships\\kite.png", null, 128, 128, true,
                Format.BC7, Format.BC7, true, false),
                "规范化后相同的路径必须去重");
        assertEquals(1, TextureCompressionScheduler.pendingDeferredPrepassCount());
        assertEquals(0L, TextureCompressionScheduler.submittedCount(),
                "未调用 releaseDeferredPrepass() 前不得提前启动预烘焙与进度计数");
        assertFalse(TextureCompressionScheduler.progressSnapshot().visible());

        TextureCompressionScheduler.releaseDeferredPrepass();
        assertTrue(TextureCompressionScheduler.isDeferredPrepassReleased());
        assertTrue(TextureCompressionScheduler.awaitIdle(10_000L));
    }

    @Test
    void filterUncachedPrepassTasksSkipsCachedEntriesIncludingBc1Fallback() throws Exception {
        final Path configFile = tempDir.resolve("texcompress-on.json");
        Files.writeString(configFile, """
                {
                  "schemaVersion": 1,
                  "values": {
                    "loading.texCompress": true,
                    "loading.texCompressQuality": "normal"
                  }
                }
                """, StandardCharsets.UTF_8);
        SsoConfig.reloadFrom(configFile);
        CompressedTextureCache.clearMemoryCache();

        final Path cachedBc7File = tempDir.resolve("graphics/ships/cached_bc7.png");
        final Path cachedBc1File = tempDir.resolve("graphics/ships/cached_bc1.png");
        final Path uncachedFile = tempDir.resolve("graphics/ships/uncached.png");
        Files.createDirectories(cachedBc7File.getParent());
        Files.write(cachedBc7File, new byte[]{1, 2, 3});
        Files.write(cachedBc1File, new byte[]{4, 5, 6});
        Files.write(uncachedFile, new byte[]{7, 8, 9});

        final TextureSourceFingerprint fpBc7 = TextureSourceFingerprint.probe(cachedBc7File.toString());
        final TextureSourceFingerprint fpBc1 = TextureSourceFingerprint.probe(cachedBc1File.toString());
        final TextureSourceFingerprint fpUncached = TextureSourceFingerprint.probe(uncachedFile.toString());
        assertNotNull(fpBc7);
        assertNotNull(fpBc1);
        assertNotNull(fpUncached);

        CompressedTextureCache.store(
                new CompressedTextureCache.Key("h-bc7", 128, 128, true, Format.BC7, NativeTextureCompressor.QUALITY_NORMAL),
                SsobcTestContainers.buildFullChain(NativeTextureCompressor.FORMAT_BC7, 128, 128),
                "graphics/ships/cached_bc7.png",
                fpBc7);
        CompressedTextureCache.store(
                new CompressedTextureCache.Key("h-bc1", 256, 256, true, Format.BC1, NativeTextureCompressor.QUALITY_NORMAL),
                SsobcTestContainers.buildFullChain(NativeTextureCompressor.FORMAT_BC1, 256, 256),
                "graphics/ships/cached_bc1.png",
                fpBc1);

        final var taskBc7 = new TextureCompressionScheduler.DeferredPathPrepassTask(
                "graphics/ships/cached_bc7.png", "graphics/ships/cached_bc7.png", fpBc7,
                128, 128, true, Format.BC7, Format.BC7, true, false,
                NativeTextureCompressor.QUALITY_NORMAL, 100L);
        final var taskBc1Fallback = new TextureCompressionScheduler.DeferredPathPrepassTask(
                "graphics/ships/cached_bc1.png", "graphics/ships/cached_bc1.png", fpBc1,
                256, 256, true, Format.BC3, Format.BC3, true, false,
                NativeTextureCompressor.QUALITY_NORMAL, 100L);
        final var taskUncached = new TextureCompressionScheduler.DeferredPathPrepassTask(
                "graphics/ships/uncached.png", "graphics/ships/uncached.png", fpUncached,
                128, 128, true, Format.BC7, Format.BC7, true, false,
                NativeTextureCompressor.QUALITY_NORMAL, 100L);

        final var remaining = TextureCompressionScheduler.filterUncachedPrepassTasks(
                java.util.List.of(taskBc7, taskBc1Fallback, taskUncached));
        assertEquals(1, remaining.size());
        assertEquals("graphics/ships/uncached.png", remaining.get(0).resourcePath());
    }

    @Test
    void decodePathPrepassRefinesFormatUsingActualAlphaKind() throws Exception {
        final Path png = tempDir.resolve("graphics/ships/opaque_256.png");
        Files.createDirectories(png.getParent());
        final BufferedImage image = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB);
        for (int x = 0; x < 256; x++) {
            for (int y = 0; y < 256; y++) {
                image.setRGB(x, y, 0xFF224466);
            }
        }
        javax.imageio.ImageIO.write(image, "png", png.toFile());

        final var task = new TextureCompressionScheduler.DeferredPathPrepassTask(
                png.toString(), png.toString(), TextureSourceFingerprint.probe(png.toString()),
                256, 256, true, Format.BC7, Format.BC7, true, true,
                NativeTextureCompressor.QUALITY_NORMAL, 100L);
        final TextureCompressionScheduler.DecodedPathPrepass decoded =
                TextureCompressionScheduler.decodePathPrepass(task);
        assertNotNull(decoded);
        assertNotNull(decoded.key());
        assertEquals(Format.BC1, decoded.key().format(),
                "RGBA PNG 像素全不透明且开启 bc1ForOpaque 时，解码阶段必须精确细化为 BC1");
        assertNotNull(decoded.rgbaPixels());
        assertEquals(256 * 256 * 4, decoded.rgbaPixels().length);
    }

    private static ByteBuffer rgba8(final int width, final int height) {
        final ByteBuffer buffer = BufferUtils.createByteBuffer(width * height * 4);
        buffer.position(0);
        buffer.limit(buffer.capacity());
        return buffer;
    }

    private static ByteBuffer rgb8(final int width, final int height) {
        final ByteBuffer buffer = BufferUtils.createByteBuffer(width * height * 3);
        buffer.position(0);
        buffer.limit(buffer.capacity());
        return buffer;
    }
}
