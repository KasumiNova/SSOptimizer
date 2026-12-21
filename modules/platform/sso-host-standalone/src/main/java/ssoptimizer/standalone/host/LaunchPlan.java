package ssoptimizer.standalone.host;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

final class LaunchPlan {
    static final String PAYLOAD_PACKAGE = "github.kasuminova.ssoptimizer.";
    static final String UTIL_PACKAGE = "github.kasuminova.ssoptimizer.util.";
    private static final List<String> SYSTEM = List.of("java.", "jdk.", "sun.", "javax.imageio.", "javax.sound.",
            "javax.swing.", "org.lwjgl.", "com.cleanroommc.lwjgly.", "org.apache.log4j.", "org.apache.logging.", "org.slf4j.", "org.objectweb.asm.",
            "org.spongepowered.asm.", "net.minecraft.launchwrapper.", "com.gtnewhorizons.retrofuturabootstrap.",
            "com.google.gson.", "it.unimi.dsi.fastutil.", "org.jctools.", "com.github.luben.zstd.", "one.profiler.",
            "ssoptimizer.standalone.host.", UTIL_PACKAGE, FlavorHost.SYSTEM_PACKAGE);

    final String profile;
    final List<Path> game;
    final List<Path> gameSources;
    final List<Path> libraries;
    final List<Path> coreArchives;
    final List<Path> archives;
    final List<Path> mods;
    final List<Path> modSources;
    final Set<Path> modRoots;
    final Path payload;
    final Path mapping;
    final Path cacheDir;
    final Map<Path, Path> origins;
    final List<String> plugins;
    final Set<String> enabledModIds;
    private final Map<Path, Path> prepared;
    private final Map<Path, Path> declaredSources;

    LaunchPlan(Properties p) throws IOException {
        var order = new LinkedHashSet<Path>();
        profile = p.getProperty("profile", "unknown");
        game = paths(p, "game");
        plugins = strings(p, "plugin");
        enabledModIds = Set.copyOf(strings(p, "enabled.mods"));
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

        var roots = ConcurrentHashMap.<Path>newKeySet();
        var modOriginList = new ArrayList<Path>(mods.size());
        for (int i = 0; i < mods.size(); i++) {
            Path source = origin(p, "mod", i, mods.get(i));
            modOriginList.add(source);
            if ("obf".equals(p.getProperty("namespace")) && p.containsKey("mod.root." + i)) {
                roots.add(path(p, "mod.root." + i));
            }
            Path named = mods.get(i);
            replacements.put(source, named);
            replacements.put(named, named);
            sources.put(named, source);
            sources.put(source, source);
            declared(p, "mod.declared." + i, source, aliases);
        }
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

    static boolean isSystem(String name) { return SYSTEM.stream().anyMatch(name::startsWith); }

    private static void declared(Properties p, String key, Path source, Map<Path, Path> aliases) {
        String value = p.getProperty(key);
        if (value != null) aliases.put(Path.of(value), source);
    }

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
        if (realSource.getParent() != null) {
            modRoots.add(realSource.getParent());
        }
    }

    static LaunchPlan read() throws IOException {
        String value = System.getProperty("ssoptimizer.standalone.plan");
        if (value == null || value.isBlank()) throw new IOException("缺少 ssoptimizer.standalone.plan");
        var properties = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of(value), StandardCharsets.UTF_8)) { properties.load(reader); }
        return new LaunchPlan(properties);
    }

    private static List<String> strings(Properties p, String key) {
        int count = Integer.parseInt(p.getProperty(key + ".count", "0"));
        var result = new ArrayList<String>(count);
        for (int i = 0; i < count; i++) result.add(p.getProperty(key + "." + i));
        return List.copyOf(result);
    }

    private static List<Path> paths(Properties properties, String key) throws IOException {
        int count = Integer.parseInt(properties.getProperty(key + ".count"));
        var result = new ArrayList<Path>();
        for (int i = 0; i < count; i++) result.add(path(properties, key + "." + i));
        return List.copyOf(result);
    }

    private static Path origin(Properties p, String key, int i, Path mounted) throws IOException {
        String declared = p.getProperty(key + "." + i);
        String original = p.getProperty(key + ".source." + i, declared);
        return original.equals(declared) ? mounted : Path.of(original).toRealPath();
    }

    private static Path path(Properties p, String key) throws IOException {
        return Path.of(p.getProperty(key)).toRealPath();
    }
}
