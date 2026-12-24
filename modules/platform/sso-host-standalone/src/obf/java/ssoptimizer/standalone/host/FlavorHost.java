package ssoptimizer.standalone.host;

import github.kasuminova.ssoptimizer.standalone.obf.ObfClasses;
import github.kasuminova.ssoptimizer.standalone.obf.ObfReflectionNames;
import net.minecraft.launchwrapper.LaunchClassLoader;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

final class FlavorHost {
    static final String NAMESPACE = "obf";
    static final String SYSTEM_PACKAGE = "github.kasuminova.ssoptimizer.standalone.obf.";
    private static final String SYSTEM_INTERNAL_PREFIX = "github/kasuminova/ssoptimizer/standalone/obf/";
    private static volatile ObfClasses.EntryNormalizer activeNormalizer;
    private static volatile Predicate<URL> activeIsMod;

    private FlavorHost() {}

    static void initialize(LaunchPlan plan, LaunchClassLoader loader, boolean mountModsOnLaunch) throws IOException {
        System.setProperty("ssoptimizer.standalone.namespace", NAMESPACE);
        loader.addClassLoaderExclusion(SYSTEM_PACKAGE);
        var normalizer = ObfClasses.entriesFor(plan.game);
        activeNormalizer = normalizer;
        var modLocations = new ConcurrentHashMap<URL, Boolean>();
        Predicate<URL> isMod = location -> "file".equals(location.getProtocol()) && modLocations.computeIfAbsent(location, url -> {
            try {
                Path archive = Path.of(url.toURI()).toRealPath();
                return plan.modRoots.stream().anyMatch(archive::startsWith);
            } catch (IOException failure) {
                throw new UncheckedIOException("无法定位模组归档 " + url, failure);
            } catch (URISyntaxException failure) {
                throw new IllegalArgumentException("无效的模组归档 URL " + url, failure);
            }
        });
        activeIsMod = isMod;
        List<Path> initialArchives = mountModsOnLaunch ? plan.archives : plan.coreArchives;
        ArchiveClassPath.mount(loader, initialArchives, Set.copyOf(plan.game), Map.of(), isMod,
                normalizer::apply, ObfClasses::normalizeMembersOnly);
        if (plan.payload == null) return;
        BiFunction<String, byte[], byte[]> normalizeMod = normalizer::apply;
        BiFunction<String, byte[], byte[]> normalizeSigned = ObfClasses::normalizeMembersOnly;
        BiFunction<String, byte[], byte[]> rewriteReflection = ObfClasses::rewriteReflection;
        try {
            Class<?> entry = Class.forName(LaunchPlan.PAYLOAD_PACKAGE + "bootstrap.SharedBootstrap", false, loader);
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            lookup.findStatic(entry, "installClassNormalizer",
                            MethodType.methodType(void.class, Predicate.class, BiFunction.class, BiFunction.class, BiFunction.class, String.class))
                    .invokeExact(isMod, normalizeMod, normalizeSigned, rewriteReflection, SYSTEM_INTERNAL_PREFIX);
            MethodHandle memberTranslator = lookup.findStatic(ObfReflectionNames.class, "memberName",
                    MethodType.methodType(String.class, Class.class, String.class, String.class, boolean.class));
            UnaryOperator<String> identity = UnaryOperator.identity();
            lookup.findStatic(entry, "installSymbolTranslator",
                            MethodType.methodType(void.class, String.class, UnaryOperator.class, UnaryOperator.class, MethodHandle.class))
                    .invokeExact(NAMESPACE, identity, identity, memberTranslator);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IllegalStateException("无法安装模组私有类修正器与符号翻译服务", failure);
        }
    }

    static void mountModsOnLaunch(LaunchPlan plan, LaunchClassLoader loader) throws IOException {
        if (plan.mods.isEmpty()) return;
        ArchiveClassPath.mount(loader, plan.mods, Set.of(), Map.of(), activeIsMod,
                activeNormalizer::apply, ObfClasses::normalizeMembersOnly);
    }

    static void mountSandboxMods(LaunchPlan plan, List<Path> resolved,
                                 Consumer<URL> addPublicSource, Consumer<URL> addArchiveUrl) throws IOException {
        if (resolved.isEmpty()) return;
        ArchiveClassPath.mount(addPublicSource, addArchiveUrl, resolved, Set.of(), Map.of(), activeIsMod,
                activeNormalizer::apply, ObfClasses::normalizeMembersOnly);
    }

    static Path prepareDynamicMod(LaunchPlan plan, Path source, LaunchClassLoader loader, boolean mountOnLaunch) throws IOException {
        Path real = source.toRealPath();
        plan.registerDynamicMod(real, real);
        if (mountOnLaunch) {
            ArchiveClassPath.mount(loader, List.of(real), Set.of(), Map.of(), activeIsMod,
                    activeNormalizer::apply, ObfClasses::normalizeMembersOnly);
        }
        return real;
    }
}
