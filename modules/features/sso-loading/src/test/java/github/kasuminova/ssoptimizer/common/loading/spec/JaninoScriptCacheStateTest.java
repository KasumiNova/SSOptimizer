package github.kasuminova.ssoptimizer.common.loading.spec;

import org.codehaus.janino.JavaSourceClassLoader;
import org.codehaus.janino.util.resource.PathResourceFinder;
import org.codehaus.janino.util.resource.ResourceFinder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class JaninoScriptCacheStateTest {
    private String previousCacheDir;

    @BeforeEach
    void setUp(@TempDir final Path tempDir) {
        previousCacheDir = System.getProperty(JaninoScriptCompilerCoordinator.CACHE_DIR_PROPERTY);
        System.setProperty(JaninoScriptCompilerCoordinator.CACHE_DIR_PROPERTY, tempDir.resolve("cache").toString());
        JaninoScriptCompilerCoordinator.clearWarmupStateForTests();
    }

    @AfterEach
    void tearDown() {
        JaninoScriptCompilerCoordinator.resetJaninoAccessForTests();
        JaninoScriptCompilerCoordinator.clearWarmupStateForTests();
        if (previousCacheDir == null) {
            System.clearProperty(JaninoScriptCompilerCoordinator.CACHE_DIR_PROPERTY);
        } else {
            System.setProperty(JaninoScriptCompilerCoordinator.CACHE_DIR_PROPERTY, previousCacheDir);
        }
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void asyncAtomicWritePersistsAndDetectsSourceChangeAndCorruptFiles(@TempDir final Path tempDir) throws Exception {
        final Path srcRoot = Files.createDirectory(tempDir.resolve("src"));
        final Path pkgDir = Files.createDirectories(srcRoot.resolve("demo"));
        final Path javaFile = pkgDir.resolve("SampleScript.java");
        Files.writeString(javaFile, "package demo; public class SampleScript { int v = 1; }", StandardCharsets.UTF_8);

        final ResourceFinder finder = new PathResourceFinder(new File[]{srcRoot.toFile()});
        final JavaSourceClassLoader loader = new JavaSourceClassLoader(
                JaninoScriptCacheStateTest.class.getClassLoader(), finder, null);
        final byte[] fakeBytecode = new byte[]{(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE, 1, 2, 3, 4};

        final Path emptyRoot = Files.createDirectory(tempDir.resolve("empty_src"));
        final ResourceFinder emptyFinder = new PathResourceFinder(new File[]{emptyRoot.toFile()});
        final JavaSourceClassLoader emptyLoader = new JavaSourceClassLoader(
                JaninoScriptCacheStateTest.class.getClassLoader(), emptyFinder, null);

        JaninoScriptCompilerCoordinator.installJaninoAccessForTests(new JaninoScriptCompilerCoordinator.JaninoAccess() {
            @Override
            public ResourceFinder sourceFinder(final JavaSourceClassLoader target) {
                return target == emptyLoader ? emptyFinder : finder;
            }

            @Override
            public List<File> sourceRoots(final JavaSourceClassLoader target) {
                return target == emptyLoader ? List.of(emptyRoot.toFile()) : List.of(srcRoot.toFile());
            }

            @Override
            public Map<String, byte[]> generateBytecodes(final JavaSourceClassLoader target, final String className) {
                return Map.of(className, fakeBytecode);
            }
        });

        // 缺失源码的查找器缓存负向结果不得污染包含该源码的其他查找器。
        assertNull(JaninoScriptCompilerCoordinator.tryLoadCachedBytecodes(emptyLoader, "demo.SampleScript"));
        assertEquals(1L, JaninoScriptCompilerCoordinator.cacheStatsSnapshot().missNoSource());

        assertNull(JaninoScriptCompilerCoordinator.tryLoadCachedBytecodes(loader, "demo.SampleScript"));
        assertEquals(1L, JaninoScriptCompilerCoordinator.cacheStatsSnapshot().missFileAbsent());

        JaninoScriptCompilerCoordinator.cacheGeneratedBytecodes(
                loader, "demo.SampleScript", Map.of("demo.SampleScript", fakeBytecode));
        assertTrue(JaninoScriptCompilerCoordinator.awaitPendingDiskWritesForTests(Duration.ofSeconds(3)));
        assertEquals(1L, JaninoScriptCompilerCoordinator.cacheStatsSnapshot().diskWritesSucceeded());

        final Map<String, byte[]> memHit =
                JaninoScriptCompilerCoordinator.tryLoadCachedBytecodes(loader, "demo.SampleScript");
        assertNotNull(memHit);
        assertArrayEquals(fakeBytecode, memHit.get("demo.SampleScript"));
        assertEquals(1L, JaninoScriptCompilerCoordinator.cacheStatsSnapshot().inMemoryHits());

        JaninoScriptCompilerCoordinator.onTitleScreenReady();

        final Map<String, byte[]> diskHit =
                JaninoScriptCompilerCoordinator.tryLoadCachedBytecodes(loader, "demo.SampleScript");
        assertNotNull(diskHit);
        assertArrayEquals(fakeBytecode, diskHit.get("demo.SampleScript"));
        assertEquals(1L, JaninoScriptCompilerCoordinator.cacheStatsSnapshot().diskHits());

        Files.writeString(javaFile, "package demo; public class SampleScript { int v = 2; }", StandardCharsets.UTF_8);
        assertNull(JaninoScriptCompilerCoordinator.tryLoadCachedBytecodes(loader, "demo.SampleScript"));
        assertEquals(1L, JaninoScriptCompilerCoordinator.cacheStatsSnapshot().missHashMismatch());

        final Path cacheFile = Path.of(System.getProperty(JaninoScriptCompilerCoordinator.CACHE_DIR_PROPERTY))
                .resolve("demo").resolve("SampleScript.class");
        Files.write(cacheFile, new byte[]{1, 2, 3});
        assertNull(JaninoScriptCompilerCoordinator.tryLoadCachedBytecodes(loader, "demo.SampleScript"));
        assertEquals(1L, JaninoScriptCompilerCoordinator.cacheStatsSnapshot().missReadError());
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void foregroundReusesInFlightWarmupResultWithoutDuplicateCompilation(@TempDir final Path tempDir) throws Exception {
        final Path srcRoot = Files.createDirectory(tempDir.resolve("src_dedup"));
        final Path pkgDir = Files.createDirectories(srcRoot.resolve("demo"));
        Files.writeString(pkgDir.resolve("SlowScript.java"),
                "package demo; public class SlowScript {}", StandardCharsets.UTF_8);

        final ResourceFinder finder = new PathResourceFinder(new File[]{srcRoot.toFile()});
        final JavaSourceClassLoader foregroundLoader = new JavaSourceClassLoader(
                JaninoScriptCacheStateTest.class.getClassLoader(), finder, null);
        final byte[] compiledBytes = new byte[]{9, 8, 7, 6, 5};
        final CountDownLatch warmupStarted = new CountDownLatch(1);
        final CountDownLatch releaseWarmup = new CountDownLatch(1);
        final AtomicInteger compileCount = new AtomicInteger();

        JaninoScriptCompilerCoordinator.installJaninoAccessForTests(new JaninoScriptCompilerCoordinator.JaninoAccess() {
            @Override
            public ResourceFinder sourceFinder(final JavaSourceClassLoader target) {
                return finder;
            }

            @Override
            public List<File> sourceRoots(final JavaSourceClassLoader target) {
                return List.of(srcRoot.toFile());
            }

            @Override
            public Map<String, byte[]> generateBytecodes(final JavaSourceClassLoader target, final String className) {
                compileCount.incrementAndGet();
                warmupStarted.countDown();
                try {
                    assertTrue(releaseWarmup.await(2, TimeUnit.SECONDS));
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return Map.of(className, compiledBytes);
            }
        });

        JaninoScriptCompilerCoordinator.warmup(foregroundLoader, "demo.SlowScript");
        assertTrue(warmupStarted.await(2, TimeUnit.SECONDS));

        final Map<String, byte[]> reused;
        final CountDownLatch fgStarted = new CountDownLatch(1);
        final AtomicReference<Thread> fgThreadRef = new AtomicReference<>();
        try (ExecutorService fgExecutor = Executors.newSingleThreadExecutor()) {
            final Future<Map<String, byte[]>> fgFuture = fgExecutor.submit(() -> {
                fgThreadRef.set(Thread.currentThread());
                fgStarted.countDown();
                return JaninoScriptCompilerCoordinator.tryLoadCachedBytecodes(foregroundLoader, "demo.SlowScript");
            });
            assertTrue(fgStarted.await(2, TimeUnit.SECONDS));
            final Thread fgThread = fgThreadRef.get();
            assertNotNull(fgThread);
            final long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (fgThread.getState() != Thread.State.TIMED_WAITING
                    && fgThread.getState() != Thread.State.WAITING
                    && System.nanoTime() < waitDeadline) {
                Thread.onSpinWait();
            }
            assertTrue(fgThread.getState() == Thread.State.TIMED_WAITING
                    || fgThread.getState() == Thread.State.WAITING);
            releaseWarmup.countDown();
            reused = fgFuture.get(3, TimeUnit.SECONDS);
        }
        assertNotNull(reused);
        assertArrayEquals(compiledBytes, reused.get("demo.SlowScript"));
        assertTrue(JaninoScriptCompilerCoordinator.awaitWarmupForTests(foregroundLoader, Duration.ofSeconds(3)));
        assertTrue(JaninoScriptCompilerCoordinator.awaitPendingDiskWritesForTests(Duration.ofSeconds(3)));
        assertEquals(1, compileCount.get());
        assertEquals(1L, JaninoScriptCompilerCoordinator.cacheStatsSnapshot().warmupDedupHits());
        assertEquals(0L, JaninoScriptCompilerCoordinator.cacheStatsSnapshot().inMemoryHits());
    }
}
