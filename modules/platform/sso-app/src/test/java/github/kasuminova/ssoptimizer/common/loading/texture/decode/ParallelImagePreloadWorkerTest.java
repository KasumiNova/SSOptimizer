package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import com.fs.util.ResourceLoader;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureConversionCache;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.LazyTextureManager;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TexturePreparationRegistry;
import github.kasuminova.ssoptimizer.common.runtime.FontResourceOverride;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class ParallelImagePreloadWorkerTest {
    private final TestFontResourceOverride fontOverride = new TestFontResourceOverride();

    @TempDir
    Path gameDir;

    @BeforeEach
    void setUp() {
        ParallelImagePreloadWorker.installFontResourceOverrideForTests(fontOverride);
    }

    @AfterEach
    void tearDown() {
        fontOverride.reset();
        System.clearProperty(TextureConversionCache.DIRECTORY_PROPERTY);
        TextureConversionCache.clearMemoryCache();
        TexturePreparationRegistry.clear();
        ParallelImagePreloadQueueTracker.clearPending();
        ParallelImagePreloadWorker.resetAccessForTests();
        ParallelImagePreloadWorker.resetFontResourceOverrideForTests();
    }

    @Test
    void fontOverridePathStillCompletesPreparationFuture() throws Exception {
        final String path = "graphics/fonts/insignia12_0.png";
        final Path png = gameDir.resolve(path);
        Files.createDirectories(png.getParent());
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB), "png", png.toFile());
        fontOverride.override(path);

        final List<String> imageQueue = new ArrayList<>();
        final Map<String, BufferedImage> imageResults = new ConcurrentHashMap<>();
        final List<String> byteQueue = new ArrayList<>();
        final Map<String, byte[]> byteResults = new ConcurrentHashMap<>();
        final BufferedImage imageSentinel = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        final byte[] byteSentinel = new byte[0];
        ParallelImagePreloadWorker.installAccess(imageQueue, imageResults, byteQueue, byteResults,
                imageSentinel, byteSentinel,
                ignored -> ImageIO.read(png.toFile()),
                ignored -> Files.readAllBytes(png));

        TexturePreparationRegistry.track(path);
        ParallelImagePreloadQueueTracker.enqueueImage(imageQueue, path);

        new ParallelImagePreloadWorker().run();

        assertEquals(path, fontOverride.queriedPath, "worker 必须查询已启用的字体覆盖服务");
        final ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            final Future<TexturePreparationRegistry.Prepared> awaiting =
                    executor.submit(() -> TexturePreparationRegistry.await(path));
            final TexturePreparationRegistry.Prepared prepared = awaiting.get(5, TimeUnit.SECONDS);
            assertNull(prepared, "字体覆盖路径未走预备管线，应返回 null 让主线程回退原版路径");
        } finally {
            executor.shutdownNow();
        }

        assertNotNull(ParallelImagePreloadQueueTracker.awaitImage(imageResults, path, imageSentinel),
                "字体覆盖路径应把解码结果交还给等待方");
    }

    @Test
    void metadataIndexHitSkipsImageLoaderAndCompletesPreparation() throws Exception {
        final Path cacheDir = gameDir.resolve("cache");
        System.setProperty(TextureConversionCache.DIRECTORY_PROPERTY, cacheDir.toString());

        final Path modRoot = gameDir.resolve("mod_hit");
        final String resourcePath = "graphics/ships/preload_index_hit_unique.png";
        final Path png = modRoot.resolve(resourcePath);
        Files.createDirectories(png.getParent());

        final BufferedImage source = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
        source.setRGB(0, 0, new Color(40, 80, 120, 255).getRGB());
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(source, "png", out);
        final byte[] pngBytes = out.toByteArray();
        Files.write(png, pngBytes);
        ResourceLoader.getInstance().addResourceSpec(modRoot.toString(), true, null);

        final TextureConversionCache.TextureSourceFingerprint fingerprint =
                LazyTextureManager.probeManagedFingerprint(resourcePath, resourcePath);
        assertNotNull(fingerprint);
        final String expectedHash = TrackedResourceImage.computeSourceHash(pngBytes);
        TexturePixelConverter.convert(TrackedResourceImage.wrap(
                resourcePath, expectedHash, ImageIO.read(new ByteArrayInputStream(pngBytes)), fingerprint));
        TextureConversionCache.flushMetadataIndex();
        TextureConversionCache.clearMemoryCache();

        final List<String> imageQueue = new ArrayList<>();
        final Map<String, BufferedImage> imageResults = new ConcurrentHashMap<>();
        final List<String> byteQueue = new ArrayList<>();
        final Map<String, byte[]> byteResults = new ConcurrentHashMap<>();
        final BufferedImage imageSentinel = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        final byte[] byteSentinel = new byte[0];
        final AtomicInteger loaderInvocations = new AtomicInteger();

        ParallelImagePreloadWorker.installAccess(imageQueue, imageResults, byteQueue, byteResults,
                imageSentinel, byteSentinel,
                ignored -> {
                    loaderInvocations.incrementAndGet();
                    throw new AssertionError("Metadata index hit must not invoke imageLoader / openStream");
                },
                ignored -> new byte[0]);

        TexturePreparationRegistry.track(resourcePath);
        ParallelImagePreloadQueueTracker.enqueueImage(imageQueue, resourcePath);

        new ParallelImagePreloadWorker().run();

        assertEquals(0, loaderInvocations.get(), "缓存命中时不得打开流或调用解码器");
        assertFalse(imageResults.containsKey(resourcePath), "命中预备路径后应清理 imageResults 占位哨兵");

        final TexturePreparationRegistry.Prepared prepared = TexturePreparationRegistry.await(resourcePath);
        assertNotNull(prepared);
        assertEquals(expectedHash, prepared.sourceHash());
        assertEquals(pngBytes.length, prepared.sourceByteLength());
        assertEquals(4, prepared.metadata().imageWidth());
        assertEquals(4, prepared.metadata().imageHeight());
    }

    @Test
    void fingerprintMismatchFallsBackToImageLoader() throws Exception {
        final Path cacheDir = gameDir.resolve("cache_miss");
        System.setProperty(TextureConversionCache.DIRECTORY_PROPERTY, cacheDir.toString());

        final Path modRoot = gameDir.resolve("mod_miss");
        final String resourcePath = "graphics/ships/preload_index_miss_unique.png";
        final Path png = modRoot.resolve(resourcePath);
        Files.createDirectories(png.getParent());

        final BufferedImage source = new BufferedImage(3, 2, BufferedImage.TYPE_INT_ARGB);
        source.setRGB(0, 0, new Color(200, 100, 50, 255).getRGB());
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(source, "png", out);
        final byte[] pngBytes = out.toByteArray();
        Files.write(png, pngBytes);
        Files.setLastModifiedTime(png, FileTime.fromMillis(1_700_000_000_000L));
        ResourceLoader.getInstance().addResourceSpec(modRoot.toString(), true, null);

        // 写入一个过期的指纹索引（mtime 不匹配）
        final TextureConversionCache.TextureSourceFingerprint staleFp =
                new TextureConversionCache.TextureSourceFingerprint(
                        png.toAbsolutePath().normalize().toString(),
                        1_600_000_000_000L,
                        pngBytes.length);
        TexturePixelConverter.convert(TrackedResourceImage.wrap(
                resourcePath, TrackedResourceImage.computeSourceHash(new byte[]{1, 2, 3}), source, staleFp));
        TextureConversionCache.flushMetadataIndex();

        final List<String> imageQueue = new ArrayList<>();
        final Map<String, BufferedImage> imageResults = new ConcurrentHashMap<>();
        final List<String> byteQueue = new ArrayList<>();
        final Map<String, byte[]> byteResults = new ConcurrentHashMap<>();
        final BufferedImage imageSentinel = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        final byte[] byteSentinel = new byte[0];
        final AtomicInteger loaderInvocations = new AtomicInteger();

        ParallelImagePreloadWorker.installAccess(imageQueue, imageResults, byteQueue, byteResults,
                imageSentinel, byteSentinel,
                p -> {
                    loaderInvocations.incrementAndGet();
                    return FastResourceImageDecoder.decode(p, new ByteArrayInputStream(pngBytes));
                },
                ignored -> new byte[0]);

        TexturePreparationRegistry.track(resourcePath);
        ParallelImagePreloadQueueTracker.enqueueImage(imageQueue, resourcePath);

        new ParallelImagePreloadWorker().run();

        assertEquals(1, loaderInvocations.get(), "指纹不匹配时必须回退调用解码器");
        final TexturePreparationRegistry.Prepared prepared = TexturePreparationRegistry.await(resourcePath);
        assertNotNull(prepared);
        assertEquals(TrackedResourceImage.computeSourceHash(pngBytes), prepared.sourceHash());
        assertEquals(3, prepared.metadata().imageWidth());
        assertEquals(2, prepared.metadata().imageHeight());
    }

    private static final class TestFontResourceOverride implements FontResourceOverride {
        private boolean enabled;
        private String overriddenPath;
        private String queriedPath;

        private void override(final String path) {
            enabled = true;
            overriddenPath = path;
            queriedPath = null;
        }

        private void reset() {
            enabled = false;
            overriddenPath = null;
            queriedPath = null;
        }

        @Override
        public String normalize(final String resourcePath) {
            return resourcePath;
        }

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public boolean isOverriddenPath(final String normalizedPath) {
            queriedPath = normalizedPath;
            return normalizedPath != null && normalizedPath.equals(overriddenPath);
        }

        @Override
        public InputStream openStream(final String resourcePath) {
            return null;
        }
    }
}
