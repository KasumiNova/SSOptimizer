package ssoptimizer.standalone.launch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LaunchPathArgsTest {

    @TempDir
    Path temp;

    @Test
    void computesPureAsciiRelativePathUnderChineseAncestorDirectory() throws Exception {
        Path gameRoot = Files.createDirectories(temp.resolve("游戏目录_功能测试/Starsector"));
        Path coreDir = Files.createDirectories(gameRoot.resolve("starsector-core"));
        Path directives = Files.createDirectories(gameRoot.resolve("ssoptimizer/work"))
                .resolve("compiler-directives.json");
        Files.writeString(directives, "[]", StandardCharsets.UTF_8);

        Optional<String> relative = LaunchPathArgs.tryAsciiRelative(coreDir, directives);
        assertTrue(relative.isPresent());
        assertTrue(LaunchPathArgs.isPureAscii(relative.get()));
        assertEquals(directives.normalize(), coreDir.resolve(relative.get()).normalize());

        Path chineseTarget = Files.createDirectories(gameRoot.resolve("中文子目录")).resolve("compiler-directives.json");
        assertTrue(LaunchPathArgs.tryAsciiRelative(coreDir, chineseTarget).isEmpty());
    }

    @Test
    void classifiesArgFileSafetyForUtf8AndNonUtf8Charsets() {
        Charset gbk = Charset.forName("GBK");
        assertTrue(LaunchPathArgs.canPassSafelyInArgFile("-XX:CompilerDirectivesFile=../ssoptimizer/work/compiler-directives.json", gbk));
        assertFalse(LaunchPathArgs.canPassSafelyInArgFile("-Dgame=D:\\游戏功能列表\\Starsector", gbk));
        assertTrue(LaunchPathArgs.canPassSafelyInArgFile("-Dgame=D:\\游戏功能列表\\Starsector", StandardCharsets.UTF_8));
    }

    @Test
    void buildsSingleArgFileDirectCommandOrPreservesOrderWhenSegmented() throws Exception {
        Charset gbk = Charset.forName("GBK");
        List<String> writtenFiles = new ArrayList<>();
        LaunchPathArgs.ArgFileWriter writer = (name, args, charset) -> {
            writtenFiles.add(name + ":" + charset.name() + ":" + args.size());
            return name;
        };

        List<String> utf8Args = List.of("-Xmx4g", "-Ddir=/游戏/功能", "-cp", "a.jar:b.jar");
        List<String> utf8Result = LaunchPathArgs.buildJavaCommandArgs(utf8Args, "launch.argfile", StandardCharsets.UTF_8, 100, writer);
        assertEquals(List.of("@launch.argfile"), utf8Result);
        assertEquals(List.of("launch.argfile:UTF-8:4"), writtenFiles);

        writtenFiles.clear();
        List<String> gbkArgs = List.of("-Xmx4g", "-Ddir=D:\\游戏功能列表\\Starsector", "-cp", "..\\ssoptimizer\\agent.jar");
        List<String> gbkDirect = LaunchPathArgs.buildJavaCommandArgs(gbkArgs, "launch.argfile", gbk, 1000, writer);
        assertEquals(gbkArgs, gbkDirect);
        assertTrue(writtenFiles.isEmpty());

        writtenFiles.clear();
        List<String> longGbkArgs = List.of(
                "-Xmx4g",
                "-XX:+UseZGC",
                "-Ddir=D:\\游戏功能列表\\Starsector",
                "-cp",
                "D:\\游戏功能列表\\agent.jar",
                "-Dpure=ascii");
        List<String> segmented = LaunchPathArgs.buildJavaCommandArgs(longGbkArgs, "launch.argfile", gbk, 10, writer);
        assertEquals(
                List.of("@launch.argfile", "-Ddir=D:\\游戏功能列表\\Starsector", "-cp", "D:\\游戏功能列表\\agent.jar", "@launch-1.argfile"),
                segmented);
        assertEquals(List.of("launch.argfile:GBK:2", "launch-1.argfile:GBK:1"), writtenFiles);
    }

    @Test
    void resolvesCompilerDirectivesAcrossRelativeNativeAndMirrorFallbacks() throws Exception {
        Path gameRoot = Files.createDirectories(temp.resolve("我的游戏/Starsector"));
        Path coreDir = Files.createDirectories(gameRoot.resolve("starsector-core"));

        Path standardDirectives = Files.createDirectories(gameRoot.resolve("ssoptimizer/work"))
                .resolve("compiler-directives.json");
        Files.writeString(standardDirectives, "[{\"match\":[]}]", StandardCharsets.UTF_8);
        Optional<String> relOpt = LaunchPathArgs.resolveCompilerDirectivesOption(coreDir, standardDirectives, StandardCharsets.US_ASCII, null);
        assertTrue(relOpt.isPresent());
        String relValue = relOpt.get().substring("-XX:CompilerDirectivesFile=".length());
        assertTrue(LaunchPathArgs.isPureAscii(relValue));
        assertEquals(standardDirectives.normalize(), coreDir.resolve(relValue).normalize());

        Path externalChinese = Files.createDirectories(temp.resolve("外部中文目录/功能"))
                .resolve("compiler-directives.json");
        Files.writeString(externalChinese, "[{\"match\":[\"a.b\"]}]", StandardCharsets.UTF_8);
        Charset gbk = Charset.forName("GBK");
        Optional<String> gbkOpt = LaunchPathArgs.resolveCompilerDirectivesOption(coreDir, externalChinese, gbk, null);
        assertEquals(Optional.of("-XX:CompilerDirectivesFile=" + externalChinese.toAbsolutePath().normalize()), gbkOpt);

        Path asciiTemp = Files.createDirectories(temp.resolve("ascii-tmp"));
        Optional<String> mirrorOpt = LaunchPathArgs.resolveCompilerDirectivesOption(coreDir, externalChinese, StandardCharsets.US_ASCII, asciiTemp);
        assertTrue(mirrorOpt.isPresent());
        Path mirrorPath = Path.of(mirrorOpt.get().substring("-XX:CompilerDirectivesFile=".length()));
        assertTrue(mirrorPath.startsWith(asciiTemp));
        assertEquals("[{\"match\":[\"a.b\"]}]", Files.readString(mirrorPath, StandardCharsets.UTF_8));

        Path chineseTemp = Files.createDirectories(temp.resolve("中文临时"));
        Optional<String> skipped = LaunchPathArgs.resolveCompilerDirectivesOption(coreDir, externalChinese, StandardCharsets.US_ASCII, chineseTemp);
        assertTrue(skipped.isEmpty());
    }

    @Test
    void parsesSavedGameDirTextWithBomWhitespaceAndQuotes() {
        assertEquals(Optional.of("D:\\我的游戏\\Starsector"),
                LaunchPathArgs.parseSavedGameDir("\ufeff\r\n  \"D:\\我的游戏\\Starsector\"  \r\n"));
        assertEquals(Optional.of("E:\\"), LaunchPathArgs.parseSavedGameDir("E:\\"));
        assertTrue(LaunchPathArgs.parseSavedGameDir("\ufeff \r\n \"\" \n").isEmpty());
    }

    @Test
    void redirectsUnencodableArgFileToTempDirectory() {
        Path coreDir = temp.resolve("game/starsector-core");
        Path chineseCache = temp.resolve("独立中文目录/work/cache");
        Path asciiTemp = temp.resolve("ascii-tmp");

        Path dest = LaunchPathArgs.resolveArgFileDestination(
                coreDir, chineseCache, "launch.argfile", StandardCharsets.US_ASCII, asciiTemp);
        assertTrue(dest.startsWith(asciiTemp.toAbsolutePath().normalize()));
        assertTrue(dest.getFileName().toString().endsWith("-launch.argfile"));

        Path standardCache = temp.resolve("我的游戏/Starsector/ssoptimizer/work/cache");
        Path standardCore = temp.resolve("我的游戏/Starsector/starsector-core");
        Path standardDest = LaunchPathArgs.resolveArgFileDestination(
                standardCore, standardCache, "launch.argfile", StandardCharsets.US_ASCII, asciiTemp);
        assertEquals(standardCache.toAbsolutePath().normalize().resolve("launch.argfile"), standardDest);
    }

}
