package ssoptimizer.standalone.host;

import github.kasuminova.ssoptimizer.standalone.remap.ArchivePreparation;
import github.kasuminova.ssoptimizer.standalone.remap.reflect.ReflectionNames;
import net.minecraft.launchwrapper.LaunchClassLoader;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

final class FlavorHost {
    static final String NAMESPACE = "named";
    static final String SYSTEM_PACKAGE = "github.kasuminova.ssoptimizer.standalone.remap.reflect.";
    private static final Set<URL> MOD_URLS = ConcurrentHashMap.newKeySet();

    private FlavorHost() {}

    static void initialize(LaunchPlan plan, LaunchClassLoader loader, boolean mountModsOnLaunch) throws IOException {
        System.setProperty("ssoptimizer.standalone.namespace", NAMESPACE);
        NamedLoaderUrls.install(plan, loader);
        MOD_URLS.clear();
        for (Path path : plan.mods) MOD_URLS.add(path.toUri().toURL());
        List<Path> initialArchives = mountModsOnLaunch ? plan.archives : plan.coreArchives;
        ArchiveClassPath.mount(loader, initialArchives, Set.of(), plan.origins, MOD_URLS::contains, NamedLoaderUrls::rewrite);
        loader.addClassLoaderExclusion(SYSTEM_PACKAGE);
        if (plan.mapping == null) {
            throw new IOException("启动清单缺少 mapping 路径，无法初始化 dev 模式反射映射");
        }
        ReflectionNames.initialize(plan.mapping, plan.game, loader, plan.origins);
        if (plan.payload == null) return;
        try {
            Class<?> entry = Class.forName(LaunchPlan.PAYLOAD_PACKAGE + "bootstrap.SharedBootstrap", false, loader);
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            MethodHandle memberTranslator = lookup.findStatic(ReflectionNames.class, "memberName",
                    MethodType.methodType(String.class, Class.class, String.class, String.class, boolean.class));
            UnaryOperator<String> classTranslator = ReflectionNames::internalClassName;
            UnaryOperator<String> descriptorTranslator = ReflectionNames::descriptor;
            lookup.findStatic(entry, "installSymbolTranslator",
                            MethodType.methodType(void.class, String.class, UnaryOperator.class, UnaryOperator.class, MethodHandle.class))
                    .invokeExact(NAMESPACE, classTranslator, descriptorTranslator, memberTranslator);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IllegalStateException("无法安装 dev 模式运行期符号翻译服务", failure);
        }
    }

    static void mountModsOnLaunch(LaunchPlan plan, LaunchClassLoader loader) throws IOException {
        if (plan.mods.isEmpty()) return;
        ArchiveClassPath.mount(loader, plan.mods, Set.of(), plan.origins, MOD_URLS::contains, NamedLoaderUrls::rewrite);
    }

    static void mountSandboxMods(LaunchPlan plan, List<Path> resolved,
                                 Consumer<URL> addPublicSource, Consumer<URL> addArchiveUrl) throws IOException {
        if (resolved.isEmpty()) return;
        ArchiveClassPath.mount(addPublicSource, addArchiveUrl, resolved, Set.of(), plan.origins, MOD_URLS::contains, NamedLoaderUrls::rewrite);
    }

    static Path prepareDynamicMod(LaunchPlan plan, Path source, LaunchClassLoader loader, boolean mountOnLaunch) throws IOException {
        Path home = Path.of(System.getProperty("ssoptimizer.standalone.home"));
        Path cacheDir = plan.cacheDir != null ? plan.cacheDir : home.resolve("work/cache/dev");
        var hierarchy = new ArrayList<>(plan.libraries);
        Path libDir = home.resolve("lib");
        if (Files.isDirectory(libDir)) {
            try (Stream<Path> entries = Files.list(libDir)) {
                entries.filter(Files::isRegularFile)
                        .filter(FlavorHost::isLwjglLibraryJar)
                        .sorted()
                        .forEach(hierarchy::add);
            }
        }
        if (plan.mapping == null) {
            throw new IOException("启动清单缺少 mapping 路径，无法动态重映射模组：" + source);
        }
        Path mounted = ArchivePreparation.prepareSingleMod(cacheDir, plan.mapping,
                plan.gameSources, source, plan.modSources, hierarchy);
        plan.registerDynamicMod(source, mounted);
        NamedLoaderUrls.register(source.toRealPath(), mounted.toRealPath());
        MOD_URLS.add(mounted.toUri().toURL());
        if (mountOnLaunch) {
            ArchiveClassPath.mount(loader, List.of(mounted), Set.of(), plan.origins, MOD_URLS::contains, NamedLoaderUrls::rewrite);
        }
        return mounted;
    }

    private static boolean isLwjglLibraryJar(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".jar")
                && (name.startsWith("lwjgl") || name.startsWith("lwjgly"))
                && !name.contains("-natives-");
    }
}
