package ssoptimizer.standalone.launch;

import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;
import ssoptimizer.standalone.mods.ModCatalog;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;

public final class LaunchFiles {
    private LaunchFiles() {}

    static Path prepare(GameInstall game, Path home, Path work, boolean enableOptimizer) throws IOException {
        Path modsDir = game.root().resolve("mods");
        List<String> enabled = ModCatalog.enabledIds(modsDir);
        var selection = ModCatalog.selection(modsDir, enabled);
        return writePlan(game, home, work, enableOptimizer, selection, "launch.properties");
    }

    static Path prepareLauncher(GameInstall game, Path home, Path work, boolean enableOptimizer) throws IOException {
        var emptySelection = new ModCatalog.Selection(List.of(), List.of(), List.of());
        return writePlan(game, home, work, enableOptimizer, emptySelection, "launch-launcher.properties");
    }

    private static Path writePlan(GameInstall game, Path home, Path work, boolean enableOptimizer,
                                  ModCatalog.Selection selection, String fileName) throws IOException {
        TargetBundle target = ArchiveProfile.resolveTarget(home, game);
        if (enableOptimizer && !Files.isRegularFile(target.payload())) {
            throw new IOException("缺少优化载荷归档：" + target.payload() + "；请重新部署 SSOptimizer 或传入 --no-sso");
        }
        List<Path> libs = game.libraries(home);
        Path cache = Files.createDirectories(work.resolve("cache"));
        Map<Path, Path> archives = ArchiveProfile.mounts(home, cache, game, target, selection.archives(), libs);

        Properties plan = new Properties();
        plan.setProperty("profile", game.profile());
        plan.setProperty("namespace", ArchiveProfile.NAMESPACE);
        plan.setProperty("cache.dir", cache.resolve("dev").toString());
        if (target.mapping() != null) {
            plan.setProperty("mapping", target.mapping().toString());
        }
        if (enableOptimizer) {
            plan.setProperty("payload", target.payload().toString());
        }

        List<Path> preparedGame = new ArrayList<>();
        for (Path path : game.gameJars()) {
            plan.setProperty("game.source." + preparedGame.size(), path.toString());
            preparedGame.add(archives.get(path));
        }
        paths(plan, "game", preparedGame);
        paths(plan, "library", libs);

        var preparedMods = new ArrayList<Path>();
        for (var mod : selection.archives()) {
            plan.setProperty("mod.source." + preparedMods.size(), mod.path().toString());
            plan.setProperty("mod.root." + preparedMods.size(), mod.modRoot().toString());
            if (!mod.declaredPath().equals(mod.path())) {
                plan.setProperty("mod.declared." + preparedMods.size(), mod.declaredPath().toString());
            }
            preparedMods.add(archives.get(mod.path()));
        }
        paths(plan, "mod", preparedMods);

        plan.setProperty("plugin.count", Integer.toString(selection.plugins().size()));
        for (int i = 0; i < selection.plugins().size(); i++) {
            plan.setProperty("plugin." + i, selection.plugins().get(i));
        }

        plan.setProperty("enabled.mods.count", Integer.toString(selection.enabledIds().size()));
        for (int i = 0; i < selection.enabledIds().size(); i++) {
            plan.setProperty("enabled.mods." + i, selection.enabledIds().get(i));
        }

        Path dest = cache.resolve(fileName);
        AtomicFileWriter.write(dest, false, tmp -> {
            try (var out = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                plan.store(out, null);
            }
        });
        System.out.printf("[Standalone] %s (%s)；游戏归档 %s，模组归档 %s。启动清单：%s%n",
                game.profile(), ArchiveProfile.FLAVOR, plan.getProperty("game.count"), plan.getProperty("mod.count"), dest);
        return dest;
    }

    private static void paths(Properties p, String key, List<Path> paths) {
        p.setProperty(key + ".count", Integer.toString(paths.size()));
        for (int i = 0; i < paths.size(); i++) p.setProperty(key + "." + i, paths.get(i).toString());
    }
}
