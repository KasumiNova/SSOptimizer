package ssoptimizer.standalone.launch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameBuildCheckTest {

    @Test
    void detectsOptimizationEditionEntriesAndLocalizationMetadata(@TempDir Path coreDir) throws IOException {
        writeJar(coreDir.resolve("starfarer_obf.jar"), List.of(
                "com/fs/starfarer/Version.class",
                "org/fossic/starsector/optimization/PreloadBootstrap.class",
                "org/fossic/starsector/dynfont/DynFontBridge.class",
                "META-INF/starsector-optimization/private/zstd/Zstd.class"
        ));
        Files.writeString(coreDir.resolve("localization_version.json"), """
                {
                  "name": "远行星号中文汉化包",
                  "version": "2026.12.07",
                  "branch": "startup-optimization",
                  "game_version": "0.98a-RC8"
                }
                """, StandardCharsets.UTF_8);

        GameBuildCheck.Result result = GameBuildCheck.inspectCoreDir(coreDir);
        GameBuildCheck.IncompatibleOptimizationEdition issue =
                assertInstanceOf(GameBuildCheck.IncompatibleOptimizationEdition.class, result);

        assertEquals(List.of(
                "META-INF/starsector-optimization/",
                "org/fossic/starsector/optimization/",
                "org/fossic/starsector/dynfont/"
        ), issue.matchedPrefixes());
        assertNotNull(issue.localization());
        assertEquals("2026.12.07", issue.localization().version());
        assertEquals("startup-optimization", issue.localization().branch());
        assertEquals("0.98a-RC8", issue.localization().gameVersion());
    }

    @Test
    void ignoresStandardEditionAndUnrelatedFossicPackagePrefixes(@TempDir Path coreDir) throws IOException {
        writeJar(coreDir.resolve("starfarer_obf.jar"), List.of(
                "com/fs/starfarer/Version.class",
                "org/fossic/starsector/preprocessing/Placeholder.class"
        ));
        Files.writeString(coreDir.resolve("localization_version.json"), """
                {
                  "name": "远行星号中文汉化包",
                  "version": "2026.12.23",
                  "branch": "master",
                  "game_version": "0.98.5a-RC10"
                }
                """, StandardCharsets.UTF_8);

        GameBuildCheck.Result result = GameBuildCheck.inspectCoreDir(coreDir);
        GameBuildCheck.Compatible compatible = assertInstanceOf(GameBuildCheck.Compatible.class, result);
        assertTrue(compatible.leftoverArtifacts().isEmpty());
    }

    @Test
    void standardJarWithLeftoverOptimizationDllsRemainsCompatible(@TempDir Path coreDir) throws IOException {
        writeJar(coreDir.resolve("starfarer_obf.jar"), List.of("com/fs/starfarer/Version.class"));
        Path dllDir = Files.createDirectories(coreDir.resolve("native/windows"));
        Files.writeString(dllDir.resolve("ss_dyn_font.dll"), "stub", StandardCharsets.UTF_8);
        Files.createDirectories(coreDir.resolve("graphics/fonts/dyn_font"));

        GameBuildCheck.Result result = GameBuildCheck.inspectCoreDir(coreDir);
        GameBuildCheck.Compatible compatible = assertInstanceOf(GameBuildCheck.Compatible.class, result);
        assertEquals(List.of("native/windows/ss_dyn_font.dll", "graphics/fonts/dyn_font"), compatible.leftoverArtifacts());
    }

    @Test
    void toleratesMalformedLocalizationMetadataWhileStillDetectingJar(@TempDir Path coreDir) throws IOException {
        writeJar(coreDir.resolve("starfarer_obf.jar"), List.of("org/fossic/starsector/ime/ImeBridge.class"));
        Files.writeString(coreDir.resolve("localization_version.json"), "{broken json", StandardCharsets.UTF_8);

        GameBuildCheck.Result result = GameBuildCheck.inspectCoreDir(coreDir);
        GameBuildCheck.IncompatibleOptimizationEdition issue =
                assertInstanceOf(GameBuildCheck.IncompatibleOptimizationEdition.class, result);
        assertEquals(List.of("org/fossic/starsector/ime/"), issue.matchedPrefixes());
        assertNull(issue.localization());
    }

    @Test
    void parsesUtf8BomLocalizationMetadata(@TempDir Path coreDir) throws IOException {
        writeJar(coreDir.resolve("starfarer_obf.jar"), List.of("org/fossic/starsector/dynfont/DynFont.class"));
        Files.writeString(coreDir.resolve("localization_version.json"), "\uFEFF" + """
                {"name":"汉化包","version":"2026.12.07","branch":"startup-optimization","game_version":"0.98a-RC8"}
                """, StandardCharsets.UTF_8);

        GameBuildCheck.Result result = GameBuildCheck.inspectCoreDir(coreDir);
        GameBuildCheck.IncompatibleOptimizationEdition issue =
                assertInstanceOf(GameBuildCheck.IncompatibleOptimizationEdition.class, result);
        assertNotNull(issue.localization());
        assertEquals("2026.12.07", issue.localization().version());
        assertEquals("startup-optimization", issue.localization().branch());
    }

    @Test
    void toleratesCorruptJarAndNonUtf8ZipEntryNames(@TempDir Path coreDir) throws IOException {
        Files.writeString(coreDir.resolve("starfarer_obf.jar"), "not a valid zip", StandardCharsets.UTF_8);
        assertInstanceOf(GameBuildCheck.Compatible.class, GameBuildCheck.inspectCoreDir(coreDir));

        // 构造含非法 UTF-8 字节的 ZIP 条目名（GBK 编码），验证不会抛出未捕获的 IllegalArgumentException。
        try (ZipOutputStream zos = new ZipOutputStream(
                Files.newOutputStream(coreDir.resolve("starfarer_obf.jar")),
                java.nio.charset.Charset.forName("GBK"))) {
            zos.putNextEntry(new ZipEntry("中文目录/测试.txt"));
            zos.write(new byte[]{1});
            zos.closeEntry();
        }
        assertInstanceOf(GameBuildCheck.Compatible.class, GameBuildCheck.inspectCoreDir(coreDir));
    }

    private static void writeJar(Path jarPath, List<String> entries) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jarPath))) {
            for (String entry : entries) {
                zos.putNextEntry(new ZipEntry(entry));
                zos.write(new byte[]{1, 2, 3});
                zos.closeEntry();
            }
        }
    }
}
