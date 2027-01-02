package ssoptimizer.standalone.host;

import github.kasuminova.ssoptimizer.util.mod.ModClassIndex;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.UnaryOperator;

final class LaunchPlan {

    static final String PAYLOAD_PACKAGE = "github.kasuminova.ssoptimizer.";
    static final String UTIL_PACKAGE    = "github.kasuminova.ssoptimizer.util.";
    static final String STRIDE_PACKAGE  = "github.kasuminova.stride.";
    static final String FLARE2D_PACKAGE = "github.kasuminova.flare2d.";

    private static final List<String> SYSTEM = List.of("java.", "jdk.", "sun.", "javax.imageio.", "javax.sound.",
            "javax.swing.", "org.lwjgl.", "com.cleanroommc.lwjgly.", "org.apache.log4j.", "org.apache.logging.", "org.slf4j.", "org.objectweb.asm.",
            "org.spongepowered.asm.", "net.minecraft.launchwrapper.", "com.gtnewhorizons.retrofuturabootstrap.",
            "com.google.gson.", "it.unimi.dsi.fastutil.", "org.jctools.", "com.github.luben.zstd.", "one.profiler.",
            "ssoptimizer.standalone.host.", UTIL_PACKAGE, STRIDE_PACKAGE, FLARE2D_PACKAGE, FlavorHost.SYSTEM_PACKAGE);

    record SsoModEntry(
            String id,
            String name,
            String version,
            String description,
            List<String> authors,
            int apiVersion,
            String state,
            String detail,
            @Nullable Path sourcePath,
            List<Path> jars,
            String targetNamespace,
            String entrypoint,
            List<String> mixins,
            List<String> modMixins,
            List<String> transformerExclusions
    ) {

        boolean isActive() {
            return "ACTIVE".equals(state);
        }

    }

    final Properties rawProperties;
    final String     profile;
    final String     ssoVersion;

    final @Nullable Path payload;
    final @Nullable Path mapping;
    final @Nullable Path cacheDir;
    final @Nullable Path ssoModsDir;
    final @Nullable Path ssoModsDisabledFile;

    final List<Path> game;
    final List<Path> gameSources;
    final List<Path> libraries;
    final List<Path> coreArchives;
    final List<Path> archives;
    final List<Path> mods;
    final List<Path> modSources;
    final Set<Path>  modRoots;
    final List<Path> activeSsoModJars;

    final List<SsoModEntry>   ssoMods;
    final List<String>        plugins;
    final Set<String>         enabledModIds;
    final Map<String, String> enabledGameModVersions;

    final Map<Path, ModClassIndex.Owner> modOwners;

    final Map<Path, Path>         origins;
    private final Map<Path, Path> prepared;
    private final Map<Path, Path> declaredSources;

    LaunchPlan(Properties p) throws IOException {
        rawProperties = new Properties();
        rawProperties.putAll(p);
        var order = new LinkedHashSet<Path>();
        profile = p.getProperty("profile", "unknown");
        ssoVersion = p.getProperty("sso.version", "0.0.0-dev");
        ssoModsDir = optionalPath(p, "sso.mods.dir");
        ssoModsDisabledFile = optionalPath(p, "sso.mods.disabled.file");
        game = paths(p, "game");
        plugins = strings(p, "plugin");
        List<String> enabledModList = strings(p, "enabled.mods");
        enabledModIds = Set.copyOf(enabledModList);
        var modVersions = new LinkedHashMap<String, String>(enabledModList.size());
        for (int i = 0; i < enabledModList.size(); i++) {
            modVersions.put(enabledModList.get(i), p.getProperty("enabled.mods.version." + i, ""));
        }
        enabledGameModVersions = Map.copyOf(modVersions);
        libraries = paths(p, "library");
        mods = paths(p, "mod");
        String cache = p.getProperty("cache.dir");
        cacheDir = cache == null || cache.isBlank() ? null : Path.of(cache).toAbsolutePath().normalize();

        var replacements = new ConcurrentHashMap<Path, Path>();
        var sources = new ConcurrentHashMap<Path, Path>();
        var aliases = new HashMap<Path, Path>();
        var gameOriginList = new ArrayList<Path>(game.size());
        for (int i = 0; i < game.size(); i++) {
            Path mounted = game.get(i);
            Path source = origin(p, "game", i, mounted);
            gameOriginList.add(source);
            sources.put(mounted, source);
            sources.put(source, source);
            replacements.put(source, mounted);
            replacements.put(mounted, mounted);
        }
        gameSources = List.copyOf(gameOriginList);

        payload = p.containsKey("payload") ? path(p, "payload") : null;
        mapping = p.containsKey("mapping") ? path(p, "mapping") : null;
        if (payload != null) {
            replacements.put(payload, payload);
            order.add(payload);
        }

        ssoMods = readSsoMods(p);
        var owners = new HashMap<Path, ModClassIndex.Owner>();
        var ssoJars = new ArrayList<Path>();
        for (SsoModEntry ssoMod : ssoMods) {
            if (!ssoMod.isActive()) {
                continue;
            }
            for (Path jar : ssoMod.jars()) {
                replacements.put(jar, jar);
                sources.put(jar, jar);
                owners.merge(jar, new ModClassIndex.Owner("sso:" + ssoMod.id(), ssoMod.name()), ModClassIndex.Owner::merge);
                ssoJars.add(jar);
                order.add(jar);
            }
        }
        activeSsoModJars = List.copyOf(ssoJars);

        var roots = ConcurrentHashMap.<Path>newKeySet();
        var modOriginList = new ArrayList<Path>(mods.size());
        for (int i = 0; i < mods.size(); i++) {
            Path source = origin(p, "mod", i, mods.get(i));
            modOriginList.add(source);
            if ("obf".equals(p.getProperty("namespace")) && p.containsKey("mod.root." + i)) {
                roots.add(path(p, "mod.root." + i));
            }
            Path named = mods.get(i);
            owners.merge(named, new ModClassIndex.Owner(p.getProperty("mod.id." + i),
                    p.getProperty("mod.name." + i)), ModClassIndex.Owner::merge);
            replacements.put(source, named);
            replacements.put(named, named);
            sources.put(named, source);
            sources.put(source, source);
            declared(p, "mod.declared." + i, source, aliases);
        }
        modOwners = Map.copyOf(owners);
        modSources = new CopyOnWriteArrayList<>(modOriginList);
        modRoots = roots;
        prepared = replacements;
        origins = sources;
        declaredSources = Map.copyOf(aliases);
        order.addAll(game);
        order.addAll(libraries);
        coreArchives = List.copyOf(order);
        order.addAll(mods);
        archives = List.copyOf(order);
    }

    static boolean isSystem(String name) {
        return SYSTEM.stream().anyMatch(name::startsWith);
    }

    static Class<?> loadSharedBootstrap(ClassLoader loader) throws ClassNotFoundException {
        return Class.forName(PAYLOAD_PACKAGE + "bootstrap.SharedBootstrap", false, loader);
    }

    static void installSymbolTranslator(Class<?> bootstrapEntry, String namespace,
                                        UnaryOperator<String> classTranslator,
                                        UnaryOperator<String> descriptorTranslator,
                                        Class<?> memberTranslatorOwner)
            throws Throwable {
        MethodHandles.Lookup lookup = MethodHandles.publicLookup();
        MethodHandle memberTranslator = lookup.findStatic(memberTranslatorOwner, "memberName",
                MethodType.methodType(String.class, Class.class, String.class, String.class, boolean.class));
        lookup.findStatic(bootstrapEntry, "installSymbolTranslator",
                MethodType.methodType(void.class, String.class, UnaryOperator.class, UnaryOperator.class, MethodHandle.class))
                .invokeExact(namespace, classTranslator, descriptorTranslator, memberTranslator);
    }

    private static List<SsoModEntry> readSsoMods(Properties p) throws IOException {
        int count = Integer.parseInt(p.getProperty("sso.mod.count", "0"));
        if (count <= 0) {
            return List.of();
        }
        var entries = new ArrayList<SsoModEntry>(count);
        for (int i = 0; i < count; i++) {
            String prefix = "sso.mod." + i + ".";
            String id = p.getProperty(prefix + "id", "");
            if (id.isBlank()) {
                continue;
            }
            String name = p.getProperty(prefix + "name", id);
            String version = p.getProperty(prefix + "version", "");
            String description = p.getProperty(prefix + "description", "");
            List<String> authors = strings(p, prefix + "author");
            int apiVersion = Integer.parseInt(p.getProperty(prefix + "apiVersion", "0"));
            String state = p.getProperty(prefix + "state", "INVALID_MANIFEST");
            String detail = p.getProperty(prefix + "detail", "");
            Path sourcePath = optionalPath(p, prefix + "source");
            String targetNamespace = p.getProperty(prefix + "targetNamespace", "any");
            String entrypoint = p.getProperty(prefix + "entrypoint", "");
            List<String> mixins = strings(p, prefix + "mixin");
            List<String> modMixins = strings(p, prefix + "modMixin");
            List<String> exclusions = strings(p, prefix + "exclusion");
            List<Path> jars = "ACTIVE".equals(state) ? paths(p, prefix + "jar") : List.of();
            entries.add(new SsoModEntry(
                    id, name, version, description, authors, apiVersion, state, detail,
                    sourcePath, jars, targetNamespace, entrypoint, mixins, modMixins, exclusions));
        }
        return List.copyOf(entries);
    }

    private static void declared(Properties p, String key, Path source, Map<Path, Path> aliases) {
        String value = p.getProperty(key);
        if (value != null) {
            aliases.put(Path.of(value), source);
        }
    }

    @Nullable
    Path namedSource(Path source) throws IOException {
        try {
            return prepared.get(source.toRealPath());
        } catch (NoSuchFileException missing) {
            Path declared = declaredSources.get(source.toAbsolutePath().normalize());
            return declared == null ? null : prepared.get(declared);
        }
    }

    void registerDynamicMod(Path source, Path mounted) throws IOException {
        Path realSource = source.toRealPath();
        Path realMounted = mounted.toRealPath();
        prepared.put(realSource, realMounted);
        prepared.put(realMounted, realMounted);
        origins.put(realMounted, realSource);
        origins.put(realSource, realSource);
        if (!modSources.contains(realSource)) {
            modSources.add(realSource);
        }
        Path parent = realSource.getParent();
        if (parent != null) {
            modRoots.add(parent);
        }
    }

    static LaunchPlan read() throws IOException {
        String value = System.getProperty("ssoptimizer.standalone.plan");
        if (value == null || value.isBlank()) {
            throw new IOException("缺少 ssoptimizer.standalone.plan");
        }
        var properties = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of(value), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return new LaunchPlan(properties);
    }

    private static List<String> strings(Properties p, String key) {
        int count = Integer.parseInt(p.getProperty(key + ".count", "0"));
        var result = new ArrayList<String>(count);
        for (int i = 0; i < count; i++) {
            result.add(p.getProperty(key + "." + i, ""));
        }
        return List.copyOf(result);
    }

    private static List<Path> paths(Properties properties, String key) throws IOException {
        int count = Integer.parseInt(properties.getProperty(key + ".count", "0"));
        var result = new ArrayList<Path>(count);
        for (int i = 0; i < count; i++) {
            result.add(path(properties, key + "." + i));
        }
        return List.copyOf(result);
    }

    private static Path origin(Properties p, String key, int i, Path mounted) throws IOException {
        String declared = p.getProperty(key + "." + i);
        String original = p.getProperty(key + ".source." + i, declared);
        return original == null || original.equals(declared) ? mounted : Path.of(original).toRealPath();
    }

    private static @Nullable Path optionalPath(Properties p, String key) {
        String value = p.getProperty(key);
        return value == null || value.isBlank() ? null : Path.of(value).toAbsolutePath().normalize();
    }

    private static Path path(Properties p, String key) throws IOException {
        String value = p.getProperty(key);
        if (value == null) {
            throw new IOException("启动清单缺少路径属性: " + key);
        }
        return Path.of(value).toRealPath();
    }

}
