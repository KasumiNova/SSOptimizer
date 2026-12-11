package ssoptimizer.standalone.host;

import github.kasuminova.ssoptimizer.standalone.remap.ArchivePreparation;
import github.kasuminova.ssoptimizer.standalone.remap.reflect.ReflectionNames;
import net.minecraft.launchwrapper.LaunchClassLoader;

import java.io.IOException;
import java.net.URL;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

final class FlavorHost {
    static final String NAMESPACE = "named";
    static final String SYSTEM_PACKAGE = "github.kasuminova.ssoptimizer.standalone.remap.reflect.";
    private static final Set<URL> MOD_URLS = ConcurrentHashMap.newKeySet();

    private FlavorHost() {}

    static void initialize(LaunchPlan plan, LaunchClassLoader loader) throws IOException {
        System.setProperty("ssoptimizer.standalone.namespace", NAMESPACE);
        NamedLoaderUrls.install(plan, loader);
        MOD_URLS.clear();
        for (Path path : plan.mods) MOD_URLS.add(path.toUri().toURL());
        ArchiveClassPath.mount(loader, plan.archives, Set.of(), plan.origins, MOD_URLS::contains, NamedLoaderUrls::rewrite);
        loader.addClassLoaderExclusion(SYSTEM_PACKAGE);
        Path home = Path.of(System.getProperty("ssoptimizer.standalone.home"));
        ReflectionNames.initialize(home.resolve("mappings/game-full.tiny.gz"), plan.game, loader, plan.origins);
    }

    static Path prepareDynamicMod(LaunchPlan plan, Path source, LaunchClassLoader loader) throws IOException {
        Path home = Path.of(System.getProperty("ssoptimizer.standalone.home"));
        Path cacheDir = plan.cacheDir != null ? plan.cacheDir : home.resolve("work/cache/dev");
        var hierarchy = new ArrayList<>(plan.libraries);
        Path gameCore = plan.gameSources.getFirst().getParent();
        if (gameCore != null) {
            hierarchy.add(gameCore.resolve("lwjgl.jar"));
            hierarchy.add(gameCore.resolve("lwjgl_util.jar"));
        }
        Path mounted = ArchivePreparation.prepareSingleMod(cacheDir, home.resolve("mappings/game-full.tiny.gz"),
                plan.gameSources, source, plan.modSources, hierarchy);
        plan.registerDynamicMod(source, mounted);
        NamedLoaderUrls.register(source.toRealPath(), mounted.toRealPath());
        MOD_URLS.add(mounted.toUri().toURL());
        ArchiveClassPath.mount(loader, List.of(mounted), Set.of(), plan.origins, MOD_URLS::contains, NamedLoaderUrls::rewrite);
        return mounted;
    }
}
