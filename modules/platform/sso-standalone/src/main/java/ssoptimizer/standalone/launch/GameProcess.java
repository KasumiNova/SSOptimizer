package ssoptimizer.standalone.launch;

import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

final class GameProcess {
    private GameProcess() {}

    static int launch(GameInstall game, Path home, Path work, Path plan, List<String> gameArguments) throws Exception {
        try (var log = GameProcessLog.open(game.root())) {
            try { return launch(game, home, work, plan, gameArguments, log); }
            catch (Exception failure) { log.failure(failure); throw failure; }
        }
    }

    private static int launch(GameInstall game, Path home, Path work, Path plan, List<String> gameArguments,
                              GameProcessLog log) throws Exception {
        Path agent = home.resolve("agent.jar");
        var settings = JvmSettings.read(game, work);
        var platform = PlatformFiles.inspect(game, home);
        var cp = new ArrayList<>(GameInstall.jars(home.resolve("lib")));
        cp.add(agent);
        cp.add(platform.lwjgl());
        cp.add(platform.lwjglUtil());

        Path java = Path.of(System.getProperty("java.home"), "bin", platform.id().equals("windows") ? "java.exe" : "java");
        var jvmArgs = new ArrayList<>(List.of(
                "--enable-native-access=ALL-UNNAMED",
                "-Dfile.encoding=UTF-8",
                "-Dstdout.encoding=UTF-8",
                "-Dstderr.encoding=UTF-8",
                "-Djava.system.class.loader=com.gtnewhorizons.retrofuturabootstrap.RfbSystemClassLoader",
                "-Dlog4j2.configurationFile=classpath:standalone-log4j2.xml",
                "-Dmixin.env.compatLevel=JAVA_17",
                // 与原版 Starsector 一致默认关闭字节码校验（位于用户 jvm.args 之前，允许用户通过 -Xverify:all 覆盖）。
                "-XX:+UnlockDiagnosticVMOptions",
                "-XX:-BytecodeVerificationLocal",
                "-XX:-BytecodeVerificationRemote"
        ));
        for (String pkg : List.of("java.base/java.lang", "java.base/java.lang.invoke", "java.base/java.lang.reflect",
                "java.base/java.lang.ref", "java.base/java.io", "java.base/java.nio", "java.base/java.text",
                "java.base/java.util", "java.base/java.util.concurrent", "java.base/java.util.concurrent.atomic",
                "java.base/java.util.concurrent.locks", "java.base/sun.nio.ch", "java.base/jdk.internal.ref",
                "java.desktop/java.awt", "java.desktop/java.awt.font")) {
            jvmArgs.add("--add-opens=" + pkg + "=ALL-UNNAMED");
        }
        for (String pkg : List.of("java.base/jdk.internal.misc", "java.base/jdk.internal.ref", "java.base/sun.nio.ch")) {
            jvmArgs.add("--add-exports=" + pkg + "=ALL-UNNAMED");
        }

        // 先注入默认资源与缓存目录，位于用户 jvm.args 和启动器 -D 之前，便于用户覆盖。
        Path cache = work.resolve("cache");
        Map<String, Path> defaultDirs = new LinkedHashMap<>();
        defaultDirs.put("ssoptimizer.font.ttf.dir", home.resolve("fonts"));
        defaultDirs.put("ssoptimizer.fontcache.dir", cache.resolve("fonts"));
        defaultDirs.put("ssoptimizer.texturecache.dir", cache.resolve("textures"));
        defaultDirs.put("ssoptimizer.bctexcache.dir", cache.resolve("textures-bc"));
        defaultDirs.put("ssoptimizer.scriptcache.dir", cache.resolve("scripts/janino"));
        for (var entry : defaultDirs.entrySet()) {
            jvmArgs.add("-D" + entry.getKey() + "=" + entry.getValue());
        }

        jvmArgs.addAll(settings.vm());
        for (String key : System.getProperties().stringPropertyNames().stream().sorted().toList()) {
            if (JvmSettings.gameOption(key)) jvmArgs.add("-D" + key + "=" + System.getProperty(key));
        }
        boolean hasConfigFile = jvmArgs.stream()
                .map(String::trim)
                .anyMatch(arg -> arg.startsWith("-Dssoptimizer.config.file="));
        if (!hasConfigFile) {
            jvmArgs.add("-Dssoptimizer.config.file=" + work.resolve("ssoptimizer.json"));
        }
        String debug = jvmArgs.stream()
                .map(String::trim)
                .filter(arg -> arg.equals("-Dssoptimizer.debug.enabled") || arg.startsWith("-Dssoptimizer.debug.enabled="))
                .reduce((previous, last) -> last).orElse("");
        if (debug.equalsIgnoreCase("-Dssoptimizer.debug.enabled=true")) {
            jvmArgs.add("-Djdk.attach.allowAttachSelf=true");
        }
        for (String name : List.of("saves", "screenshots", "mods", "logs")) {
            jvmArgs.add("-Dcom.fs.starfarer.settings.paths." + name + "=" + game.root().resolve(name));
        }
        jvmArgs.addAll(platform.arguments());
        jvmArgs.add("-XX:ErrorFile=" + game.root().resolve("logs").toString().replace("%", "%%") + File.separator + "hs_err_pid%p.log");
        jvmArgs.add("-XX:-CreateCoredumpOnCrash");
        jvmArgs.add("-Dssoptimizer.standalone.game=" + game.root());
        jvmArgs.add("-Dssoptimizer.standalone.home=" + home);
        jvmArgs.add("-Dssoptimizer.standalone.plan=" + plan);
        jvmArgs.add("-cp");
        jvmArgs.add(cp.stream().map(Path::toString).collect(Collectors.joining(File.pathSeparator)));

        Path argFile = writeArgFile(cache, jvmArgs);
        var command = new ArrayList<String>();
        command.add(java.toString());
        command.add("@" + argFile);
        command.add("com.gtnewhorizons.retrofuturabootstrap.Main");
        command.add("--gameDir");
        command.add(work.toString());
        command.add("--tweakClass");
        command.add("ssoptimizer.standalone.host.StandaloneTweaker");
        command.add("--");
        command.addAll(settings.game());
        command.addAll(gameArguments);

        ProcessBuilder builder = new ProcessBuilder(command).directory(game.core().toFile());
        boolean windows = platform.id().equals("windows");
        var env = builder.environment();
        if (!windows) env.putIfAbsent("mesa_glthread", "false");
        String libVar = windows
                ? env.keySet().stream().filter("PATH"::equalsIgnoreCase).findFirst().orElse("PATH")
                : "LD_LIBRARY_PATH";
        String current = env.get(libVar);
        env.put(libVar, platform.optimizerNative() + File.pathSeparator + platform.gameNative()
                + (current == null || current.isBlank() ? "" : File.pathSeparator + current));
        log.message(java + " | " + game.profile() + " | " + platform.id() + " | " + work);
        return log.run(builder);
    }

    private static Path writeArgFile(Path cacheDir, List<String> args) throws IOException {
        StringBuilder content = new StringBuilder();
        for (String arg : args) {
            content.append(quoteArgFileToken(arg)).append('\n');
        }
        Path dest = cacheDir.resolve("launch.argfile");
        AtomicFileWriter.write(dest, content.toString(), false);
        return dest;
    }

    static String quoteArgFileToken(String arg) {
        StringBuilder out = new StringBuilder(arg.length() + 4);
        out.append('"');
        for (int i = 0; i < arg.length(); i++) {
            char c = arg.charAt(i);
            if (c == '\\' || c == '"') out.append('\\');
            out.append(c);
        }
        out.append('"');
        return out.toString();
    }
}
