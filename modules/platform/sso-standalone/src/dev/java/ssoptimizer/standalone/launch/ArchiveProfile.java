package ssoptimizer.standalone.launch;

import github.kasuminova.ssoptimizer.standalone.remap.ArchivePreparation;
import org.jspecify.annotations.Nullable;
import ssoptimizer.standalone.mods.ModCatalog;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

final class ArchiveProfile {

    static final String FLAVOR    = "dev";
    static final String NAMESPACE = "named";

    private ArchiveProfile() {
    }

    static TargetBundle resolveTarget(Path home, GameInstall game) throws IOException {
        return TargetResolver.resolveDev(home, game.profile());
    }

    static Map<Path, Path> mounts(Path home, Path cache, GameInstall game, TargetBundle target,
                                  List<ModCatalog.Archive> mods, List<Path> libraries,
                                  @Nullable RuntimeLibraryManifest manifest)
            throws IOException {
        var hierarchy = new ArrayList<>(libraries);
        List<Path> libJars = manifest != null ? manifest.resolveLibJars(home) : GameInstall.jars(home.resolve("lib"));
        for (Path jar : libJars) {
            String name = jar.getFileName().toString().toLowerCase(Locale.ROOT);
            if ((name.startsWith("lwjgl") || name.startsWith("lwjgly")) && !name.contains("-natives-")) {
                hierarchy.add(jar);
            }
        }
        var named = new HashSet<Path>();
        for (var mod : mods) {
            if (mod.named()) {
                named.add(mod.path());
            }
        }
        var inputs = mods.stream().map(ModCatalog.Archive::path).toList();
        return ArchivePreparation.prepare(cache.resolve("dev"), Objects.requireNonNull(target.mapping(), "dev target mapping"),
                game.gameJars(), inputs, hierarchy, named);
    }

}
