package ssoptimizer.standalone.launch;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

public final class Main {
    private static final String USAGE = "用法：launch|prepare|config --home <启动器目录> [--game <游戏目录>] [--no-sso] [--direct] [-- <游戏参数>]";
    private static final int MAX_LAUNCHER_RESTARTS = 16;
    private static final int MAX_UNACTIVATED_RETRIES = 8;

    private Main() {}

    public static void main(String[] args) {
        try { System.exit(run(args)); }
        catch (Exception e) {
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
        if (!Set.of("launch", "prepare", "config").contains(command)) throw new IllegalArgumentException(USAGE);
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
        if (!options.containsKey("--home")) throw new IllegalArgumentException(USAGE);
        Path home = Path.of(options.get("--home")).toAbsolutePath().normalize();
        Path gameDir = options.containsKey("--game")
                ? Path.of(options.get("--game"))
                : home.getParent();
        if (gameDir == null) throw new IllegalArgumentException(USAGE);
        GameInstall game = GameInstall.inspect(gameDir.toRealPath());
        Path work = Files.createDirectories(home.resolve("work"));
        if (command.equals("config")) {
            System.out.println("游戏 JVM 参数：" + JvmSettings.configure(game, work));
            return 0;
        }
        if (command.equals("prepare")) {
            LaunchFiles.prepare(game, home, work, enableOptimizer);
            return 0;
        }

        Path cache = Files.createDirectories(work.resolve("cache"));
        Path handoffFile = cache.resolve(LaunchHandoff.DEFAULT_FILE_NAME);
        if (direct || isDirectSystemPropertyEnabled()) {
            Path plan = LaunchFiles.prepare(game, home, work, enableOptimizer);
            LaunchHandoff.clear(handoffFile);
            return GameProcess.launchGame(game, home, work, plan, handoffFile, null, tail);
        }
        return runUnifiedLaunch(game, home, work, handoffFile, enableOptimizer, tail);
    }

    private static int runUnifiedLaunch(GameInstall game, Path home, Path work, Path handoffFile,
                                        boolean enableOptimizer, List<String> gameArguments) throws Exception {
        int consecutiveRestarts = 0;
        int unactivatedRetries = 0;
        while (true) {
            Path unifiedPlan = LaunchFiles.prepare(game, home, work, enableOptimizer);
            LaunchHandoff.clear(handoffFile);
            int exitCode = GameProcess.launchUnified(game, home, work, unifiedPlan, handoffFile, gameArguments);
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
                    Path gamePlan = LaunchFiles.prepare(game, home, work, enableOptimizer);
                    LaunchHandoff.clear(handoffFile);
                    int gameExit = GameProcess.launchGame(game, home, work, gamePlan, handoffFile, handoff, gameArguments);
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
