package ssoptimizer.standalone.launch;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

public final class Main {

    private static final String USAGE = "用法：launch|prepare|config --home <启动器目录> [--game <游戏目录>] [--no-sso] [--direct] [-- <游戏参数>]";

    private static final int MAX_LAUNCHER_RESTARTS   = 16;
    private static final int MAX_UNACTIVATED_RETRIES = 8;

    private static final int INCOMPATIBLE_GAME_BUILD_EXIT_CODE = 3;

    private Main() {
    }

    public static void main(String[] args) {
        try {
            System.exit(run(args));
        } catch (Exception e) {
            System.err.println("[Standalone] " + e.getMessage());
            e.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static int run(String[] argv) throws Exception {
        if (argv.length == 0 || List.of("--help", "-h", "help").contains(argv[0])) {
            System.out.println(USAGE);
            return argv.length == 0 ? 2 : 0;
        }
        String command = argv[0];
        if (!Set.of("launch", "prepare", "config").contains(command)) {
            throw new IllegalArgumentException(USAGE);
        }
        var options = new HashMap<String, String>();
        var tail = new ArrayList<String>();
        boolean enableOptimizer = !Boolean.getBoolean("ssoptimizer.disabled");
        boolean direct = false;
        for (int i = 1; i < argv.length; i++) {
            String arg = argv[i];
            if (arg.equals("--") && command.equals("launch")) {
                tail.addAll(List.of(argv).subList(i + 1, argv.length));
                break;
            }
            if (arg.equals("--no-sso")) {
                enableOptimizer = false;
                continue;
            }
            if (arg.equals("--direct")) {
                direct = true;
                continue;
            }
            if (!Set.of("--game", "--home").contains(arg) || ++i >= argv.length) {
                throw new IllegalArgumentException(USAGE);
            }
            options.put(arg, argv[i]);
        }
        String homeOption = options.get("--home");
        if (homeOption == null) {
            throw new IllegalArgumentException(USAGE);
        }
        Path home = Path.of(homeOption).toAbsolutePath().normalize();
        GameDirChoice gameDirChoice = resolveGameDir(home, options.get("--game"));
        Path chosenDir = gameDirChoice.dir();
        if (chosenDir == null) {
            throw new IllegalArgumentException(USAGE);
        }
        Path realGameDir;
        try {
            realGameDir = chosenDir.toRealPath();
        } catch (IOException e) {
            if (gameDirChoice.savedFile() != null) {
                throw new IOException("游戏目录配置无效或目录不存在（" + gameDirChoice.savedFile()
                        + " -> " + chosenDir + "），请修改或删除该文件后重新选择游戏目录", e);
            }
            throw e;
        }
        GameInstall game = GameInstall.inspect(realGameDir);
        int compatibilityExit = checkGameBuildCompatibility(game, command, enableOptimizer);
        if (compatibilityExit != 0) {
            return compatibilityExit;
        }
        Path work = Files.createDirectories(home.resolve("work"));
        RuntimeLibraryManifest manifest = RuntimeLibraryManifest.loadFromAgentClassLoader().orElse(null);
        if (manifest != null) {
            manifest.cleanupStaleJars(home);
        }
        if (command.equals("config")) {
            TargetBundle target = ArchiveProfile.resolveTarget(home, game);
            System.out.println("游戏 JVM 参数：" + JvmSettings.configure(game, work, target));
            return 0;
        }
        if (command.equals("prepare")) {
            LaunchFiles.prepare(game, home, work, enableOptimizer, manifest);
            return 0;
        }

        Path cache = Files.createDirectories(work.resolve("cache"));
        Path handoffFile = cache.resolve(LaunchHandoff.DEFAULT_FILE_NAME);
        if (direct || isDirectSystemPropertyEnabled()) {
            Path plan = LaunchFiles.prepare(game, home, work, enableOptimizer, manifest);
            LaunchHandoff.clear(handoffFile);
            return GameProcess.launchGame(game, home, work, plan, handoffFile, null, tail, manifest);
        }
        return runUnifiedLaunch(game, home, work, handoffFile, enableOptimizer, tail, manifest);
    }

    private record GameDirChoice(
            @Nullable Path dir,
            @Nullable Path savedFile
    ) {
    }

    private static GameDirChoice resolveGameDir(Path home, @Nullable String explicitGameOption) throws IOException {
        if (explicitGameOption != null && !explicitGameOption.isBlank()) {
            return new GameDirChoice(Path.of(explicitGameOption), null);
        }
        Path parent = home.getParent();
        if (parent != null && isGameDirCandidate(parent)) {
            return new GameDirChoice(parent, null);
        }
        Path savedPathFile = home.resolve("work").resolve("game-dir.txt");
        if (Files.isRegularFile(savedPathFile)) {
            String content;
            try {
                content = Files.readString(savedPathFile, StandardCharsets.UTF_8);
            } catch (MalformedInputException e) {
                throw new IOException("无法按 UTF-8 读取游戏目录记录文件，请将其保存为 UTF-8 或删除后重新选择：" + savedPathFile, e);
            }
            String parsed = LaunchPathArgs.parseSavedGameDir(content)
                    .orElseThrow(() -> new IOException("游戏目录记录文件为空，请删除该文件后重新选择游戏目录：" + savedPathFile));
            return new GameDirChoice(Path.of(parsed), savedPathFile);
        }
        return new GameDirChoice(parent, null);
    }

    private static boolean isGameDirCandidate(Path dir) {
        return Files.isRegularFile(dir.resolve("starsector-core").resolve("data").resolve("config").resolve("settings.json"))
                || Files.isRegularFile(dir.resolve("data").resolve("config").resolve("settings.json"));
    }

    private static int runUnifiedLaunch(GameInstall game, Path home, Path work, Path handoffFile,
                                        boolean enableOptimizer, List<String> gameArguments,
                                        @Nullable RuntimeLibraryManifest manifest)
            throws Exception {
        int consecutiveRestarts = 0;
        int unactivatedRetries = 0;
        while (true) {
            Path unifiedPlan = LaunchFiles.prepare(game, home, work, enableOptimizer, manifest);
            LaunchHandoff.clear(handoffFile);
            int exitCode = GameProcess.launchUnified(game, home, work, unifiedPlan, handoffFile, gameArguments, manifest);
            if (exitCode != 0) {
                return exitCode;
            }
            LaunchHandoff handoff = LaunchHandoff.read(handoffFile);
            switch (handoff.action()) {
                case EXIT -> {
                    return 0;
                }
                case RESTART -> {
                    consecutiveRestarts++;
                    if (consecutiveRestarts > MAX_LAUNCHER_RESTARTS) {
                        throw new IllegalStateException("启动器连续重启超过上限（" + MAX_LAUNCHER_RESTARTS + " 次），已中止启动");
                    }
                    System.out.println("[Standalone] 启动器请求重启（第 " + consecutiveRestarts + " 次）");
                }
                case UNACTIVATED -> {
                    unactivatedRetries++;
                    if (unactivatedRetries > MAX_UNACTIVATED_RETRIES) {
                        throw new IllegalStateException("游戏连续返回未激活状态超过上限（" + MAX_UNACTIVATED_RETRIES + " 次），已中止启动");
                    }
                    System.out.println("[Standalone] 游戏未激活，返回启动器激活界面（第 " + unactivatedRetries + " 次）");
                }
                case LAUNCH -> {
                    consecutiveRestarts = 0;
                    System.out.println("[Standalone] 检测到启用模组列表变化，重启游戏进程以重新挂载模组归档");
                    Path gamePlan = LaunchFiles.prepare(game, home, work, enableOptimizer, manifest);
                    LaunchHandoff.clear(handoffFile);
                    int gameExit = GameProcess.launchGame(game, home, work, gamePlan, handoffFile, handoff, gameArguments, manifest);
                    if (gameExit != 0) {
                        return gameExit;
                    }
                    LaunchHandoff postGame = LaunchHandoff.read(handoffFile);
                    if (postGame.action() == LaunchHandoff.Action.UNACTIVATED) {
                        unactivatedRetries++;
                        if (unactivatedRetries > MAX_UNACTIVATED_RETRIES) {
                            throw new IllegalStateException("游戏连续返回未激活状态超过上限（" + MAX_UNACTIVATED_RETRIES + " 次），已中止启动");
                        }
                        System.out.println("[Standalone] 游戏未激活，返回启动器激活界面（第 " + unactivatedRetries + " 次）");
                    } else {
                        return 0;
                    }
                }
            }
        }
    }

    private static int checkGameBuildCompatibility(GameInstall game, String command, boolean enableOptimizer) {
        if ("config".equals(command)) {
            return 0;
        }
        GameBuildCheck.Result result = GameBuildCheck.inspect(game);
        switch (result) {
            case GameBuildCheck.Compatible compatible -> {
                if (!compatible.leftoverArtifacts().isEmpty()) {
                    System.out.println("[Standalone] 检测到游戏目录存在旧版优化测试版残留文件（核心 JAR 正常，不影响启动，可按需清理）："
                            + String.join(", ", compatible.leftoverArtifacts()));
                }
                return 0;
            }
            case GameBuildCheck.IncompatibleOptimizationEdition issue -> {
                if (!enableOptimizer) {
                    System.out.println("[Standalone] 检测到优化测试版游戏本体，当前已指定 --no-sso，按原版模式继续启动。");
                    return 0;
                }
                String report = GameBuildCheck.formatConsoleReport(issue);
                System.err.println(report);
                if ("launch".equals(command)) {
                    try {
                        Path logFile = GameProcessLog.writeDiagnosticReport(game.root(), report);
                        System.err.println("[Standalone] 诊断记录已写入：" + logFile);
                    } catch (IOException e) {
                        System.err.println("[Standalone] 写入不兼容诊断日志失败：" + e.getMessage());
                    }
                    GameBuildCheck.showIncompatibleDialogIfInteractive(issue);
                }
                return INCOMPATIBLE_GAME_BUILD_EXIT_CODE;
            }
        }
    }

    private static boolean isDirectSystemPropertyEnabled() {
        if (Boolean.getBoolean("ssoptimizer.launcher.autostart")) {
            return true;
        }
        String launchDirect = System.getProperty("launchDirect");
        if (launchDirect == null) {
            return false;
        }
        return launchDirect.isBlank() || Boolean.parseBoolean(launchDirect.trim());
    }

}
