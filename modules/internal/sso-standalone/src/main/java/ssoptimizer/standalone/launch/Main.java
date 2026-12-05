package ssoptimizer.standalone.launch;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

public final class Main {
    private static final String USAGE = "用法：launch|prepare|config --home <启动器目录> [--game <游戏目录>] [--no-sso] [-- <游戏参数>]";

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
        Path plan = LaunchFiles.prepare(game, home, work, enableOptimizer);
        if (!command.equals("launch")) return 0;
        return GameProcess.launch(game, home, work, plan, tail);
    }
}
