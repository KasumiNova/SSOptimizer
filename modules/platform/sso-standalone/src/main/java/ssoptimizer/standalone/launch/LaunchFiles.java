package ssoptimizer.standalone.launch;

import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;
import github.kasuminova.ssoptimizer.util.mod.SsoModDisabledStore;
import org.jspecify.annotations.Nullable;
import ssoptimizer.standalone.mods.ModCatalog;
import ssoptimizer.standalone.mods.SsoModCatalog;
import ssoptimizer.standalone.mods.SsoModManifest;
import ssoptimizer.standalone.mods.SsoModResolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;

public final class LaunchFiles {

    public static final String SSO_MODS_DIR_NAME = "mods";

    private static final int SUPPORTED_SSO_MOD_API_VERSION = 1;

    private static final System.Logger LOG = System.getLogger(LaunchFiles.class.getName());

    private LaunchFiles() {
    }

    static Path prepare(GameInstall game, Path home, Path work, boolean enableOptimizer,
                        @Nullable RuntimeLibraryManifest manifest)
            throws IOException {
        Path modsDir = game.root().resolve("mods");
        List<String> enabled = ModCatalog.enabledIds(modsDir);
        var selection = ModCatalog.selection(modsDir, enabled);
        return writePlan(game, home, work, enableOptimizer, selection, "launch.properties", manifest);
    }

    private static Path writePlan(GameInstall game, Path home, Path work, boolean enableOptimizer,
                                  ModCatalog.Selection selection, String fileName,
                                  @Nullable RuntimeLibraryManifest manifest)
            throws IOException {
        TargetBundle target = ArchiveProfile.resolveTarget(home, game);
        if (enableOptimizer && !Files.isRegularFile(target.payload())) {
            throw new IOException("缺少优化载荷归档：" + target.payload() + "；请重新部署 SSOptimizer 或传入 --no-sso");
        }
        Path ssoModsDir = Files.createDirectories(home.resolve(SSO_MODS_DIR_NAME));
        Path disabledModsFile = work.resolve(SsoModDisabledStore.DEFAULT_FILE_NAME);
        String ssoVersion = currentSsoVersion();

        SsoModResolver.Resolution ssoResolution = resolveSsoMods(
                enableOptimizer, ssoModsDir, disabledModsFile, ssoVersion, game.profile(), selection.enabledVersions());

        var mountInputs = new ArrayList<ModCatalog.Archive>();
        for (SsoModResolver.ResolvedMod ssoMod : ssoResolution.activeInOrder()) {
            boolean alreadyNamed = !SsoModManifest.NAMESPACE_OBF.equals(ssoMod.targetNamespace());
            for (Path jar : ssoMod.jarPaths()) {
                mountInputs.add(new ModCatalog.Archive(ssoMod.id(), jar, alreadyNamed, jar, ssoMod.sourcePath()));
            }
        }
        mountInputs.addAll(selection.archives());

        List<Path> libs = game.libraries(home, manifest);
        Path cache = Files.createDirectories(work.resolve("cache"));
        Map<Path, Path> archives = ArchiveProfile.mounts(home, cache, game, target, mountInputs, libs, manifest);

        Properties plan = new Properties();
        plan.setProperty("profile", game.profile());
        plan.setProperty("namespace", ArchiveProfile.NAMESPACE);
        plan.setProperty("sso.version", ssoVersion);
        plan.setProperty("sso.mods.dir", ssoModsDir.toAbsolutePath().normalize().toString());
        plan.setProperty("sso.mods.disabled.file", disabledModsFile.toAbsolutePath().normalize().toString());
        plan.setProperty("cache.dir", cache.resolve("dev").toString());
        Path mapping = target.mapping();
        if (mapping != null) {
            plan.setProperty("mapping", mapping.toString());
        }
        if (enableOptimizer) {
            plan.setProperty("payload", target.payload().toString());
        }

        List<Path> preparedGame = new ArrayList<>();
        for (Path path : game.gameJars()) {
            plan.setProperty("game.source." + preparedGame.size(), path.toString());
            preparedGame.add(Objects.requireNonNull(archives.get(path)));
        }
        paths(plan, "game", preparedGame);
        paths(plan, "library", libs);

        var preparedMods = new ArrayList<Path>();
        for (var mod : selection.archives()) {
            plan.setProperty("mod.id." + preparedMods.size(), mod.modId());
            plan.setProperty("mod.name." + preparedMods.size(), selection.enabledNames().getOrDefault(mod.modId(), mod.modId()));
            plan.setProperty("mod.source." + preparedMods.size(), mod.path().toString());
            plan.setProperty("mod.root." + preparedMods.size(), mod.modRoot().toString());
            if (!mod.declaredPath().equals(mod.path())) {
                plan.setProperty("mod.declared." + preparedMods.size(), mod.declaredPath().toString());
            }
            preparedMods.add(Objects.requireNonNull(archives.get(mod.path())));
        }
        paths(plan, "mod", preparedMods);

        plan.setProperty("plugin.count", Integer.toString(selection.plugins().size()));
        for (int i = 0; i < selection.plugins().size(); i++) {
            plan.setProperty("plugin." + i, selection.plugins().get(i));
        }

        plan.setProperty("enabled.mods.count", Integer.toString(selection.enabledIds().size()));
        for (int i = 0; i < selection.enabledIds().size(); i++) {
            String modId = selection.enabledIds().get(i);
            plan.setProperty("enabled.mods." + i, modId);
            String version = selection.enabledVersions().getOrDefault(modId, "");
            if (!version.isEmpty()) {
                plan.setProperty("enabled.mods.version." + i, version);
            }
        }

        writeSsoMods(plan, ssoResolution.allRecords(), archives);

        Path dest = cache.resolve(fileName);
        AtomicFileWriter.write(dest, false, tmp -> {
            try (var out = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                plan.store(out, null);
            }
        });
        System.out.printf("[Standalone] %s (%s)；游戏归档 %s，模组归档 %s，SSO 模组 %d/%d。启动清单：%s%n",
                game.profile(), ArchiveProfile.FLAVOR, plan.getProperty("game.count"), plan.getProperty("mod.count"),
                ssoResolution.activeInOrder().size(), ssoResolution.allRecords().size(), dest);
        return dest;
    }

    private static SsoModResolver.Resolution resolveSsoMods(boolean enableOptimizer,
                                                            Path ssoModsDir,
                                                            Path disabledModsFile,
                                                            String ssoVersion,
                                                            String gameProfile,
                                                            Map<String, String> enabledGameMods)
            throws IOException {
        if (!enableOptimizer) {
            return new SsoModResolver.Resolution(List.of(), List.of());
        }
        Set<String> disabledIds;
        try {
            disabledIds = SsoModDisabledStore.read(disabledModsFile);
        } catch (IOException e) {
            LOG.log(System.Logger.Level.WARNING, "读取 SSO 模组禁用列表失败，将按全部未禁用继续: " + disabledModsFile, e);
            disabledIds = Set.of();
        }
        var discovered = SsoModCatalog.discover(ssoModsDir);
        var env = new SsoModResolver.Environment(
                ssoVersion,
                SUPPORTED_SSO_MOD_API_VERSION,
                gameProfile,
                ArchiveProfile.NAMESPACE,
                enabledGameMods,
                disabledIds);
        var resolution = SsoModResolver.resolve(discovered, env);
        for (SsoModResolver.ResolvedMod mod : resolution.allRecords()) {
            if (mod.isActive()) {
                LOG.log(System.Logger.Level.INFO, "SSO 模组已激活: {0} ({1})", mod.id(), mod.version());
            } else {
                LOG.log(System.Logger.Level.INFO, "SSO 模组未激活: {0} [{1}] {2}", mod.id(), mod.state(), mod.detail());
            }
        }
        return resolution;
    }

    private static void writeSsoMods(Properties plan, List<SsoModResolver.ResolvedMod> records, Map<Path, Path> archives) {
        plan.setProperty("sso.mod.count", Integer.toString(records.size()));
        for (int i = 0; i < records.size(); i++) {
            SsoModResolver.ResolvedMod mod = records.get(i);
            String prefix = "sso.mod." + i + ".";
            plan.setProperty(prefix + "id", mod.id());
            plan.setProperty(prefix + "name", mod.name());
            plan.setProperty(prefix + "version", mod.version());
            plan.setProperty(prefix + "description", mod.description());
            plan.setProperty(prefix + "apiVersion", Integer.toString(mod.apiVersion()));
            plan.setProperty(prefix + "state", mod.state());
            plan.setProperty(prefix + "detail", mod.detail());
            plan.setProperty(prefix + "source", mod.sourcePath().toAbsolutePath().normalize().toString());
            plan.setProperty(prefix + "targetNamespace", mod.targetNamespace());
            plan.setProperty(prefix + "entrypoint", mod.entrypoint());
            writeStringList(plan, prefix + "author", mod.authors());
            writeStringList(plan, prefix + "mixin", mod.mixins());
            writeStringList(plan, prefix + "modMixin", mod.modMixins());
            writeStringList(plan, prefix + "exclusion", mod.transformerExclusions());
            writeStringList(plan, prefix + "reqSso", mod.requiredSsoModIds());
            if (mod.isActive()) {
                var mountedJars = new ArrayList<Path>(mod.jarPaths().size());
                for (Path jar : mod.jarPaths()) {
                    mountedJars.add(archives.getOrDefault(jar, jar));
                }
                paths(plan, prefix + "jar", mountedJars);
            } else {
                plan.setProperty(prefix + "jar.count", "0");
            }
        }
    }

    private static void writeStringList(Properties p, String key, List<String> values) {
        p.setProperty(key + ".count", Integer.toString(values.size()));
        for (int i = 0; i < values.size(); i++) {
            p.setProperty(key + "." + i, values.get(i));
        }
    }

    private static String currentSsoVersion() {
        String prop = System.getProperty("ssoptimizer.version");
        if (prop != null && !prop.isBlank()) {
            return prop.trim();
        }
        Package pkg = LaunchFiles.class.getPackage();
        String impl = pkg != null ? pkg.getImplementationVersion() : null;
        return impl != null && !impl.isBlank() ? impl.trim() : "0.0.0-dev";
    }

    private static void paths(Properties p, String key, List<Path> paths) {
        p.setProperty(key + ".count", Integer.toString(paths.size()));
        for (int i = 0; i < paths.size(); i++) {
            p.setProperty(key + "." + i, paths.get(i).toString());
        }
    }

}
