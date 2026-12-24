package ssoptimizer.standalone.launch;

import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

final class GameProcess {
    private static final List<String> LAUNCHER_JVM_MEMORY_ARGS = List.of("-Xms128m", "-Xmx512m", "-Xss2048k");
    private static final List<String> DIRECT_LAUNCH_PROPERTIES = List.of("launchDirect", "startRes", "startFS", "startSound");
    private static final List<String> ADD_OPENS_PACKAGES = List.of(
            "java.base/java.lang", "java.base/java.lang.invoke", "java.base/java.lang.reflect",
            "java.base/java.lang.ref", "java.base/java.io", "java.base/java.nio", "java.base/java.text",
            "java.base/java.util", "java.base/java.util.concurrent", "java.base/java.util.concurrent.atomic",
            "java.base/java.util.concurrent.locks", "java.base/sun.nio.ch", "java.base/jdk.internal.ref",
            "java.desktop/java.awt", "java.desktop/java.awt.font"
    );
    private static final List<String> ADD_EXPORTS_PACKAGES = List.of(
            "java.base/jdk.internal.misc", "java.base/jdk.internal.ref", "java.base/sun.nio.ch"
    );

    private GameProcess() {}

    static int launchLauncher(GameInstall game, Path home, Path work, Path launcherPlan, Path handoffFile,
                              List<String> gameArguments, RuntimeLibraryManifest manifest) throws Exception {
        Objects.requireNonNull(handoffFile, "handoffFile");
        try (var log = GameProcessLog.open(game.root())) {
            try {
                return launch(game, home, work, launcherPlan, handoffFile, null, LaunchHandoff.STAGE_LAUNCHER,
                        "launch-launcher.argfile", gameArguments, manifest, log);
            } catch (Exception failure) {
                log.failure(failure);
                throw failure;
            }
        }
    }

    static int launchUnified(GameInstall game, Path home, Path work, Path gamePlan, Path handoffFile,
                             List<String> gameArguments, RuntimeLibraryManifest manifest) throws Exception {
        Objects.requireNonNull(handoffFile, "handoffFile");
        try (var log = GameProcessLog.open(game.root())) {
            try {
                return launch(game, home, work, gamePlan, handoffFile, null, LaunchHandoff.STAGE_UNIFIED,
                        "launch.argfile", gameArguments, manifest, log);
            } catch (Exception failure) {
                log.failure(failure);
                throw failure;
            }
        }
    }

    static int launchGame(GameInstall game, Path home, Path work, Path gamePlan, Path handoffFile,
                          LaunchHandoff handoff, List<String> gameArguments, RuntimeLibraryManifest manifest) throws Exception {
        try (var log = GameProcessLog.open(game.root())) {
            try {
                return launch(game, home, work, gamePlan, handoffFile, handoff, LaunchHandoff.STAGE_GAME,
                        "launch.argfile", gameArguments, manifest, log);
            } catch (Exception failure) {
                log.failure(failure);
                throw failure;
            }
        }
    }

    private static int launch(GameInstall game, Path home, Path work, Path plan, Path handoffFile,
                              LaunchHandoff handoff, String stage, String argFileName,
                              List<String> gameArguments, RuntimeLibraryManifest manifest, GameProcessLog log) throws Exception {
        Path agent = home.resolve("agent.jar");
        TargetBundle target = ArchiveProfile.resolveTarget(home, game);
        var settings = JvmSettings.read(game, work);
        var platform = PlatformFiles.inspect(game, home);
        var cp = new ArrayList<Path>();
        if (manifest != null) {
            cp.addAll(manifest.resolveLibJars(home));
        } else {
            for (Path jar : GameInstall.jars(home.resolve("lib"))) {
                String jarName = jar.getFileName().toString();
                if (target.host() != null && jarName.startsWith("sso-host-standalone")) {
                    System.getLogger(GameProcess.class.getName()).log(
                            System.Logger.Level.WARNING,
                            "检测到旧版残留宿主归档并已跳过（建议删除）：{0}",
                            jar
                    );
                    continue;
                }
                cp.add(jar);
            }
        }
        if (target.host() != null) {
            cp.add(target.host());
        }
        cp.add(agent);

        Path java = Path.of(System.getProperty("java.home"), "bin", platform.id().equals("windows") ? "java.exe" : "java");
        Path cache = work.resolve("cache");
        boolean launcherStage = LaunchHandoff.STAGE_LAUNCHER.equals(stage);
        boolean unifiedStage = LaunchHandoff.STAGE_UNIFIED.equals(stage);

        var jvmArgs = baseJvmArgs(home, cache);
        if (launcherStage) {
            jvmArgs.addAll(LAUNCHER_JVM_MEMORY_ARGS);
            for (String arg : settings.vm()) {
                if (isLauncherSafeVmArg(arg)) {
                    jvmArgs.add(arg);
                }
            }
            for (String key : System.getProperties().stringPropertyNames().stream().sorted().toList()) {
                if (JvmSettings.gameOption(key) && isLauncherSafeSystemProperty(key)) {
                    jvmArgs.add("-D" + key + "=" + System.getProperty(key));
                }
            }
            jvmArgs.add("-Dssoptimizer.window.undecorated=true");
        } else {
            jvmArgs.addAll(settings.vm());
            for (String key : System.getProperties().stringPropertyNames().stream().sorted().toList()) {
                if (JvmSettings.gameOption(key)) {
                    jvmArgs.add("-D" + key + "=" + System.getProperty(key));
                }
            }
            if (handoff != null && handoff.action() == LaunchHandoff.Action.LAUNCH) {
                applyHandoffProperties(jvmArgs, handoff);
            } else if (!unifiedStage) {
                appendInheritedDirectLaunchProperties(jvmArgs);
            }
        }

        if (!hasSystemProperty(jvmArgs, "ssoptimizer.config.file")) {
            jvmArgs.add("-Dssoptimizer.config.file=" + work.resolve("ssoptimizer.json"));
        }
        for (String name : List.of("saves", "screenshots", "mods", "logs")) {
            jvmArgs.add("-Dcom.fs.starfarer.settings.paths." + name + "=" + game.root().resolve(name));
        }
        jvmArgs.addAll(platform.arguments());
        String errorLogDir = LaunchPathArgs.preferAsciiRelative(game.core(), game.root().resolve("logs"));
        jvmArgs.add("-XX:ErrorFile=" + errorLogDir.replace("%", "%%") + File.separator + "hs_err_pid%p.log");
        jvmArgs.add("-XX:-CreateCoredumpOnCrash");
        jvmArgs.add("-Dssoptimizer.standalone.game=" + game.root());
        jvmArgs.add("-Dssoptimizer.standalone.home=" + home);
        jvmArgs.add("-Dssoptimizer.standalone.plan=" + plan);
        jvmArgs.add("-D" + LaunchHandoff.STAGE_PROPERTY + "=" + stage);
        if (handoffFile != null) {
            jvmArgs.add("-D" + LaunchHandoff.HANDOFF_PROPERTY + "=" + handoffFile.toAbsolutePath().normalize());
        }
        jvmArgs.add("-cp");
        jvmArgs.add(cp.stream()
                .map(jar -> LaunchPathArgs.preferAsciiRelative(game.core(), jar))
                .collect(Collectors.joining(File.pathSeparator)));

        Charset nativeCharset = LaunchPathArgs.resolveNativeCharset();
        Path fallbackTempDir = LaunchPathArgs.defaultTempDir();
        var tailTokens = new ArrayList<String>();
        tailTokens.add("com.gtnewhorizons.retrofuturabootstrap.Main");
        tailTokens.add("--gameDir");
        tailTokens.add(LaunchPathArgs.preferAsciiRelative(game.core(), work));
        tailTokens.add("--tweakClass");
        tailTokens.add("ssoptimizer.standalone.host.StandaloneTweaker");
        tailTokens.add("--");
        tailTokens.addAll(settings.game());
        tailTokens.addAll(gameArguments);

        int reservedChars = java.toString().length() + 3 + LaunchPathArgs.estimateCommandLength(tailTokens);
        int directBudget = Math.max(0, LaunchPathArgs.SAFE_DIRECT_COMMAND_CHARS - reservedChars);

        var command = new ArrayList<String>();
        command.add(java.toString());
        command.addAll(LaunchPathArgs.buildJavaCommandArgs(
                jvmArgs,
                argFileName,
                nativeCharset,
                directBudget,
                (fileName, args, charset) -> LaunchPathArgs.preferAsciiRelative(
                        game.core(),
                        writeArgFile(game.core(), cache, fileName, args, charset, fallbackTempDir)
                )
        ));
        command.addAll(tailTokens);

        ProcessBuilder builder = new ProcessBuilder(command).directory(game.core().toFile());
        boolean windows = platform.id().equals("windows");
        var env = builder.environment();
        if (!windows) {
            env.putIfAbsent("mesa_glthread", "false");
            env.putIfAbsent("__GL_THREADED_OPTIMIZATIONS", "0");
        }
        String libVar = windows
                ? env.keySet().stream().filter("PATH"::equalsIgnoreCase).findFirst().orElse("PATH")
                : "LD_LIBRARY_PATH";
        String current = env.get(libVar);
        env.put(libVar, platform.optimizerNative() + File.pathSeparator + platform.gameNative()
                + (current == null || current.isBlank() ? "" : File.pathSeparator + current));
        log.message(stage + " | " + java + " | " + game.profile() + " | " + platform.id() + " | " + work);
        return log.run(builder);
    }

    private static List<String> baseJvmArgs(Path home, Path cache) {
        var jvmArgs = new ArrayList<>(List.of(
                "--enable-native-access=ALL-UNNAMED",
                "-Dfile.encoding=UTF-8",
                "-Dstdout.encoding=UTF-8",
                "-Dstderr.encoding=UTF-8",
                "-Djava.system.class.loader=com.gtnewhorizons.retrofuturabootstrap.RfbSystemClassLoader",
                "-Dlog4j2.configurationFile=classpath:standalone-log4j2.xml",
                "-Dmixin.env.compatLevel=JAVA_17",
                // 与原版 Starsector 0.98.5 一致启用动态 agent 自加载能力，避免使用 JDK Attach API 的模组报错。
                "-Djdk.attach.allowAttachSelf=true",
                "-XX:+EnableDynamicAgentLoading",
                // 与原版 Starsector 一致默认关闭字节码校验（位于用户 jvm.args 之前，允许用户通过 -Xverify:all 覆盖）。
                "-XX:+UnlockDiagnosticVMOptions",
                "-XX:-BytecodeVerificationLocal",
                "-XX:-BytecodeVerificationRemote"
        ));
        for (String pkg : ADD_OPENS_PACKAGES) {
            jvmArgs.add("--add-opens=" + pkg + "=ALL-UNNAMED");
        }
        for (String pkg : ADD_EXPORTS_PACKAGES) {
            jvmArgs.add("--add-exports=" + pkg + "=ALL-UNNAMED");
        }
        Map<String, Path> defaultDirs = new LinkedHashMap<>();
        defaultDirs.put("ssoptimizer.font.ttf.dir", home.resolve("fonts"));
        defaultDirs.put("ssoptimizer.fontcache.dir", cache.resolve("fonts"));
        defaultDirs.put("ssoptimizer.bctexcache.dir", cache.resolve("textures-bc"));
        defaultDirs.put("ssoptimizer.scriptcache.dir", cache.resolve("scripts/janino"));
        for (var entry : defaultDirs.entrySet()) {
            jvmArgs.add("-D" + entry.getKey() + "=" + entry.getValue());
        }
        return jvmArgs;
    }

    static boolean isLauncherSafeVmArg(String rawArg) {
        String arg = rawArg.trim();
        if (!arg.startsWith("-D") || arg.length() <= 2) {
            return false;
        }
        int eq = arg.indexOf('=');
        String key = eq >= 0 ? arg.substring(2, eq) : arg.substring(2);
        return isLauncherSafeSystemProperty(key);
    }

    private static boolean isLauncherSafeSystemProperty(String key) {
        return !key.isEmpty()
                && !key.startsWith("ssoptimizer.standalone.")
                && !key.startsWith("ssoptimizer.window.")
                && !key.startsWith("ssoptimizer.debug.")
                && !key.startsWith("ssoptimizer.launcher.autostart")
                && !DIRECT_LAUNCH_PROPERTIES.contains(key);
    }

    private static void appendInheritedDirectLaunchProperties(List<String> jvmArgs) {
        for (String key : DIRECT_LAUNCH_PROPERTIES) {
            String value = System.getProperty(key);
            if (value == null) {
                continue;
            }
            String trimmed = value.trim();
            if (key.equals("launchDirect") && trimmed.isEmpty()) {
                jvmArgs.add("-DlaunchDirect=true");
            } else if (!trimmed.isEmpty()) {
                jvmArgs.add("-D" + key + "=" + trimmed);
            }
        }
    }

    private static void applyHandoffProperties(List<String> jvmArgs, LaunchHandoff handoff) {
        replaceSystemProperty(jvmArgs, "launchDirect", "true");
        replaceSystemProperty(jvmArgs, "startRes", handoff.width() + "x" + handoff.height());
        replaceSystemProperty(jvmArgs, "startFS", Boolean.toString(handoff.fullscreen()));
        replaceSystemProperty(jvmArgs, "startSound", Boolean.toString(handoff.sound()));
        replaceSystemProperty(jvmArgs, "ssoptimizer.window.width", Integer.toString(handoff.width()));
        replaceSystemProperty(jvmArgs, "ssoptimizer.window.height", Integer.toString(handoff.height()));
        replaceSystemProperty(jvmArgs, "ssoptimizer.window.fullscreen", Boolean.toString(handoff.fullscreen()));
        replaceSystemProperty(jvmArgs, "ssoptimizer.window.aaSamples", Integer.toString(handoff.aaSamples()));
        replaceSystemProperty(jvmArgs, "ssoptimizer.window.screenScale", Double.toString(handoff.screenScale()));
        removeSystemProperty(jvmArgs, "ssoptimizer.window.undecorated");
    }

    private static void removeSystemProperty(List<String> jvmArgs, String key) {
        String exact = "-D" + key;
        String prefix = exact + "=";
        jvmArgs.removeIf(arg -> {
            String trimmed = arg.trim();
            return trimmed.equals(exact) || trimmed.startsWith(prefix);
        });
    }

    private static void replaceSystemProperty(List<String> jvmArgs, String key, String value) {
        String exact = "-D" + key;
        String prefix = exact + "=";
        jvmArgs.removeIf(arg -> {
            String trimmed = arg.trim();
            return trimmed.equals(exact) || trimmed.startsWith(prefix);
        });
        jvmArgs.add(prefix + value);
    }

    private static boolean hasSystemProperty(List<String> jvmArgs, String key) {
        String exact = "-D" + key;
        String prefix = exact + "=";
        for (String arg : jvmArgs) {
            String trimmed = arg.trim();
            if (trimmed.equals(exact) || trimmed.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static Path writeArgFile(Path gameCore, Path cacheDir, String fileName, List<String> args,
                                     Charset charset, Path fallbackTempDir) throws IOException {
        Path dest = LaunchPathArgs.resolveArgFileDestination(gameCore, cacheDir, fileName, charset, fallbackTempDir);
        Path parent = dest.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        StringBuilder content = new StringBuilder();
        for (String arg : args) {
            content.append(quoteArgFileToken(arg)).append('\n');
        }
        AtomicFileWriter.write(dest, content.toString().getBytes(charset), false);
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
