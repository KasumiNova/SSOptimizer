package github.kasuminova.ssoptimizer.common.loading.resource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class CaseInsensitiveResourceFallbackTest {
    @TempDir
    Path gameDir;

    @TempDir
    Path modDir;

    private String originalUserDir;

    @BeforeEach
    void setUp() {
        originalUserDir = System.getProperty("user.dir");
        System.setProperty("user.dir", gameDir.toAbsolutePath().toString());
    }

    @AfterEach
    void tearDown() {
        System.setProperty("user.dir", originalUserDir);
    }

    @Test
    void resolvesBackslashPathFromGameDirNotListedInExceptionRoots() throws Exception {
        final Path target = gameDir.resolve("graphics/icons/cargo/blueprint_hightech.png");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "fake-png-bytes", StandardCharsets.UTF_8);

        final RuntimeException exception = new RuntimeException(
                "Error loading [graphics\\icons\\cargo\\blueprint_hightech.png] resource, not found in ["
                        + modDir.toAbsolutePath() + ",CLASSPATH]");

        try (InputStream stream = CaseInsensitiveResourceFallback.tryResolve(
                "graphics\\icons\\cargo\\blueprint_hightech.png", exception, null, false)) {
            assertNotNull(stream, "反斜杠路径应通过游戏根目录兜底解析成功");
            assertEquals("fake-png-bytes",
                    new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void resolvesCaseInsensitiveSegmentFromGameDir() throws Exception {
        final Path target = gameDir.resolve("graphics/icons/cargo/blueprint_midtech.png");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "midtech", StandardCharsets.UTF_8);

        final RuntimeException exception = new RuntimeException(
                "Error loading [Graphics/ICONS/cargo/blueprint_midtech.png] resource, not found in ["
                        + modDir.toAbsolutePath() + "]");

        try (InputStream stream = CaseInsensitiveResourceFallback.tryResolve(
                "Graphics/ICONS/cargo/blueprint_midtech.png", exception, null, false)) {
            assertNotNull(stream, "大小写不匹配的路径段应逐级不敏感匹配成功");
            assertEquals("midtech", new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void prefersModRootOverGameDirToKeepOverrideSemantics() throws Exception {
        final Path inMod = modDir.resolve("graphics/icons/cargo/overridden.png");
        Files.createDirectories(inMod.getParent());
        Files.writeString(inMod, "mod-version", StandardCharsets.UTF_8);

        final Path inGame = gameDir.resolve("graphics/icons/cargo/overridden.png");
        Files.createDirectories(inGame.getParent());
        Files.writeString(inGame, "game-version", StandardCharsets.UTF_8);

        final RuntimeException exception = new RuntimeException(
                "Error loading [graphics/icons/cargo/overridden.png] resource, not found in ["
                        + modDir.toAbsolutePath() + ",CLASSPATH]");

        try (InputStream stream = CaseInsensitiveResourceFallback.tryResolve(
                "graphics/icons/cargo/overridden.png", exception, null, false)) {
            assertNotNull(stream);
            assertEquals("mod-version", new String(stream.readAllBytes(), StandardCharsets.UTF_8),
                    "模组根目录命中时必须优先于游戏根目录，保持原版覆盖语义");
        }
    }

    @Test
    void returnsNullWhenResourceDoesNotExistAnywhere() {
        final RuntimeException exception = new RuntimeException(
                "Error loading [graphics/icons/cargo/definitely_missing.png] resource, not found in ["
                        + modDir.toAbsolutePath() + ",CLASSPATH]");

        assertNull(CaseInsensitiveResourceFallback.tryResolve(
                "graphics/icons/cargo/definitely_missing.png", exception, null, false),
                "文件在所有根目录下都不存在时必须返回 null");
    }

    private Path[] createTwoModRoots() throws Exception {
        final Path modsA = gameDir.resolve("mods/AAA");
        final Path modsB = gameDir.resolve("mods/BBB");
        Files.createDirectories(modsA);
        Files.createDirectories(modsB);
        return new Path[]{modsA, modsB};
    }

    @Test
    void filteredLoadDoesNotResolveAcrossModBoundary() throws Exception {
        final Path[] mods = createTwoModRoots();
        final Path target = mods[0].resolve("data/csv/only_in_aaa.csv");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "aaa-content", StandardCharsets.UTF_8);

        final RuntimeException exception = new RuntimeException(
                "Error loading [data/csv/only_in_aaa.csv] resource, not found in ["
                        + mods[0].toAbsolutePath() + "," + mods[1].toAbsolutePath() + ",CLASSPATH]");

        assertNull(CaseInsensitiveResourceFallback.tryResolve(
                "data/csv/only_in_aaa.csv", exception, "BBB", false),
                "filter=BBB 的隔离加载不得跨模组解析到 AAA 的同名文件");
    }

    @Test
    void filteredLoadStillResolvesCaseMismatchInsideFilteredMod() throws Exception {
        final Path[] mods = createTwoModRoots();
        final Path target = mods[1].resolve("data/csv/wrong_case_inside_bbb.csv");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "bbb-content", StandardCharsets.UTF_8);

        final RuntimeException exception = new RuntimeException(
                "Error loading [DATA/CSV/wrong_case_inside_bbb.csv] resource, not found in ["
                        + mods[0].toAbsolutePath() + "," + mods[1].toAbsolutePath() + "]");

        try (InputStream stream = CaseInsensitiveResourceFallback.tryResolve(
                "DATA/CSV/wrong_case_inside_bbb.csv", exception, "BBB", false)) {
            assertNotNull(stream, "filter 模组目录内的大小写修正必须保留");
            assertEquals("bbb-content", new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void suppressedLoadExcludesModRootsButKeepsGameDir() throws Exception {
        final Path[] mods = createTwoModRoots();
        final Path inMod = mods[0].resolve("data/csv/vanilla_only.csv");
        Files.createDirectories(inMod.getParent());
        Files.writeString(inMod, "mod-content", StandardCharsets.UTF_8);

        final RuntimeException modOnly = new RuntimeException(
                "Error loading [data/csv/vanilla_only.csv] resource, not found in ["
                        + mods[0].toAbsolutePath() + "," + mods[1].toAbsolutePath() + ",CLASSPATH]");
        assertNull(CaseInsensitiveResourceFallback.tryResolve(
                "data/csv/vanilla_only.csv", modOnly, null, true),
                "suppress 生效时不得命中 mods/ 下的模组根");

        final Path inGame = gameDir.resolve("data/csv/vanilla_core.csv");
        Files.createDirectories(inGame.getParent());
        Files.writeString(inGame, "game-content", StandardCharsets.UTF_8);
        final RuntimeException gameHit = new RuntimeException(
                "Error loading [data/csv/vanilla_core.csv] resource, not found in ["
                        + mods[0].toAbsolutePath() + ",CLASSPATH]");
        try (InputStream stream = CaseInsensitiveResourceFallback.tryResolve(
                "data/csv/vanilla_core.csv", gameHit, null, true)) {
            assertNotNull(stream, "suppress 只排除模组根，游戏根目录必须保留");
            assertEquals("game-content", new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void restrictedMissDoesNotPoisonUnrestrictedCache() throws Exception {
        final Path[] mods = createTwoModRoots();
        final Path target = mods[0].resolve("data/csv/cache_miss_isolation.csv");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "aaa-content", StandardCharsets.UTF_8);

        final RuntimeException exception = new RuntimeException(
                "Error loading [data/csv/cache_miss_isolation.csv] resource, not found in ["
                        + mods[0].toAbsolutePath() + "," + mods[1].toAbsolutePath() + "]");

        assertNull(CaseInsensitiveResourceFallback.tryResolve(
                "data/csv/cache_miss_isolation.csv", exception, "BBB", false));

        try (InputStream stream = CaseInsensitiveResourceFallback.tryResolve(
                "data/csv/cache_miss_isolation.csv", exception, null, false)) {
            assertNotNull(stream, "受限未命中不得污染非受限调用的解析缓存");
            assertEquals("aaa-content", new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void unrestrictedCachedHitDoesNotLeakIntoFilteredCall() throws Exception {
        final Path[] mods = createTwoModRoots();
        final Path target = mods[0].resolve("data/csv/cache_hit_isolation.csv");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "aaa-content", StandardCharsets.UTF_8);

        final RuntimeException exception = new RuntimeException(
                "Error loading [data/csv/cache_hit_isolation.csv] resource, not found in ["
                        + mods[0].toAbsolutePath() + "," + mods[1].toAbsolutePath() + "]");

        try (InputStream stream = CaseInsensitiveResourceFallback.tryResolve(
                "data/csv/cache_hit_isolation.csv", exception, null, false)) {
            assertNotNull(stream);
        }

        assertNull(CaseInsensitiveResourceFallback.tryResolve(
                "data/csv/cache_hit_isolation.csv", exception, "BBB", false),
                "非受限缓存结果不得流入带 filter 的隔离调用");
    }
}
