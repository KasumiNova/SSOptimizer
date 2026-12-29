package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.starfarer.api.loading.VariantSource;
import com.fs.starfarer.campaign.rules.Rules;
import com.fs.starfarer.loading.FighterWingSpreadsheetLoader;
import com.fs.starfarer.loading.HullVariantSpecStore;
import com.fs.starfarer.loading.LoadingUtils;
import com.fs.starfarer.loading.PersonNameStore;
import com.fs.starfarer.loading.ResourceLoaderState;
import com.fs.starfarer.loading.ShipHullSpecLoader;
import com.fs.starfarer.loading.ShipHullSpecStore;
import com.fs.starfarer.loading.ShipHullSpreadsheetLoader;
import com.fs.starfarer.loading.SpecStore;
import com.fs.starfarer.loading.StarSystemLocations;
import com.fs.starfarer.loading.WeaponSpecLoader;
import com.fs.starfarer.loading.WeaponSpreadsheetLoader;
import com.fs.starfarer.loading.scripts.ScriptStore;
import com.fs.starfarer.loading.CommoditySpec;
import com.fs.starfarer.loading.SkillSpec;
import com.fs.starfarer.loading.specs.HullModSpec;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.loading.specs.IndustrySpec;
import com.fs.starfarer.loading.specs.SimulationFleetData;
import com.fs.starfarer.settings.StarfarerSettings;
import github.kasuminova.ssoptimizer.common.concurrent.StartupWorkers;
import github.kasuminova.ssoptimizer.common.loading.sound.StartupSoundLoadScheduler;
import github.kasuminova.ssoptimizer.common.loading.spec.DeferredScriptLoadCoordinator;
import github.kasuminova.ssoptimizer.common.loading.spec.FactionTagIndexSession;
import github.kasuminova.ssoptimizer.common.loading.spec.SmartQuotesReplacer;
import github.kasuminova.ssoptimizer.common.loading.spec.SpecClassLabels;
import github.kasuminova.ssoptimizer.common.loading.spec.SpecJsonPreparser;
import github.kasuminova.ssoptimizer.common.loading.spec.SpecLoadScheduler;
import github.kasuminova.ssoptimizer.common.loading.spec.SpecSpreadsheetPreloader;
import github.kasuminova.ssoptimizer.common.logging.LoadingTraceContext;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.apache.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

@Mixin(targets = GameClassNames.SPEC_STORE_DOTTED)
public abstract class SpecStoreMixin {
    @Unique
    private static final Logger ssoptimizer$logger = Logger.getLogger(SpecStore.class);

    @Unique
    private static final ConcurrentHashMap<Class<?>, Map<String, Object>> ssoptimizer$specMaps = new ConcurrentHashMap<>();

    @Unique
    private static volatile Map<String, Object> ssoptimizer$hullModSpecMap;
    @Unique
    private static volatile Map<String, Object> ssoptimizer$commoditySpecMap;
    @Unique
    private static volatile Map<String, Object> ssoptimizer$skillSpecMap;
    @Unique
    private static volatile Map<String, Object> ssoptimizer$industrySpecMap;

    @Shadow(remap = false)
    private static void loadEvents(ResourceLoaderState state) throws IOException, JSONException {
        throw new UnsupportedOperationException("shadow");
    }

    @Shadow(remap = false)
    private static void loadAbilities(ResourceLoaderState state) throws IOException, JSONException {
        throw new UnsupportedOperationException("shadow");
    }

    @Shadow(remap = false)
    private static void loadTerrain(ResourceLoaderState state) throws IOException, JSONException {
        throw new UnsupportedOperationException("shadow");
    }

    @Shadow(remap = false)
    private static void loadSectorConfig(ResourceLoaderState state) throws IOException, JSONException {
        throw new UnsupportedOperationException("shadow");
    }

    @Shadow(remap = false)
    private static void loadDescriptions() throws IOException, JSONException {
        throw new UnsupportedOperationException("shadow");
    }

    @Shadow(remap = false)
    private static void loadMissions(ResourceLoaderState state) throws IOException, JSONException {
        throw new UnsupportedOperationException("shadow");
    }

    @Shadow(remap = false)
    private static void loadSoundSets(ResourceLoaderState state) throws IOException, JSONException {
        throw new UnsupportedOperationException("shadow");
    }

    @Overwrite(remap = false)
    public static Map<String, Object> getSpecMap(Class<?> cls) {
        if (cls == HullModSpec.class) {
            final Map<String, Object> map = ssoptimizer$hullModSpecMap;
            if (map != null) {
                return map;
            }
        } else if (cls == CommoditySpec.class) {
            final Map<String, Object> map = ssoptimizer$commoditySpecMap;
            if (map != null) {
                return map;
            }
        } else if (cls == SkillSpec.class) {
            final Map<String, Object> map = ssoptimizer$skillSpecMap;
            if (map != null) {
                return map;
            }
        } else if (cls == IndustrySpec.class) {
            final Map<String, Object> map = ssoptimizer$industrySpecMap;
            if (map != null) {
                return map;
            }
        }
        Map<String, Object> map = ssoptimizer$specMaps.get(cls);
        if (map == null) {
            map = ssoptimizer$specMaps.computeIfAbsent(cls, key -> new LinkedHashMap<>());
        }
        if (cls == HullModSpec.class) {
            ssoptimizer$hullModSpecMap = map;
        } else if (cls == CommoditySpec.class) {
            ssoptimizer$commoditySpecMap = map;
        } else if (cls == SkillSpec.class) {
            ssoptimizer$skillSpecMap = map;
        } else if (cls == IndustrySpec.class) {
            ssoptimizer$industrySpecMap = map;
        }
        return map;
    }

    @Inject(method = "putSpec(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Object;)V", at = @At("HEAD"), remap = false)
    private static void ssoptimizer$tracePutSpec(final Class<?> cls,
                                                 final String id,
                                                 final Object spec,
                                                 final CallbackInfo ci) {
        if (!LoadingTraceContext.isTrackingActive() || cls == null || id == null || id.isEmpty()) {
            return;
        }
        final boolean alreadyExists = SpecStore.getSpecMap(cls).containsKey(id);
        LoadingTraceContext.recordSpecRegistration(SpecClassLabels.labelOf(cls), id, alreadyExists);
    }

    @Inject(method = "clearSpecs(Ljava/lang/Class;)V", at = @At("HEAD"), remap = false)
    private static void ssoptimizer$traceClearSpecs(final Class<?> cls, final CallbackInfo ci) {
        if (LoadingTraceContext.isTrackingActive() && cls != null) {
            LoadingTraceContext.clearSpecTypeRegistrations(SpecClassLabels.labelOf(cls));
        }
    }

    @Redirect(
            method = {
                    "loadSpecsFromJson(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Class;Lcom/fs/starfarer/loading/ResourceLoaderState;Lcom/fs/starfarer/loading/SpecStore$SpecCreator;)V",
                    "loadSpecsFromCsv(Ljava/lang/String;Ljava/util/List;Ljava/lang/String;Ljava/lang/Class;Lcom/fs/starfarer/loading/ResourceLoaderState;Lcom/fs/starfarer/loading/SpecStore$SpecCreator;)V",
                    "loadSpecsFromCsv(Ljava/util/List;Ljava/lang/String;Ljava/lang/Class;Lcom/fs/starfarer/loading/ResourceLoaderState;Lcom/fs/starfarer/loading/SpecStore$SpecCreator;)V",
                    "loadHullMods(Lcom/fs/starfarer/loading/ResourceLoaderState;)V",
                    "loadShipSystems(Lcom/fs/starfarer/loading/ResourceLoaderState;)V",
                    "loadSubmarkets(Lcom/fs/starfarer/loading/ResourceLoaderState;)V",
                    "loadMarketConditions(Lcom/fs/starfarer/loading/ResourceLoaderState;)V"
            },
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/json/JSONArray;getJSONObject(I)Lorg/json/JSONObject;"
            ),
            require = 7,
            remap = false
    )
    private static JSONObject ssoptimizer$traceCsvRowAccess(final JSONArray array, final int index) throws JSONException {
        final JSONObject row = array.getJSONObject(index);
        SpecClassLabels.traceCsvRow(row, index);
        return row;
    }

    @Redirect(
            method = "loadFactions(Lcom/fs/starfarer/loading/ResourceLoaderState;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/json/JSONArray;getJSONObject(I)Lorg/json/JSONObject;",
                    ordinal = 0
            ),
            require = 1,
            remap = false
    )
    private static JSONObject ssoptimizer$traceFactionCsvRowAccess(final JSONArray array, final int index)
            throws JSONException {
        final JSONObject row = array.getJSONObject(index);
        SpecClassLabels.traceCsvRow(row, index);
        return row;
    }

    @Redirect(
            method = "loadSkills(Lcom/fs/starfarer/loading/ResourceLoaderState;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/json/JSONArray;getJSONObject(I)Lorg/json/JSONObject;",
                    ordinal = 1
            ),
            require = 1,
            remap = false
    )
    private static JSONObject ssoptimizer$traceSkillCsvRowAccess(final JSONArray array, final int index)
            throws JSONException {
        final JSONObject row = array.getJSONObject(index);
        SpecClassLabels.traceCsvRow(row, index);
        return row;
    }

    @Overwrite(remap = false)
    public static void loadStarmap(ResourceLoaderState state) throws IOException, JSONException {
        if (!SpecLoadScheduler.isEnabled()) {
            ssoptimizer$loadStarmapVanilla(state);
            DeferredScriptLoadCoordinator.markPluginRegistryReady();
            return;
        }

        try {
            ssoptimizer$registerPluginScripts();
            SpecSpreadsheetPreloader.preloadCriticalChain();

            SpecLoadScheduler.newDag()
                    .task("styles", () -> SpecStore.loadEngineAndHullStyles(state))
                    .task("missions", () -> loadMissions(state))
                    .task("hullmods", () -> SpecStore.loadHullMods(state))
                    .task("events", () -> loadEvents(state))
                    .task("abilities", () -> loadAbilities(state))
                    .task("terrain", () -> loadTerrain(state))
                    .task("pings", () -> SpecStore.loadPings(state))
                    .task("intelTags", () -> SpecStore.loadIntelTags(state))
                    .task("planetData", () -> SpecStore.loadPlanetData(state))
                    .task("soundSets", () -> loadSoundSets(state))
                    .task("personalities", SpecStore::loadPersonalities)
                    .task("personNames", PersonNameStore::loadNames)
                    .task("commodities", () -> SpecStore.loadCommodities(state))
                    .task("specialItems", () -> SpecStore.loadSpecialItems(state))
                    .task("descriptions", SpecStoreMixin::loadDescriptions)
                    .task("sectorConfig", () -> loadSectorConfig(state))
                    .task("aptitudes", () -> SpecStore.loadAptitudes(state))
                    .task("battleObjectives", () -> SpecStore.loadBattleObjectives(state))
                    .task("customEntities", () -> SpecStore.loadCustomCampaignEntities(state))
                    .task("marketConditions", () -> SpecStore.loadMarketConditions(state))
                    .task("submarkets", () -> SpecStore.loadSubmarkets(state))
                    .task("industries", () -> SpecStore.loadIndustries(state))
                    .task("personMissions", () -> SpecStore.loadPersonMissions(state))
                    .task("barEvents", () -> SpecStore.loadBarEvents(state))
                    .task("starmapLocations", () -> StarSystemLocations.load("data/campaign/starmap.json"))
                    .task("rules", () -> Rules.loadRules(state))
                    .task("projectiles", WeaponSpecLoader::loadProjectiles, "styles")
                    .task("hulls", ShipHullSpecLoader::loadHullData, "styles")
                    .task("weapons", WeaponSpecLoader::loadWeapons, "projectiles")
                    .task("weaponData", WeaponSpreadsheetLoader::load, "weapons")
                    .task("shipData", ShipHullSpreadsheetLoader::load, "hulls", "weaponData")
                    .task("skins", ShipHullSpecLoader::loadHullSkins, "shipData")
                    .task("wings", FighterWingSpreadsheetLoader::load, "skins")
                    .task("shipSystems", () -> ssoptimizer$loadShipSystemsParallel(state), "wings")
                    .task("simulationVariants", SpecStoreMixin::ssoptimizer$createSimulationVariants, "shipSystems", "weaponData")
                    .task("variants", SpecStoreMixin::loadVariants, "simulationVariants")
                    .task("skills", () -> SpecStore.loadSkills(state), "aptitudes", "hullmods")
                    .task("factions", () -> ssoptimizer$loadFactionsIndexed(state),
                            "shipSystems", "weaponData", "hullmods", "variants", "commodities")
                    .task("campaignData", SpecStore::loadCampaignData, "variants")
                    .task("titleVariants", SpecStore::loadTitleScreenVariants, "variants")
                    .task("procgen", () -> SpecStore.loadProcgenData(state),
                            "weaponData", "wings", "commodities", "specialItems", "customEntities", "marketConditions")
                    .join();
            final RuntimeException scriptFailure = DeferredScriptLoadCoordinator.currentSessionFailure();
            if (scriptFailure != null) {
                throw scriptFailure;
            }
            DeferredScriptLoadCoordinator.markPluginRegistryReady();
        } catch (final Throwable t) {
            StartupSoundLoadScheduler.abortStartupSession();
            DeferredScriptLoadCoordinator.abortLoadingSession();
            throw t;
        } finally {
            SpecSpreadsheetPreloader.clear();
        }
    }

    @Unique
    private static void ssoptimizer$loadShipSystemsParallel(final ResourceLoaderState state)
            throws IOException, JSONException {
        try (SpecJsonPreparser.Session ignored = SpecJsonPreparser.openSession()) {
            SpecStore.loadShipSystems(state);
        }
    }

    @Unique
    private static void ssoptimizer$loadFactionsIndexed(final ResourceLoaderState state) throws IOException, JSONException {
        try (FactionTagIndexSession ignoredTagIndex = FactionTagIndexSession.open();
             SpecJsonPreparser.Session ignoredJson = SpecJsonPreparser.openSession()) {
            SpecStore.loadFactions(state);
        }
    }

    @Redirect(method = "loadShipSystems(Lcom/fs/starfarer/loading/ResourceLoaderState;)V",
            at = @At(value = "INVOKE",
                    target = "Lcom/fs/starfarer/loading/LoadingUtils;listFilesOfType(Ljava/lang/String;Ljava/lang/String;)Ljava/util/List;"),
            require = 1, remap = false)
    private static List<String> ssoptimizer$listShipSystemFiles(final String directory, final String extension)
            throws IOException {
        final List<String> files = LoadingUtils.listFilesOfType(directory, extension);
        SpecJsonPreparser.enqueueCurrentSession(files);
        return files;
    }

    @Redirect(method = "loadShipSystems(Lcom/fs/starfarer/loading/ResourceLoaderState;)V",
            at = @At(value = "INVOKE",
                    target = "Lcom/fs/starfarer/loading/LoadingUtils;readJSON(Ljava/lang/String;)Lorg/json/JSONObject;"),
            require = 1, remap = false)
    private static JSONObject ssoptimizer$readShipSystemJson(final String path) throws IOException, JSONException {
        return SpecJsonPreparser.readJson(path);
    }

    @Redirect(method = "loadShipSystems(Lcom/fs/starfarer/loading/ResourceLoaderState;)V",
            at = @At(value = "INVOKE",
                    target = "Lcom/fs/starfarer/loading/LoadingUtils;readCSVMerged(Ljava/lang/String;Ljava/lang/String;)Lorg/json/JSONArray;"),
            require = 1, remap = false)
    private static JSONArray ssoptimizer$readShipSystemsCsv(final String keyColumn, final String path)
            throws IOException, JSONException {
        return SpecSpreadsheetPreloader.readCsvMerged(keyColumn, path);
    }

    @Redirect(method = "loadFactions(Lcom/fs/starfarer/loading/ResourceLoaderState;)V",
            at = @At(value = "INVOKE",
                    target = "Lcom/fs/starfarer/loading/LoadingUtils;readCSV(Ljava/lang/String;Ljava/lang/String;Z)Lorg/json/JSONArray;"),
            require = 1, remap = false)
    private static JSONArray ssoptimizer$readFactionsCsv(final String keyColumn,
                                                         final String path,
                                                         final boolean reverseOrder) throws IOException, JSONException {
        final JSONArray rows = SpecSpreadsheetPreloader.readCsv(keyColumn, path, reverseOrder);
        ssoptimizer$enqueueFactionJsonFiles(rows);
        return rows;
    }

    @Redirect(method = "loadFactions(Lcom/fs/starfarer/loading/ResourceLoaderState;)V",
            at = @At(value = "INVOKE",
                    target = "Lcom/fs/starfarer/loading/LoadingUtils;readJSON(Ljava/lang/String;)Lorg/json/JSONObject;"),
            require = 5, remap = false)
    private static JSONObject ssoptimizer$readFactionJson(final String path) throws IOException, JSONException {
        return SpecJsonPreparser.readJson(path);
    }

    @Unique
    private static void ssoptimizer$enqueueFactionJsonFiles(final JSONArray rows) {
        final int count = rows.length();
        final List<String> paths = new ArrayList<>(count + 3);
        paths.add("data/world/factions/default_ship_roles.json");
        paths.add("data/world/factions/default_fleet_type_names.json");
        paths.add("data/world/factions/default_ranks.json");
        for (int i = 0; i < count; i++) {
            final JSONObject row = rows.optJSONObject(i);
            if (row == null) {
                continue;
            }
            final String factionPath = row.optString("faction", null);
            if (factionPath != null && !factionPath.isEmpty()) {
                paths.add(factionPath);
            }
        }
        SpecJsonPreparser.enqueueCurrentSession(paths);
    }

    @Inject(method = "loadFactionList", at = @At("HEAD"), cancellable = true, remap = false)
    private static void ssoptimizer$accelerateFactionList(final JSONObject factionJson,
                                                          final String sectionKey,
                                                          final String listKey,
                                                          final boolean addBaseBpIfNone,
                                                          final SpecStore.StringListLoader loader,
                                                          final CallbackInfo ci) throws JSONException {
        final FactionTagIndexSession session = FactionTagIndexSession.current();
        if (session != null && session.tryLoadFactionList(factionJson, sectionKey, listKey, addBaseBpIfNone, loader)) {
            ci.cancel();
        }
    }

    @Overwrite(remap = false)
    public static void loadVariants() throws IOException, JSONException {
        if (!SpecLoadScheduler.isEnabled()) {
            ssoptimizer$loadVariantsVanilla();
            return;
        }

        final List<String> files = new ArrayList<>(LoadingUtils.listFilesOfType("data/variants", "variant"));
        for (final String subdir : LoadingUtils.listFiles("data/variants")) {
            files.addAll(LoadingUtils.listFilesOfType(subdir, "variant"));
        }

        ssoptimizer$logger.info("Loading ship & fighter variants");

        final int windowSize = Math.max(2, SpecLoadScheduler.parallelism() * 2);
        final Iterator<String> fileIterator = files.iterator();
        final ArrayDeque<ssoptimizer$PendingVariant> pending = new ArrayDeque<>(windowSize);
        try {
            while (fileIterator.hasNext() || !pending.isEmpty()) {
                if (SpecLoadScheduler.isCurrentTaskAborted()) {
                    return;
                }
                while (pending.size() < windowSize && fileIterator.hasNext()) {
                    final String path = fileIterator.next();
                    final AtomicReference<LoadingTraceContext.CapturedTrace> capturedRef =
                            new AtomicReference<>(LoadingTraceContext.CapturedTrace.EMPTY);
                    final Future<HullVariantSpec> future = StartupWorkers.submit(() -> {
                        final LoadingTraceContext.CaptureSession capture = LoadingTraceContext.beginCapture();
                        try {
                            return ssoptimizer$parseVariant(path);
                        } finally {
                            capturedRef.set(capture.finish());
                        }
                    });
                    pending.addLast(new ssoptimizer$PendingVariant(path, future, capturedRef));
                }
                final ssoptimizer$PendingVariant head = pending.peekFirst();
                final HullVariantSpec spec;
                try {
                    spec = head.future().get();
                    LoadingTraceContext.replayCaptured(head.capturedAccesses().get());
                    LoadingTraceContext.setCurrentItem("variant: " + head.path());
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                    if (SpecLoadScheduler.isCurrentTaskAborted()) {
                        return;
                    }
                    throw new IOException("Interrupted while loading ship & fighter variants", e);
                } catch (final CancellationException e) {
                    if (SpecLoadScheduler.isCurrentTaskAborted()) {
                        return;
                    }
                    throw e;
                } catch (final ExecutionException e) {
                    LoadingTraceContext.replayCaptured(head.capturedAccesses().get());
                    LoadingTraceContext.setCurrentItem("variant: " + head.path());
                    SpecLoadScheduler.rethrowSpecFailure(e.getCause());
                    return;
                }
                pending.removeFirst();
                if (spec != null) {
                    // containsVariant 必须在串行注册阶段判定，避免并行解析让同 id 覆盖文件绕过重复检查。
                    if (HullVariantSpecStore.containsVariant(spec.getHullVariantId())) {
                        continue;
                    }
                    LoadingTraceContext.recordSpecRegistration("HullVariantSpec", spec.getHullVariantId(), false);
                    HullVariantSpecStore.registerVariant(spec, false);
                }
            }
        } finally {
            for (final ssoptimizer$PendingVariant remaining : pending) {
                remaining.future().cancel(true);
            }
        }

        ssoptimizer$fixupStationModules();
        HullVariantSpecStore.loadMissionVariants();
    }

    @Unique
    private static HullVariantSpec ssoptimizer$parseVariant(final String path) throws IOException, JSONException {
        ssoptimizer$logger.info("Loading variant [" + path + "]");
        final JSONObject json = LoadingUtils.readJSON(path);
        if (StarfarerSettings.hasTotalConversionMod()) {
            final String hullId = json.getString("hullId");
            if (!ShipHullSpecStore.has(hullId)) {
                ssoptimizer$logger.info("Skipping variant [" + path + "], assuming it's a core variant not used in total conversion.");
                return null;
            }
        }

        final HullVariantSpec spec = new HullVariantSpec(json);
        spec.setSource(VariantSource.STOCK);
        spec.setSourcePath(path);
        return spec;
    }

    @Unique
    private static void ssoptimizer$registerPluginScripts() throws JSONException {
        final JSONObject plugins = StarfarerSettings.getSettingsJSON().getJSONObject("plugins");
        final JSONArray names = plugins.names();
        for (int i = 0; i < names.length(); i++) {
            final String className = plugins.getString(names.getString(i));
            ScriptStore.getScriptClassNames().add(className);
            ScriptStore.registerScriptClass(className);
        }
    }

    @Unique
    private static void ssoptimizer$createSimulationVariants() {
        if (!StarfarerSettings.hasTotalConversionMod()) {
            SimulationFleetData.createAllVariants();
        }
    }

    @Unique
    private static void ssoptimizer$fixupStationModules() throws JSONException {
        for (final String variantId : HullVariantSpecStore.getAllVariantIds()) {
            final HullVariantSpec variant = SpecStore.getSpec(HullVariantSpec.class, variantId);
            if (variant.isEmptyHullVariant() || variant.hasTag("skip_for_default_hull_modules")) {
                continue;
            }
            final HullVariantSpec hullVariant = SpecStore.getSpec(HullVariantSpec.class, variant.getHullSpec().getHullId() + "_Hull");
            if (hullVariant == null || !hullVariant.getStationModules().isEmpty() || variant.getStationModules().isEmpty()) {
                continue;
            }
            for (final String slotId : variant.getStationModules().keySet()) {
                final String moduleId = variant.getStationModules().get(slotId);
                final HullVariantSpec module = SpecStore.getSpec(HullVariantSpec.class, moduleId);
                final String baseHullVariantId = SpecStore.getBaseHullId(module.getHullSpec()) + "_Hull";
                final HullVariantSpec baseHullVariant = SpecStore.getSpec(HullVariantSpec.class, baseHullVariantId);
                if (baseHullVariant != null) {
                    baseHullVariant.setVariantDisplayName("标准");
                    hullVariant.getStationModules().put(slotId, baseHullVariantId);
                }
            }
        }
    }

    @Unique
    private static void ssoptimizer$loadStarmapVanilla(final ResourceLoaderState state) throws IOException, JSONException {
        ssoptimizer$registerPluginScripts();

        SpecStore.loadEngineAndHullStyles(state);
        loadMissions(state);
        SpecStore.loadHullMods(state);
        WeaponSpecLoader.loadProjectiles();
        WeaponSpecLoader.loadWeapons();
        WeaponSpreadsheetLoader.load();
        ShipHullSpecLoader.loadHullData();
        ShipHullSpreadsheetLoader.load();
        ShipHullSpecLoader.loadHullSkins();
        FighterWingSpreadsheetLoader.load();
        SpecStore.loadShipSystems(state);
        loadEvents(state);
        loadAbilities(state);
        loadTerrain(state);
        SpecStore.loadPings(state);
        SpecStore.loadIntelTags(state);
        ssoptimizer$createSimulationVariants();
        ssoptimizer$loadVariantsVanilla();
        SpecStore.loadPlanetData(state);
        loadSoundSets(state);
        SpecStore.loadPersonalities();
        PersonNameStore.loadNames();
        SpecStore.loadCommodities(state);
        SpecStore.loadSpecialItems(state);
        SpecStore.loadFactions(state);
        loadDescriptions();
        loadSectorConfig(state);
        SpecStore.loadCampaignData();
        SpecStore.loadTitleScreenVariants();
        SpecStore.loadAptitudes(state);
        SpecStore.loadSkills(state);
        SpecStore.loadBattleObjectives(state);
        SpecStore.loadCustomCampaignEntities(state);
        SpecStore.loadMarketConditions(state);
        SpecStore.loadSubmarkets(state);
        SpecStore.loadIndustries(state);
        SpecStore.loadProcgenData(state);
        SpecStore.loadPersonMissions(state);
        SpecStore.loadBarEvents(state);
        StarSystemLocations.load("data/campaign/starmap.json");
        Rules.loadRules(state);
    }

    @Overwrite(remap = false)
    public static String replaceSmartQuotes(String text) {
        return SmartQuotesReplacer.replace(text);
    }

    @Unique
    private static void ssoptimizer$loadVariantsVanilla() throws IOException, JSONException {
        final List<String> files = new ArrayList<>(LoadingUtils.listFilesOfType("data/variants", "variant"));
        for (final String subdir : LoadingUtils.listFiles("data/variants")) {
            files.addAll(LoadingUtils.listFilesOfType(subdir, "variant"));
        }

        ssoptimizer$logger.info("Loading ship & fighter variants");

        for (final String path : files) {
            LoadingTraceContext.setCurrentItem("variant: " + path);
            final HullVariantSpec spec = ssoptimizer$parseVariant(path);
            if (spec != null) {
                LoadingTraceContext.recordSpecRegistration(
                        "HullVariantSpec",
                        spec.getHullVariantId(),
                        HullVariantSpecStore.containsVariant(spec.getHullVariantId())
                );
                HullVariantSpecStore.registerVariant(spec, false);
            }
        }

        ssoptimizer$fixupStationModules();
        HullVariantSpecStore.loadMissionVariants();
    }

    @Unique
    private record ssoptimizer$PendingVariant(
            String path,
            Future<HullVariantSpec> future,
            AtomicReference<LoadingTraceContext.CapturedTrace> capturedAccesses
    ) {
    }
}
