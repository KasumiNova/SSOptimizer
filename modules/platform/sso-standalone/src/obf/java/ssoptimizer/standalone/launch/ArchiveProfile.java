package ssoptimizer.standalone.launch;

import org.jspecify.annotations.Nullable;
import ssoptimizer.standalone.mods.ModCatalog;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class ArchiveProfile {

    static final String FLAVOR = "obf", NAMESPACE = "obf";

    private ArchiveProfile() {
    }

    static TargetBundle resolveTarget(Path home, GameInstall game) throws IOException {
        return TargetResolver.resolveObf(home, game.profile());
    }

    static Map<Path, Path> mounts(Path home, Path cache, GameInstall game, TargetBundle target,
                                  List<ModCatalog.Archive> mods, List<Path> libraries,
                                  @Nullable RuntimeLibraryManifest manifest) {
        var originals = new LinkedHashMap<Path, Path>();
        for (Path jar : game.gameJars()) {
            originals.put(jar, jar);
        }
        for (var mod : mods) {
            originals.put(mod.path(), mod.path());
        }
        return originals;
    }

}
