package github.kasuminova.ssoglib.mixin;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.combat.ShipAPI.HullSize;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.combat.WeaponAPI.WeaponType;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.loading.FighterWingSpecAPI;
import com.fs.starfarer.api.loading.MissileSpecAPI;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.Misc.WeaponSkinType;
import github.kasuminova.ssoglib.pipeline.NormalBakeExecutor;
import github.kasuminova.ssoglib.pipeline.PngHeaderReader;
import github.kasuminova.ssoglib.pipeline.SpecJsonMetadataReader;
import github.kasuminova.ssoglib.pipeline.TextureDataPreloadState;
import github.kasuminova.ssoglib.render.GlibRuntimeBridge;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.dark.shaders.ShaderModPlugin;
import org.dark.shaders.util.GraphicsLibSettings;
import org.dark.shaders.util.ShaderLib;
import org.dark.shaders.util.TextureData;
import org.dark.shaders.util.TextureData.ObjectType;
import org.dark.shaders.util.TextureData.TextureDataType;
import org.dark.shaders.util.TextureEntry;
import org.json.JSONException;
import org.json.JSONObject;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Mixin(value = TextureData.class, remap = false)
public abstract class TextureDataMixin {

    @Unique
    private static final Logger ssoGlib$LOGGER          = Logger.getLogger("SSO-GraphicsLib.TextureData");
    @Unique
    private static final String ssoGlib$CACHE_HASH_FILE = "shaderlib_cache_hash";

    @Shadow
    private static boolean invalidateCache;
    @Shadow
    private static boolean everTraversedSpecs;
    @Shadow
    private static boolean everPerformedAutoGen;
    @Shadow
    private static long    vramUsageBytes;

    @Shadow
    @Final
    private static Map<String, TextureEntry> materialKeyToEntry;
    @Shadow
    @Final
    private static Map<String, TextureEntry> materialSpriteNameToEntry;
    @Shadow
    @Final
    private static Map<String, TextureEntry> normalKeyToEntry;
    @Shadow
    @Final
    private static Map<String, TextureEntry> normalSpriteNameToEntry;
    @Shadow
    @Final
    private static Map<String, TextureEntry> surfaceKeyToEntry;
    @Shadow
    @Final
    private static Map<String, TextureEntry> surfaceSpriteNameToEntry;

    @Shadow
    @Final
    private static Set<String>          mnsSpritePathSet;
    @Shadow
    @Final
    private static Set<String>          allHullStyles;
    @Shadow
    @Final
    private static Map<String, String>  baseHullIdToHullStyle;
    @Shadow
    @Final
    private static Map<String, Integer> weaponIdToAnimFrames;

    @Shadow
    public static boolean isLoadMaterial() {
        throw new AssertionError();
    }

    @Shadow
    public static boolean isLoadNormal() {
        throw new AssertionError();
    }

    @Shadow
    public static boolean isLoadSurface() {
        throw new AssertionError();
    }

    @Shadow
    private static String filePathForCache(String key, ObjectType type, int frame) {
        throw new AssertionError();
    }

    @Shadow
    private static @Nullable String getTextureDataKey(String key, ObjectType type, int frame) {
        throw new AssertionError();
    }

    @Shadow
    private static String getAnimNameForFrame(String frame0, int frame) {
        throw new AssertionError();
    }

    @Shadow
    private static boolean isAlwaysPreload(String id, String typeStr) {
        throw new AssertionError();
    }

    @Shadow
    public static @Nullable TextureEntry getTextureDataWithAutoGen(String key, TextureDataType map, ObjectType type, int frame,
                                                                   @Nullable Object object, boolean unloadedOk) {
        throw new AssertionError();
    }

    @Shadow
    public static @Nullable SpriteAPI autoGenNormalMap(String spritePath, String key, ObjectType type, int frame) {
        throw new AssertionError();
    }

    @Inject(method = "isAlwaysPreload", at = @At("HEAD"), cancellable = true, remap = false)
    private static void ssoGlib$fastIsAlwaysPreload(String id, String typeStr, CallbackInfoReturnable<Boolean> cir) {
        if (allHullStyles.isEmpty()) {
            ssoGlib$loadAllHullStyles();
        }
        ssoGlib$ensureAlwaysPreloadIndex();
        try {
            switch (typeStr) {
                case "ship" -> {
                    String actualId = id;
                    int idLen = id.length();
                    int longestMatchingHullStyle = 0;
                    for (String hullStyle : allHullStyles) {
                        int hullStyleLen = hullStyle.length();
                        if (id.endsWith("_" + hullStyle) && hullStyleLen > longestMatchingHullStyle) {
                            actualId = id.substring(0, idLen - (hullStyleLen + 1));
                            longestMatchingHullStyle = hullStyleLen;
                        }
                    }
                    if (actualId.contentEquals("shuttlepod")) {
                        cir.setReturnValue(true);
                        return;
                    }
                    boolean preload = TextureDataPreloadState.alwaysPreloadShipHulls.contains(actualId)
                            || TextureDataPreloadState.alwaysPreloadFighterHulls.contains(actualId);
                    cir.setReturnValue(preload);
                    return;
                }
                case "turret", "turretbarrel", "turretunder", "hardpoint", "hardpointbarrel", "hardpointunder" -> {
                    cir.setReturnValue(TextureDataPreloadState.alwaysPreloadWeapons.contains(id));
                    return;
                }
                case "missile" -> {
                    cir.setReturnValue(TextureDataPreloadState.alwaysPreloadMissileHulls.contains(id));
                    return;
                }
                case "asteroid" -> {
                    cir.setReturnValue(true);
                    return;
                }
                default -> {
                    cir.setReturnValue(false);
                    return;
                }
            }
        } catch (RuntimeException e) {
            ssoGlib$LOGGER.warn("[SSO-GraphicsLib] 查询常驻预加载标记失败: id=" + id + ", type=" + typeStr + " (" + e.getMessage() + ")");
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "autoGenMissingNormalMaps", at = @At("HEAD"), cancellable = true, remap = false)
    private static void ssoGlib$acceleratedAutoGenMissingNormalMaps(CallbackInfo ci) {
        if (TextureData.CHECK_INEFFICIENT) {
            return;
        }
        if (!isLoadMaterial() && !isLoadNormal() && !isLoadSurface()) {
            ci.cancel();
            return;
        }

        long startNanos = System.nanoTime();
        StringBuilder modVersionBuilder = new StringBuilder(Global.getSettings().getGameVersion());
        List<ModSpecAPI> enabledMods = Global.getSettings().getModManager().getEnabledModsCopy();
        for (ModSpecAPI mod : enabledMods) {
            modVersionBuilder.append(mod.getId()).append(mod.getVersion());
        }
        int modVersionHash = modVersionBuilder.toString().hashCode();

        invalidateCache = true;
        if (GraphicsLibSettings.autoGenNormals() && isLoadNormal()
                && Global.getSettings().fileExistsInCommon(ssoGlib$CACHE_HASH_FILE)) {
            int prevModVersionHash = 0;
            try {
                prevModVersionHash = Integer.decode(Global.getSettings().readTextFileFromCommon(ssoGlib$CACHE_HASH_FILE));
            } catch (IOException | NumberFormatException e) {
                Global.getLogger(TextureData.class).log(Level.ERROR, "Failed to read " + ssoGlib$CACHE_HASH_FILE + ": " + e.getMessage());
            }
            if (modVersionHash == prevModVersionHash) {
                invalidateCache = false;
            } else {
                Global.getLogger(TextureData.class).log(Level.INFO, "Mod list changed; validating incremental normal map cache...");
            }
        }

        List<String> enabledModPaths = ssoGlib$collectEnabledModPaths(enabledMods);
        boolean willAutoGenNormals = GraphicsLibSettings.autoGenNormals() && isLoadNormal() && !everPerformedAutoGen;
        if (willAutoGenNormals) {
            NormalBakeExecutor.warmUpResolverAsync(enabledModPaths);
        }

        if (!everTraversedSpecs) {
            long scanStartNanos = System.nanoTime();
            List<NormalBakeExecutor.SpecCandidate> candidates = ssoGlib$collectSpecCandidates(enabledModPaths);
            TextureDataPreloadState.cachedCandidates = candidates;
            ssoGlib$linkExistingMnsMaps(candidates);
            everTraversedSpecs = true;
            long scanMs = (System.nanoTime() - scanStartNanos) / 1_000_000L;
            ssoGlib$LOGGER.info("[SSO-GraphicsLib] 单遍 Spec 扫描与 MNS 关联完成: 候选条目="
                    + candidates.size() + ", 耗时=" + scanMs + "ms");
        }

        if (willAutoGenNormals) {
            List<NormalBakeExecutor.SpecCandidate> candidates = TextureDataPreloadState.cachedCandidates;
            if (candidates == null) {
                candidates = ssoGlib$collectSpecCandidates(enabledModPaths);
                TextureDataPreloadState.cachedCandidates = candidates;
            }
            ssoGlib$performParallelNormalBake(candidates, enabledModPaths);
            try {
                Global.getSettings().writeTextFileToCommon(ssoGlib$CACHE_HASH_FILE, Integer.toString(modVersionHash));
            } catch (IOException e) {
                Global.getLogger(TextureData.class).log(Level.ERROR, "Failed to write " + ssoGlib$CACHE_HASH_FILE + ": " + e.getMessage());
            }
            invalidateCache = false;
            everPerformedAutoGen = true;
        }

        long totalMs = (System.nanoTime() - startNanos) / 1_000_000L;
        ssoGlib$LOGGER.info("[SSO-GraphicsLib] 法线纹理初始化总耗时=" + totalMs + "ms");
        Global.getLogger(TextureData.class).log(Level.INFO,
                "Estimated VRAM usage for material/normal/surface maps after initial load: " + vramUsageBytes + " bytes");
        ci.cancel();
    }

    @Inject(method = "autoGenNormalMap", at = @At("HEAD"), cancellable = true, remap = false)
    private static void ssoGlib$acceleratedAutoGenNormalMap(String spritePath,
                                                            String key,
                                                            ObjectType type,
                                                            int frame,
                                                            CallbackInfoReturnable<@Nullable SpriteAPI> cir) {
        if (TextureDataPreloadState.bypassAutoGenSingle) {
            return;
        }
        if (!isLoadNormal() || !GraphicsLibSettings.autoGenNormals()) {
            cir.setReturnValue(null);
            return;
        }
        String graphicsLibPath = ssoGlib$resolveGraphicsLibPath();
        if (graphicsLibPath == null) {
            return;
        }

        String filePath = filePathForCache(key, type, frame);
        if (!invalidateCache) {
            SpriteAPI existing = Global.getSettings().getSprite(filePath);
            if (existing != null && existing.getHeight() >= 1) {
                cir.setReturnValue(existing);
                return;
            }
        }

        List<String> enabledModPaths = ssoGlib$collectEnabledModPaths(
                Global.getSettings().getModManager().getEnabledModsCopy());
        NormalBakeExecutor.BakeResult result = NormalBakeExecutor.bakeSingleForModPaths(
                spritePath,
                filePath,
                graphicsLibPath,
                enabledModPaths,
                !invalidateCache
        );
        if (result.isReadyOnDisk()) {
            SpriteAPI loaded = ssoGlib$reloadSpriteTexture(filePath, result.status() == NormalBakeExecutor.BakeStatus.BAKED);
            // 磁盘缓存已生成，即便重载失败也不放行原版 glGetTexImage 重复计算，避免在图集页上冻结主线程。
            cir.setReturnValue(loaded);
            return;
        }

        if (ssoGlib$isOversizedBackingTexture(spritePath)) {
            ssoGlib$LOGGER.warn("[SSO-GraphicsLib] 跳过对超大合批底层纹理执行原版 GL 回读法线生成: " + spritePath);
            cir.setReturnValue(null);
        }
    }

    @Unique
    private static boolean ssoGlib$isOversizedBackingTexture(@Nullable String spritePath) {
        if (spritePath == null || spritePath.isEmpty()) {
            return false;
        }
        SpriteAPI src = Global.getSettings().getSprite(spritePath);
        if (src == null) {
            return false;
        }
        float width = src.getWidth();
        float height = src.getHeight();
        float texW = src.getTextureWidth();
        float texH = src.getTextureHeight();
        if (!Float.isFinite(width) || !Float.isFinite(height)
                || !Float.isFinite(texW) || !Float.isFinite(texH)
                || width <= 0.0f || height <= 0.0f || texW <= 0.0f || texH <= 0.0f) {
            return false;
        }
        int backingW = Math.round(width / texW);
        int backingH = Math.round(height / texH);
        return backingW >= 4096 || backingH >= 4096;
    }

    @Inject(method = "unloadAndPreloadTextures", at = @At("HEAD"), cancellable = true, remap = false)
    private static void ssoGlib$fixedUnloadAndPreloadTextures(@Nullable Collection<FleetMemberAPI> members, CallbackInfo ci) {
        Global.getLogger(TextureData.class).log(Level.INFO,
                "Estimated VRAM usage for material/normal/surface maps before unload/preload: " + vramUsageBytes + " bytes");

        Object autoGenMarker = new Object();
        Set<TextureEntry> keptMaterialEntries = new LinkedHashSet<>(materialKeyToEntry.size());
        Set<TextureEntry> keptNormalEntries = new LinkedHashSet<>(normalKeyToEntry.size());
        Set<TextureEntry> keptSurfaceEntries = new LinkedHashSet<>(surfaceKeyToEntry.size());

        boolean shadersEnabled = GlibRuntimeBridge.isBridgeReady()
                ? GlibRuntimeBridge.isShadersEnabled()
                : ShaderLib.areShadersAllowed();
        if (members != null && !members.isEmpty() && shadersEnabled
                && (isLoadMaterial() || isLoadNormal() || isLoadSurface())
                && !GraphicsLibSettings.preloadAllMaps()) {
            List<String> fighterSkinsPlayerOnly = Global.getSettings().getSpriteKeys("fighterSkinsPlayerOnly");
            List<String> fighterSkinsPlayerAndNpc = Global.getSettings().getSpriteKeys("fighterSkinsPlayerAndNPC");
            Set<String> fighterSkinsNoSharing = new HashSet<>(Global.getSettings().getSpriteKeys("fighterSkinsExcludeFromSharing"));
            List<String> weaponSkinsPlayerOnly = Global.getSettings().getSpriteKeys("weaponSkinsPlayerOnly");
            List<String> weaponSkinsPlayerAndNpc = Global.getSettings().getSpriteKeys("weaponSkinsPlayerAndNPC");
            Set<String> weaponSkinsNoSharing = new HashSet<>(Global.getSettings().getSpriteKeys("weaponSkinsExcludeFromSharing"));

            List<ShipHullSpecAPI> preloadHulls = new ArrayList<>(members.size() * 2);
            List<ShipVariantAPI> preloadVariants = new ArrayList<>(members.size() * 2);
            List<@Nullable String> preloadFighterKeys = new ArrayList<>(members.size() * 2);

            for (FleetMemberAPI member : members) {
                ShipHullSpecAPI hullSpec = member.getHullSpec();
                ShipVariantAPI variant = member.getVariant();
                if (hullSpec == null || variant == null) {
                    continue;
                }
                preloadHulls.add(hullSpec);
                preloadVariants.add(variant);
                preloadFighterKeys.add(null);

                Set<String> wings = new LinkedHashSet<>();
                if (variant.getWings() != null) {
                    wings.addAll(variant.getWings());
                }
                if (variant.getFittedWings() != null) {
                    wings.addAll(variant.getFittedWings());
                }
                for (String wingId : wings) {
                    FighterWingSpecAPI wingSpec = Global.getSettings().getFighterWingSpec(wingId);
                    if (wingSpec == null) {
                        continue;
                    }
                    ShipVariantAPI wingVariant = wingSpec.getVariant();
                    if (wingVariant == null) {
                        continue;
                    }
                    ShipHullSpecAPI wingHullSpec = wingVariant.getHullSpec();
                    if (wingHullSpec == null) {
                        continue;
                    }
                    String fighterKey = ssoGlib$resolveFighterSkinKey(
                            wingHullSpec, hullSpec,
                            fighterSkinsPlayerOnly, fighterSkinsPlayerAndNpc, fighterSkinsNoSharing
                    );
                    preloadHulls.add(wingHullSpec);
                    preloadVariants.add(wingVariant);
                    preloadFighterKeys.add(fighterKey);
                }

                Map<String, String> modules = variant.getStationModules();
                if (modules != null) {
                    for (String slotId : modules.keySet()) {
                        ShipVariantAPI childVariant = variant.getModuleVariant(slotId);
                        if (childVariant == null) {
                            continue;
                        }
                        ShipHullSpecAPI childHullSpec = childVariant.getHullSpec();
                        if (childHullSpec == null) {
                            continue;
                        }
                        preloadHulls.add(childHullSpec);
                        preloadVariants.add(childVariant);
                        preloadFighterKeys.add(null);
                    }
                }
            }

            Map<String, String> weaponSkinCache = new HashMap<>(256);
            int preloadCount = preloadHulls.size();
            for (TextureDataType type : TextureDataType.values()) {
                if ((type == TextureDataType.MATERIAL_MAP && !isLoadMaterial())
                        || (type == TextureDataType.NORMAL_MAP && !isLoadNormal())
                        || (type == TextureDataType.SURFACE_MAP && !isLoadSurface())) {
                    continue;
                }
                Set<TextureEntry> keptEntries;
                if (type == TextureDataType.MATERIAL_MAP) {
                    keptEntries = keptMaterialEntries;
                } else if (type == TextureDataType.NORMAL_MAP) {
                    keptEntries = keptNormalEntries;
                } else {
                    keptEntries = keptSurfaceEntries;
                }

                for (int idx = 0; idx < preloadCount; idx++) {
                    ShipHullSpecAPI hullSpec = preloadHulls.get(idx);
                    ShipVariantAPI variant = preloadVariants.get(idx);
                    String fighterSpriteKey = preloadFighterKeys.get(idx);

                    TextureEntry shipTexEntry = ssoGlib$lookupShipPreloadEntry(hullSpec, fighterSpriteKey, type, autoGenMarker);
                    if (shipTexEntry != null) {
                        keptEntries.add(shipTexEntry);
                    }

                    Set<String> filledSlotIds = new LinkedHashSet<>();
                    if (variant.getFittedWeaponSlots() != null) {
                        filledSlotIds.addAll(variant.getFittedWeaponSlots());
                    }
                    if (variant.getNonBuiltInWeaponSlots() != null) {
                        filledSlotIds.addAll(variant.getNonBuiltInWeaponSlots());
                    }
                    HashMap<String, String> builtInWeapons = hullSpec.getBuiltInWeapons();
                    if (builtInWeapons != null) {
                        filledSlotIds.addAll(builtInWeapons.keySet());
                    }

                    String hullStyle = baseHullIdToHullStyle.get(hullSpec.getBaseHullId());
                    if (hullStyle != null) {
                        for (WeaponSlotAPI slot : hullSpec.getAllWeaponSlotsCopy()) {
                            if (filledSlotIds.contains(slot.getId())
                                    || slot.isDecorative() || slot.isHidden() || slot.isSystemSlot()
                                    || slot.getWeaponType() == WeaponType.LAUNCH_BAY
                                    || slot.isStationModule() || slot.isBuiltIn()) {
                                continue;
                            }
                            ObjectType coverType = ssoGlib$coverObjectType(slot);
                            TextureEntry coverTexEntry = getTextureDataWithAutoGen(hullStyle, type, coverType, 0, autoGenMarker, true);
                            if (coverTexEntry != null) {
                                keptEntries.add(coverTexEntry);
                            }
                        }
                    }

                    for (String slotId : filledSlotIds) {
                        WeaponSlotAPI slot = variant.getSlot(slotId);
                        WeaponSpecAPI weaponSpec = variant.getWeaponSpec(slotId);
                        if (slot == null || weaponSpec == null) {
                            continue;
                        }
                        String weaponId = weaponSpec.getWeaponId();
                        boolean hardpoint = slot.isHardpoint();
                        String mainSkinId = ssoGlib$cachedWeaponSkinKey(
                                weaponSkinCache, hullSpec, weaponId,
                                hardpoint ? WeaponSkinType.HARDPOINT : WeaponSkinType.TURRET,
                                weaponSkinsPlayerOnly, weaponSkinsPlayerAndNpc, weaponSkinsNoSharing
                        );
                        String barrelSkinId = ssoGlib$cachedWeaponSkinKey(
                                weaponSkinCache, hullSpec, weaponId,
                                hardpoint ? WeaponSkinType.HARDPOINT_BARRELS : WeaponSkinType.TURRET_BARRELS,
                                weaponSkinsPlayerOnly, weaponSkinsPlayerAndNpc, weaponSkinsNoSharing
                        );
                        String underSkinId = ssoGlib$cachedWeaponSkinKey(
                                weaponSkinCache, hullSpec, weaponId,
                                WeaponSkinType.UNDER,
                                weaponSkinsPlayerOnly, weaponSkinsPlayerAndNpc, weaponSkinsNoSharing
                        );

                        Integer numFramesBoxed = weaponIdToAnimFrames.get(weaponId);
                        int numFrames = numFramesBoxed != null ? numFramesBoxed : 0;
                        ObjectType mainType = hardpoint ? ObjectType.HARDPOINT : ObjectType.TURRET;
                        ObjectType barrelType = hardpoint ? ObjectType.HARDPOINT_BARREL : ObjectType.TURRET_BARREL;
                        ObjectType underType = hardpoint ? ObjectType.HARDPOINT_UNDER : ObjectType.TURRET_UNDER;

                        for (int frame = 0; frame <= numFrames; frame++) {
                            TextureEntry weaponTexEntry = ssoGlib$lookupWeaponPreloadEntry(mainSkinId, weaponId, type, mainType, frame,
                                    autoGenMarker);
                            if (weaponTexEntry != null) {
                                keptEntries.add(weaponTexEntry);
                            }
                            // 独立判定炮管与底座回退，修复原版误检 weaponTexEntry 导致的漏预载缺陷。
                            TextureEntry weaponBarrelTexEntry = ssoGlib$lookupWeaponPreloadEntry(barrelSkinId, weaponId, type, barrelType, frame,
                                    autoGenMarker);
                            if (weaponBarrelTexEntry != null) {
                                keptEntries.add(weaponBarrelTexEntry);
                            }
                            TextureEntry weaponUnderTexEntry = ssoGlib$lookupWeaponPreloadEntry(underSkinId, weaponId, type, underType, frame,
                                    autoGenMarker);
                            if (weaponUnderTexEntry != null) {
                                keptEntries.add(weaponUnderTexEntry);
                            }
                        }

                        if (weaponSpec.getProjectileSpec() instanceof MissileSpecAPI missileSpec) {
                            if (!missileSpec.getTypeString().contentEquals("MOTE")
                                    && !missileSpec.getTypeString().startsWith("FLARE")) {
                                ShipHullSpecAPI missileHullSpec = missileSpec.getHullSpec();
                                if (missileHullSpec != null) {
                                    TextureEntry missileTexEntry = getTextureDataWithAutoGen(
                                            missileHullSpec.getHullId(), type, ObjectType.MISSILE, 0, autoGenMarker, true);
                                    if (missileTexEntry != null) {
                                        keptEntries.add(missileTexEntry);
                                    }
                                    if (missileSpec.getTypeString().startsWith("MIRV")) {
                                        JSONObject behaviorSpec = missileSpec.getBehaviorJSON();
                                        if (behaviorSpec != null && behaviorSpec.has("projectileSpec")) {
                                            String mirvId = behaviorSpec.optString("projectileSpec");
                                            if (mirvId != null && !mirvId.isEmpty()) {
                                                TextureEntry mirvTexEntry = getTextureDataWithAutoGen(
                                                        mirvId, type, ObjectType.MISSILE, 0, autoGenMarker, true);
                                                if (mirvTexEntry != null) {
                                                    keptEntries.add(mirvTexEntry);
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else if (shadersEnabled && GraphicsLibSettings.preloadAllMaps()) {
            if (isLoadMaterial()) {
                keptMaterialEntries = new LinkedHashSet<>(materialKeyToEntry.values());
            }
            if (isLoadNormal()) {
                keptNormalEntries = new LinkedHashSet<>(normalKeyToEntry.values());
            }
            if (isLoadSurface()) {
                keptSurfaceEntries = new LinkedHashSet<>(surfaceKeyToEntry.values());
            }
        }

        Global.getLogger(TextureData.class).log(Level.INFO, "Unloading...");
        for (TextureDataType type : TextureDataType.values()) {
            Map<String, TextureEntry> map;
            Set<TextureEntry> keptEntries;
            if (type == TextureDataType.MATERIAL_MAP) {
                map = materialKeyToEntry;
                keptEntries = isLoadMaterial() ? keptMaterialEntries : null;
            } else if (type == TextureDataType.NORMAL_MAP) {
                map = normalKeyToEntry;
                keptEntries = isLoadNormal() ? keptNormalEntries : null;
            } else {
                map = surfaceKeyToEntry;
                keptEntries = isLoadSurface() ? keptSurfaceEntries : null;
            }
            for (TextureEntry texEntry : map.values()) {
                if (texEntry == null) {
                    continue;
                }
                if (keptEntries != null) {
                    if (texEntry.alwaysPreload) {
                        keptEntries.add(texEntry);
                    }
                    if (texEntry.autoGen && !GraphicsLibSettings.autoGenNormals()) {
                        keptEntries.remove(texEntry);
                    }
                }
                if (texEntry.sprite != null && texEntry.spriteName != null && texEntry.validToLoad && texEntry.loaded) {
                    if (keptEntries != null && keptEntries.contains(texEntry)) {
                        continue;
                    }
                    int texId = texEntry.sprite.getTextureId();
                    Global.getSettings().unloadTexture(texEntry.spriteName);
                    GlibRuntimeBridge.deleteTexture(texId);
                    texEntry.sprite = null;
                    texEntry.loaded = false;
                    vramUsageBytes -= texEntry.vramSize;
                }
            }
        }
        GlibRuntimeBridge.bumpTextureEpoch();

        int loadedCount = 0;
        if (shadersEnabled && (isLoadMaterial() || isLoadNormal() || isLoadSurface())) {
            Global.getLogger(TextureData.class).log(Level.INFO, "Preloading...");
            Set<String> loadedSpriteNames = new HashSet<>(256);
            for (TextureDataType type : TextureDataType.values()) {
                if ((type == TextureDataType.MATERIAL_MAP && !isLoadMaterial())
                        || (type == TextureDataType.NORMAL_MAP && !isLoadNormal())
                        || (type == TextureDataType.SURFACE_MAP && !isLoadSurface())) {
                    continue;
                }
                Set<TextureEntry> keptEntries;
                if (type == TextureDataType.MATERIAL_MAP) {
                    keptEntries = keptMaterialEntries;
                } else if (type == TextureDataType.NORMAL_MAP) {
                    keptEntries = keptNormalEntries;
                } else {
                    keptEntries = keptSurfaceEntries;
                }
                for (TextureEntry texEntry : keptEntries) {
                    if (texEntry == null || texEntry.loaded || !texEntry.validToLoad
                            || texEntry.spriteName == null || texEntry.spriteName.isEmpty()
                            || (texEntry.autoGen && !GraphicsLibSettings.autoGenNormals())) {
                        continue;
                    }
                    if (loadedSpriteNames.add(texEntry.spriteName)) {
                        try {
                            Global.getSettings().forceMipmapsFor(texEntry.spriteName, true);
                            Global.getSettings().loadTexture(texEntry.spriteName);
                        } catch (IOException | RuntimeException e) {
                            texEntry.validToLoad = false;
                            continue;
                        }
                    }
                    texEntry.sprite = Global.getSettings().getSprite(texEntry.spriteName);
                    if (texEntry.sprite != null && texEntry.sprite.getHeight() >= 1) {
                        if (texEntry.vramSize == 0) {
                            texEntry.vramSize = ssoGlib$estimateSpriteVram(texEntry.sprite);
                        }
                        vramUsageBytes += texEntry.vramSize;
                        texEntry.loaded = true;
                    }
                    loadedCount++;
                    if ((loadedCount % 10) == 0) {
                        ShaderModPlugin.refresh();
                    }
                }
            }
        }

        Global.getLogger(TextureData.class).log(Level.INFO, "VRAM after unload/preload: " + vramUsageBytes + " bytes");
        ci.cancel();
    }

    @Unique
    private static void ssoGlib$ensureAlwaysPreloadIndex() {
        if (TextureDataPreloadState.alwaysPreloadIndexBuilt) {
            return;
        }
        TextureDataPreloadState.alwaysPreloadIndexBuilt = true;
        for (ShipHullSpecAPI hullSpec : Global.getSettings().getAllShipHullSpecs()) {
            if (hullSpec.hasTag(TextureData.ALWAYS_PRELOAD_TAG)) {
                TextureDataPreloadState.alwaysPreloadShipHulls.add(hullSpec.getHullId());
            }
        }
        for (FighterWingSpecAPI wingSpec : Global.getSettings().getAllFighterWingSpecs()) {
            if (!wingSpec.hasTag(TextureData.ALWAYS_PRELOAD_TAG)) {
                continue;
            }
            ShipVariantAPI wingVariant = wingSpec.getVariant();
            if (wingVariant != null && wingVariant.getHullSpec() != null) {
                TextureDataPreloadState.alwaysPreloadFighterHulls.add(wingVariant.getHullSpec().getHullId());
            }
        }
        for (WeaponSpecAPI weaponSpec : Global.getSettings().getActuallyAllWeaponSpecs()) {
            if (weaponSpec.hasTag(TextureData.ALWAYS_PRELOAD_TAG)) {
                TextureDataPreloadState.alwaysPreloadWeapons.add(weaponSpec.getWeaponId());
            }
            if (weaponSpec.getProjectileSpec() instanceof MissileSpecAPI missileSpec) {
                ShipHullSpecAPI hullSpec = missileSpec.getHullSpec();
                if (hullSpec != null && hullSpec.hasTag(TextureData.ALWAYS_PRELOAD_TAG)) {
                    TextureDataPreloadState.alwaysPreloadMissileHulls.add(hullSpec.getHullId());
                }
            }
        }
    }

    @Unique
    private static @Nullable JSONObject ssoGlib$loadAllHullStyles() {
        JSONObject styleJson;
        try {
            styleJson = Global.getSettings().loadJSON("data/config/hull_styles.json", true);
        } catch (IOException | JSONException | RuntimeException ex) {
            styleJson = null;
        }
        if (styleJson != null) {
            Iterator<?> iter = styleJson.keys();
            while (iter.hasNext()) {
                Object rawKey = iter.next();
                if (rawKey instanceof String key) {
                    allHullStyles.add(key);
                }
            }
        } else {
            Global.getLogger(TextureData.class).log(Level.WARN, "Failed to load hull styles JSON!");
        }
        return styleJson;
    }

    @Unique
    private static List<NormalBakeExecutor.SpecCandidate> ssoGlib$collectSpecCandidates(List<String> enabledModPaths) {
        List<NormalBakeExecutor.SpecCandidate> candidates = new ArrayList<>(12288);
        int progressCounter = 0;

        List<ShipHullSpecAPI> allShipHullSpecs = Global.getSettings().getAllShipHullSpecs();
        List<WeaponSpecAPI> allWeaponSpecs = Global.getSettings().getActuallyAllWeaponSpecs();

        Set<String> pendingBaseHullIds = new LinkedHashSet<>(allShipHullSpecs.size());
        for (ShipHullSpecAPI hullSpec : allShipHullSpecs) {
            if (hullSpec.isDefaultDHull()) {
                continue;
            }
            String baseHull = hullSpec.getBaseHullId();
            if (baseHull != null && !baseHull.isEmpty()
                    && !baseHullIdToHullStyle.containsKey(baseHull)
                    && !TextureDataPreloadState.missingShipJsonHulls.contains(baseHull)) {
                pendingBaseHullIds.add(baseHull);
            }
        }

        Set<String> pendingWeaponIds = new LinkedHashSet<>(allWeaponSpecs.size());
        Set<String> pendingMirvIds = new LinkedHashSet<>(64);
        for (WeaponSpecAPI weaponSpec : allWeaponSpecs) {
            String weaponId = weaponSpec.getWeaponId();
            if (weaponId != null && !weaponId.isEmpty()) {
                pendingWeaponIds.add(weaponId);
            }
            if (weaponSpec.getProjectileSpec() instanceof MissileSpecAPI missileSpec) {
                if (!missileSpec.getTypeString().contentEquals("MOTE")
                        && !missileSpec.getTypeString().startsWith("FLARE")
                        && missileSpec.getHullSpec() != null
                        && missileSpec.getTypeString().startsWith("MIRV")) {
                    JSONObject behaviorSpec = missileSpec.getBehaviorJSON();
                    if (behaviorSpec != null && behaviorSpec.has("projectileSpec")) {
                        Object rawMirvId = behaviorSpec.opt("projectileSpec");
                        if (rawMirvId instanceof String mirvId && !mirvId.isEmpty()) {
                            pendingMirvIds.add(mirvId);
                        }
                    }
                }
            }
        }

        SpecJsonMetadataReader.BatchResult specBatch = SpecJsonMetadataReader.readBatchForModPaths(
                enabledModPaths,
                new ArrayList<>(pendingBaseHullIds),
                new ArrayList<>(pendingWeaponIds),
                new ArrayList<>(pendingMirvIds)
        );

        JSONObject styleJson = ssoGlib$loadAllHullStyles();
        if (styleJson != null) {
            Iterator<?> iter = styleJson.keys();
            while (iter.hasNext()) {
                Object rawKey = iter.next();
                if (!(rawKey instanceof String key)) {
                    continue;
                }
                JSONObject styleObj;
                try {
                    styleObj = styleJson.getJSONObject(key);
                } catch (JSONException e) {
                    Global.getLogger(TextureData.class).log(Level.ERROR, "JSON error for hull style " + key + ": " + e.getMessage());
                    continue;
                }
                ssoGlib$addCoverCandidate(candidates, key, styleObj, "slotCoverSmallTurret", ObjectType.TURRET_COVER_SMALL);
                ssoGlib$addCoverCandidate(candidates, key, styleObj, "slotCoverSmallHardpoint", ObjectType.HARDPOINT_COVER_SMALL);
                ssoGlib$addCoverCandidate(candidates, key, styleObj, "slotCoverMediumTurret", ObjectType.TURRET_COVER_MEDIUM);
                ssoGlib$addCoverCandidate(candidates, key, styleObj, "slotCoverMediumHardpoint", ObjectType.HARDPOINT_COVER_MEDIUM);
                ssoGlib$addCoverCandidate(candidates, key, styleObj, "slotCoverLargeTurret", ObjectType.TURRET_COVER_LARGE);
                ssoGlib$addCoverCandidate(candidates, key, styleObj, "slotCoverLargeHardpoint", ObjectType.HARDPOINT_COVER_LARGE);

                progressCounter++;
                if ((progressCounter % 32) == 0) {
                    ShaderModPlugin.refresh();
                }
            }
        }

        // 预建战机 wing 索引，消除全量舰船循环内层 O(N*M) 遍历。
        Map<String, FighterWingSpecAPI> wingByHullId = new HashMap<>(512);
        for (FighterWingSpecAPI wingSpec : Global.getSettings().getAllFighterWingSpecs()) {
            ShipVariantAPI wingVariant = wingSpec.getVariant();
            if (wingVariant != null && wingVariant.getHullSpec() != null) {
                wingByHullId.putIfAbsent(wingVariant.getHullSpec().getHullId(), wingSpec);
            }
        }

        Set<String> fighterSkinsPlayerNpc = new HashSet<>(Global.getSettings().getSpriteKeys("fighterSkinsPlayerAndNPC"));
        Set<String> fighterSkinsPlayer = new HashSet<>(Global.getSettings().getSpriteKeys("fighterSkinsPlayerOnly"));
        Map<String, List<String>> fighterSkinsByHullId = ssoGlib$indexFighterSkins(fighterSkinsPlayerNpc, fighterSkinsPlayer);

        for (ShipHullSpecAPI hullSpec : allShipHullSpecs) {
            if (hullSpec.isDefaultDHull()) {
                continue;
            }
            String key = hullSpec.getHullId();
            boolean autoGenOverride = hullSpec.hasTag(TextureData.AUTOGEN_OVERRIDE_TAG);
            boolean autoGenAllowed = !hullSpec.hasTag(TextureData.NO_AUTOGEN_TAG);
            boolean isFighter = false;
            if (hullSpec.getHullSize() == HullSize.FIGHTER) {
                FighterWingSpecAPI wingSpec = wingByHullId.get(key);
                if (wingSpec != null) {
                    autoGenOverride |= wingSpec.hasTag(TextureData.AUTOGEN_OVERRIDE_TAG);
                    autoGenAllowed &= !wingSpec.hasTag(TextureData.NO_AUTOGEN_TAG);
                    isFighter = true;
                }
            }

            ssoGlib$addCandidate(candidates, key, hullSpec.getSpriteName(), ObjectType.SHIP, 0, autoGenAllowed, autoGenOverride);

            if (isFighter) {
                List<String> skinKeys = fighterSkinsByHullId.get(key);
                if (skinKeys != null) {
                    for (String skinKey : skinKeys) {
                        String skinSpriteName = null;
                        if (fighterSkinsPlayerNpc.contains(skinKey)) {
                            skinSpriteName = Global.getSettings().getSpriteName("fighterSkinsPlayerAndNPC", skinKey);
                        }
                        if ((skinSpriteName == null || skinSpriteName.isEmpty()) && fighterSkinsPlayer.contains(skinKey)) {
                            skinSpriteName = Global.getSettings().getSpriteName("fighterSkinsPlayerOnly", skinKey);
                        }
                        ssoGlib$addCandidate(candidates, skinKey, skinSpriteName, ObjectType.SHIP, 0, autoGenAllowed, autoGenOverride);
                    }
                }
            }

            String baseHull = hullSpec.getBaseHullId();
            if (!baseHullIdToHullStyle.containsKey(baseHull) && !TextureDataPreloadState.missingShipJsonHulls.contains(baseHull)) {
                SpecJsonMetadataReader.ShipStyleResult shipMeta = specBatch.shipStyles().get(baseHull);
                if (shipMeta != null && shipMeta.foundOnDisk() && !shipMeta.parseError()) {
                    String shipStyle = shipMeta.style();
                    if (shipStyle != null) {
                        baseHullIdToHullStyle.put(baseHull, shipStyle);
                    } else {
                        TextureDataPreloadState.missingShipJsonHulls.add(baseHull);
                    }
                } else {
                    JSONObject shipJson;
                    try {
                        shipJson = Global.getSettings().loadJSON("data/hulls/" + baseHull + ".ship");
                    } catch (IOException | JSONException | RuntimeException ex) {
                        shipJson = null;
                    }
                    if (shipJson != null && shipJson.has("style")) {
                        try {
                            baseHullIdToHullStyle.put(baseHull, shipJson.getString("style"));
                        } catch (JSONException e) {
                            Global.getLogger(TextureData.class).log(Level.ERROR, "JSON error for hull " + baseHull + ": " + e.getMessage());
                        }
                    } else {
                        TextureDataPreloadState.missingShipJsonHulls.add(baseHull);
                    }
                }
            }

            progressCounter++;
            if ((progressCounter % 32) == 0) {
                ShaderModPlugin.refresh();
            }
        }

        Set<String> weaponSkinsPlayerNpc = new HashSet<>(Global.getSettings().getSpriteKeys("weaponSkinsPlayerAndNPC"));
        Set<String> weaponSkinsPlayer = new HashSet<>(Global.getSettings().getSpriteKeys("weaponSkinsPlayerOnly"));
        Map<String, List<String>> weaponSkinsByWeaponId = ssoGlib$indexWeaponSkins(weaponSkinsPlayerNpc, weaponSkinsPlayer);

        for (WeaponSpecAPI weaponSpec : allWeaponSpecs) {
            String key = weaponSpec.getWeaponId();
            boolean autoGenOverride = weaponSpec.hasTag(TextureData.AUTOGEN_OVERRIDE_TAG);
            boolean autoGenAllowed = !weaponSpec.hasTag(TextureData.NO_AUTOGEN_TAG);

            String turretSpriteName = weaponSpec.getTurretSpriteName();
            String turretUnderSpriteName = weaponSpec.getTurretUnderSpriteName();
            String hardpointSpriteName = weaponSpec.getHardpointSpriteName();
            String hardpointUnderSpriteName = weaponSpec.getHardpointUnderSpriteName();

            ssoGlib$addCandidate(candidates, key, turretSpriteName, ObjectType.TURRET, 0, autoGenAllowed, autoGenOverride);
            ssoGlib$addCandidate(candidates, key, turretUnderSpriteName, ObjectType.TURRET_UNDER, 0, autoGenAllowed, autoGenOverride);
            ssoGlib$addCandidate(candidates, key, hardpointSpriteName, ObjectType.HARDPOINT, 0, autoGenAllowed, autoGenOverride);
            ssoGlib$addCandidate(candidates, key, hardpointUnderSpriteName, ObjectType.HARDPOINT_UNDER, 0, autoGenAllowed, autoGenOverride);

            SpecJsonMetadataReader.WeaponMetaResult weaponMeta = specBatch.weaponMetas().get(key);
            if (weaponMeta != null && weaponMeta.foundOnDisk() && !weaponMeta.parseError()) {
                if (weaponMeta.turretGunSprite() != null) {
                    ssoGlib$addCandidate(candidates, key, weaponMeta.turretGunSprite(),
                            ObjectType.TURRET_BARREL, 0, autoGenAllowed, autoGenOverride);
                }
                if (weaponMeta.hardpointGunSprite() != null) {
                    ssoGlib$addCandidate(candidates, key, weaponMeta.hardpointGunSprite(),
                            ObjectType.HARDPOINT_BARREL, 0, autoGenAllowed, autoGenOverride);
                }
                Integer weaponNumFrames = weaponMeta.numFrames();
                if (weaponNumFrames != null) {
                    int numFrames = weaponNumFrames;
                    for (int frame = 1; frame < numFrames; frame++) {
                        ssoGlib$addCandidate(candidates, key, turretSpriteName, ObjectType.TURRET, frame, autoGenAllowed, autoGenOverride);
                        ssoGlib$addCandidate(candidates, key, hardpointSpriteName, ObjectType.HARDPOINT, frame, autoGenAllowed, autoGenOverride);
                    }
                    weaponIdToAnimFrames.put(key, numFrames);
                } else {
                    weaponIdToAnimFrames.put(key, 0);
                }
            } else {
                JSONObject weaponJson = ssoGlib$tryLoadJson("data/weapons/" + key + ".wpn");
                if (weaponJson == null) {
                    weaponJson = ssoGlib$tryLoadJson("data/shipsystems/wpn/" + key + ".wpn");
                }
                if (weaponJson != null) {
                    if (weaponJson.has("turretGunSprite")) {
                        try {
                            ssoGlib$addCandidate(candidates, key, weaponJson.getString("turretGunSprite"),
                                    ObjectType.TURRET_BARREL, 0, autoGenAllowed, autoGenOverride);
                        } catch (JSONException e) {
                            Global.getLogger(TextureData.class).log(Level.ERROR, "JSON error for weapon " + key + ": " + e.getMessage());
                        }
                    }
                    if (weaponJson.has("hardpointGunSprite")) {
                        try {
                            ssoGlib$addCandidate(candidates, key, weaponJson.getString("hardpointGunSprite"),
                                    ObjectType.HARDPOINT_BARREL, 0, autoGenAllowed, autoGenOverride);
                        } catch (JSONException e) {
                            Global.getLogger(TextureData.class).log(Level.ERROR, "JSON error for weapon " + key + ": " + e.getMessage());
                        }
                    }
                    if (weaponJson.has("numFrames")) {
                        try {
                            int numFrames = weaponJson.getInt("numFrames");
                            for (int frame = 1; frame < numFrames; frame++) {
                                ssoGlib$addCandidate(candidates, key, turretSpriteName, ObjectType.TURRET, frame, autoGenAllowed, autoGenOverride);
                                ssoGlib$addCandidate(candidates, key, hardpointSpriteName, ObjectType.HARDPOINT, frame, autoGenAllowed,
                                        autoGenOverride);
                            }
                            weaponIdToAnimFrames.put(key, numFrames);
                        } catch (JSONException e) {
                            Global.getLogger(TextureData.class).log(Level.ERROR, "JSON error for weapon " + key + ": " + e.getMessage());
                        }
                    } else {
                        weaponIdToAnimFrames.put(key, 0);
                    }
                } else {
                    Global.getLogger(TextureData.class).log(Level.WARN, "Failed to find JSON for weapon " + key);
                }
            }

            List<String> skinKeys = weaponSkinsByWeaponId.get(key);
            if (skinKeys != null) {
                for (String skinKey : skinKeys) {
                    String skinSpriteName = null;
                    if (weaponSkinsPlayerNpc.contains(skinKey)) {
                        skinSpriteName = Global.getSettings().getSpriteName("weaponSkinsPlayerAndNPC", skinKey);
                    }
                    if ((skinSpriteName == null || skinSpriteName.isEmpty()) && weaponSkinsPlayer.contains(skinKey)) {
                        skinSpriteName = Global.getSettings().getSpriteName("weaponSkinsPlayerOnly", skinKey);
                    }
                    if (skinSpriteName == null || skinSpriteName.isEmpty()) {
                        continue;
                    }
                    if (skinKey.endsWith(":" + WeaponSkinType.TURRET.name())) {
                        ssoGlib$addCandidate(candidates, skinKey, skinSpriteName, ObjectType.TURRET, 0, autoGenAllowed, autoGenOverride);
                    } else if (skinKey.endsWith(":" + WeaponSkinType.TURRET_BARRELS.name())) {
                        ssoGlib$addCandidate(candidates, skinKey, skinSpriteName, ObjectType.TURRET_BARREL, 0, autoGenAllowed, autoGenOverride);
                    } else if (skinKey.endsWith(":" + WeaponSkinType.HARDPOINT.name())) {
                        ssoGlib$addCandidate(candidates, skinKey, skinSpriteName, ObjectType.HARDPOINT, 0, autoGenAllowed, autoGenOverride);
                    } else if (skinKey.endsWith(":" + WeaponSkinType.HARDPOINT_BARRELS.name())) {
                        ssoGlib$addCandidate(candidates, skinKey, skinSpriteName, ObjectType.HARDPOINT_BARREL, 0, autoGenAllowed, autoGenOverride);
                    } else if (skinKey.endsWith(":" + WeaponSkinType.UNDER.name())) {
                        ssoGlib$addCandidate(candidates, skinKey, skinSpriteName, ObjectType.TURRET_UNDER, 0, autoGenAllowed, autoGenOverride);
                        ssoGlib$addCandidate(candidates, skinKey, skinSpriteName, ObjectType.HARDPOINT_UNDER, 0, autoGenAllowed, autoGenOverride);
                    }
                }
            }

            if (weaponSpec.getProjectileSpec() instanceof MissileSpecAPI missileSpec) {
                if (!missileSpec.getTypeString().contentEquals("MOTE")
                        && !missileSpec.getTypeString().startsWith("FLARE")) {
                    ShipHullSpecAPI missileHull = missileSpec.getHullSpec();
                    if (missileHull != null) {
                        String missileKey = missileHull.getHullId();
                        ssoGlib$addCandidate(candidates, missileKey, missileHull.getSpriteName(),
                                ObjectType.MISSILE, 0, autoGenAllowed, autoGenOverride);

                        if (missileSpec.getTypeString().startsWith("MIRV")) {
                            JSONObject behaviorSpec = missileSpec.getBehaviorJSON();
                            if (behaviorSpec != null && behaviorSpec.has("projectileSpec")) {
                                String mirvKey = null;
                                try {
                                    mirvKey = behaviorSpec.getString("projectileSpec");
                                } catch (JSONException e) {
                                    Global.getLogger(TextureData.class).log(Level.ERROR,
                                            "JSON error for missile " + missileKey + ": " + e.getMessage());
                                }
                                if (mirvKey != null) {
                                    SpecJsonMetadataReader.ProjSpriteResult mirvMeta = specBatch.projSprites().get(mirvKey);
                                    if (mirvMeta != null && mirvMeta.foundOnDisk() && !mirvMeta.parseError()) {
                                        if (mirvMeta.sprite() != null) {
                                            ssoGlib$addCandidate(candidates, mirvKey, mirvMeta.sprite(),
                                                    ObjectType.MISSILE, 0, autoGenAllowed, autoGenOverride);
                                        }
                                    } else {
                                        JSONObject mirvJson = ssoGlib$tryLoadJson("data/weapons/proj/" + mirvKey + ".proj");
                                        if (mirvJson == null) {
                                            mirvJson = ssoGlib$tryLoadJson("data/shipsystems/proj/" + mirvKey + ".proj");
                                        }
                                        if (mirvJson != null) {
                                            if (mirvJson.has("sprite")) {
                                                try {
                                                    ssoGlib$addCandidate(candidates, mirvKey, mirvJson.getString("sprite"),
                                                            ObjectType.MISSILE, 0, autoGenAllowed, autoGenOverride);
                                                } catch (JSONException e) {
                                                    Global.getLogger(TextureData.class).log(Level.ERROR,
                                                            "JSON error for MIRV " + mirvKey + ": " + e.getMessage());
                                                }
                                            }
                                        } else {
                                            Global.getLogger(TextureData.class).log(Level.WARN, "Failed to find JSON for MIRV " + mirvKey);
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            progressCounter++;
            if ((progressCounter % 32) == 0) {
                ShaderModPlugin.refresh();
            }
        }

        return candidates;
    }

    @Unique
    private static void ssoGlib$linkExistingMnsMaps(List<NormalBakeExecutor.SpecCandidate> candidates) {
        ObjectType[] allTypes = ObjectType.values();
        boolean loadMat = isLoadMaterial();
        boolean loadNorm = isLoadNormal();
        boolean loadSurf = isLoadSurface();

        for (NormalBakeExecutor.SpecCandidate candidate : candidates) {
            ObjectType type = allTypes[candidate.typeOrdinal()];
            String key = candidate.key();
            String spriteName = candidate.spriteName();
            int frame = candidate.frame();
            String dataKey = getTextureDataKey(key, type, frame);
            if (dataKey == null) {
                continue;
            }

            if (loadMat) {
                TextureEntry entry = materialKeyToEntry.get(dataKey);
                if (entry == null) {
                    entry = materialSpriteNameToEntry.get(spriteName);
                    if (entry != null) {
                        materialKeyToEntry.put(dataKey, entry);
                        if (entry.spriteName != null && !spriteName.isEmpty()) {
                            mnsSpritePathSet.add(entry.spriteName);
                        }
                    }
                } else {
                    materialSpriteNameToEntry.put(spriteName, entry);
                }
            }

            if (loadNorm) {
                TextureEntry entry = normalKeyToEntry.get(dataKey);
                if (entry != null && entry.autoGen) {
                    entry = null;
                }
                if (entry == null) {
                    entry = normalSpriteNameToEntry.get(spriteName);
                    if (entry != null) {
                        normalKeyToEntry.put(dataKey, entry);
                        if (entry.spriteName != null && !spriteName.isEmpty()) {
                            mnsSpritePathSet.add(entry.spriteName);
                        }
                    }
                } else {
                    normalSpriteNameToEntry.put(spriteName, entry);
                }
            }

            if (loadSurf) {
                TextureEntry entry = surfaceKeyToEntry.get(dataKey);
                if (entry == null) {
                    entry = surfaceSpriteNameToEntry.get(spriteName);
                    if (entry != null) {
                        surfaceKeyToEntry.put(dataKey, entry);
                        if (entry.spriteName != null && !spriteName.isEmpty()) {
                            mnsSpritePathSet.add(entry.spriteName);
                        }
                    }
                } else {
                    surfaceSpriteNameToEntry.put(spriteName, entry);
                }
            }
        }
    }

    @Unique
    private static void ssoGlib$performParallelNormalBake(List<NormalBakeExecutor.SpecCandidate> candidates,
                                                          List<String> enabledModPaths) {
        ObjectType[] allTypes = ObjectType.values();
        // 按源贴图路径去重，同一源贴图的首个条目决定缓存文件名，其余条目共享同一个 TextureEntry。
        Map<String, List<NormalBakeExecutor.SpecCandidate>> missingBySprite = new LinkedHashMap<>(4096);

        for (NormalBakeExecutor.SpecCandidate candidate : candidates) {
            if (!candidate.autoGenAllowed()) {
                continue;
            }
            ObjectType type = allTypes[candidate.typeOrdinal()];
            String dataKey = getTextureDataKey(candidate.key(), type, candidate.frame());
            if (dataKey == null) {
                continue;
            }
            TextureEntry existing = normalKeyToEntry.get(dataKey);
            if (existing != null && !existing.autoGen) {
                normalSpriteNameToEntry.putIfAbsent(candidate.spriteName(), existing);
                continue;
            }
            TextureEntry bySprite = normalSpriteNameToEntry.get(candidate.spriteName());
            if (bySprite != null) {
                normalKeyToEntry.put(dataKey, bySprite);
                if (bySprite.spriteName != null) {
                    mnsSpritePathSet.add(bySprite.spriteName);
                }
                continue;
            }
            missingBySprite.computeIfAbsent(candidate.spriteName(), k -> new ArrayList<>(2)).add(candidate);
        }

        if (missingBySprite.isEmpty()) {
            ssoGlib$LOGGER.info("[SSO-GraphicsLib] 无需自动生成法线贴图");
            return;
        }

        List<NormalBakeExecutor.BakeTask> tasks = new ArrayList<>(missingBySprite.size());
        List<List<NormalBakeExecutor.SpecCandidate>> groups = new ArrayList<>(missingBySprite.size());
        Set<String> seenCacheRelPaths = new HashSet<>(missingBySprite.size());
        List<List<NormalBakeExecutor.SpecCandidate>> collidedGroups = null;
        for (Map.Entry<String, List<NormalBakeExecutor.SpecCandidate>> entry : missingBySprite.entrySet()) {
            List<NormalBakeExecutor.SpecCandidate> group = entry.getValue();
            NormalBakeExecutor.SpecCandidate primary = group.get(0);
            ObjectType primaryType = allTypes[primary.typeOrdinal()];
            String cacheRelPath = filePathForCache(primary.key(), primaryType, primary.frame());
            if (!seenCacheRelPaths.add(cacheRelPath)) {
                ssoGlib$LOGGER.warn("[SSO-GraphicsLib] 检测到不同源贴图映射到同一法线缓存路径，改为串行回退: "
                        + cacheRelPath + " <- " + entry.getKey());
                if (collidedGroups == null) {
                    collidedGroups = new ArrayList<>(4);
                }
                collidedGroups.add(group);
                continue;
            }
            tasks.add(new NormalBakeExecutor.BakeTask(entry.getKey(), cacheRelPath));
            groups.add(group);
        }

        String graphicsLibPath = ssoGlib$resolveGraphicsLibPath();

        long bakeStartNanos = System.nanoTime();
        List<NormalBakeExecutor.BakeResult> results = NormalBakeExecutor.executeBatchForModPaths(
                tasks,
                graphicsLibPath,
                enabledModPaths,
                !invalidateCache,
                ShaderModPlugin::refresh
        );
        long bakeMs = (System.nanoTime() - bakeStartNanos) / 1_000_000L;

        boolean preloadAll = GraphicsLibSettings.preloadAllMaps();
        int cacheHitCount = 0;
        int adoptedCount = 0;
        int bakedCount = 0;
        int fallbackCount = 0;
        int skippedUploadCount = 0;

        for (int i = 0; i < results.size(); i++) {
            NormalBakeExecutor.BakeResult result = results.get(i);
            List<NormalBakeExecutor.SpecCandidate> group = groups.get(i);
            NormalBakeExecutor.SpecCandidate primary = group.get(0);
            ObjectType primaryType = allTypes[primary.typeOrdinal()];
            String cacheRelPath = result.task().cacheRelPath();
            boolean forceLoad = ssoGlib$isForceLoad(primary.key(), primaryType);

            TextureEntry created = null;
            if (result.isReadyOnDisk()) {
                NormalBakeExecutor.BakeStatus status = result.status();
                if (status == NormalBakeExecutor.BakeStatus.CACHE_HIT) {
                    cacheHitCount++;
                } else if (status == NormalBakeExecutor.BakeStatus.LEGACY_CACHE_ADOPTED) {
                    adoptedCount++;
                } else if (status == NormalBakeExecutor.BakeStatus.BAKED) {
                    bakedCount++;
                }
                if (preloadAll || forceLoad) {
                    SpriteAPI loadedSprite = ssoGlib$reloadSpriteTexture(
                            cacheRelPath, result.status() == NormalBakeExecutor.BakeStatus.BAKED);
                    if (loadedSprite != null) {
                        created = new TextureEntry(loadedSprite, cacheRelPath, 1f, !primary.autoGenOverride(), true, true, forceLoad);
                        if (created.vramSize == 0) {
                            created.vramSize = PngHeaderReader.estimateVramBytes(result.width(), result.height());
                        }
                    }
                } else {
                    // 非预加载模式下直接以未加载状态注册，避免无意义的 PNG 解码、显存上传与立即删除。
                    created = new TextureEntry(null, cacheRelPath, 1f, !primary.autoGenOverride(), true, false, false);
                    created.vramSize = PngHeaderReader.estimateVramBytes(result.width(), result.height());
                    skippedUploadCount++;
                }
            } else {
                fallbackCount++;
                TextureDataPreloadState.bypassAutoGenSingle = true;
                SpriteAPI fallbackSprite;
                try {
                    fallbackSprite = autoGenNormalMap(result.task().spritePath(), primary.key(), primaryType, primary.frame());
                } finally {
                    TextureDataPreloadState.bypassAutoGenSingle = false;
                }
                if (fallbackSprite != null) {
                    created = new TextureEntry(fallbackSprite, cacheRelPath, 1f, !primary.autoGenOverride(), true, true, forceLoad);
                    if (!preloadAll && !forceLoad) {
                        int texId = created.sprite.getTextureId();
                        Global.getSettings().unloadTexture(created.spriteName);
                        GlibRuntimeBridge.deleteTexture(texId);
                        created.sprite = null;
                        created.loaded = false;
                        vramUsageBytes -= created.vramSize;
                    }
                }
            }

            if (created != null) {
                normalSpriteNameToEntry.put(result.task().spritePath(), created);
                if (created.spriteName != null) {
                    mnsSpritePathSet.add(created.spriteName);
                }
                for (NormalBakeExecutor.SpecCandidate member : group) {
                    ObjectType memberType = allTypes[member.typeOrdinal()];
                    String memberKey = getTextureDataKey(member.key(), memberType, member.frame());
                    if (memberKey != null) {
                        normalKeyToEntry.put(memberKey, created);
                    }
                }
            }

            if ((i & 63) == 0) {
                ShaderModPlugin.refresh();
            }
        }

        if (collidedGroups != null) {
            for (List<NormalBakeExecutor.SpecCandidate> group : collidedGroups) {
                NormalBakeExecutor.SpecCandidate primary = group.get(0);
                ObjectType primaryType = allTypes[primary.typeOrdinal()];
                String cacheRelPath = filePathForCache(primary.key(), primaryType, primary.frame());
                boolean forceLoad = ssoGlib$isForceLoad(primary.key(), primaryType);
                fallbackCount++;
                TextureDataPreloadState.bypassAutoGenSingle = true;
                SpriteAPI fallbackSprite;
                try {
                    fallbackSprite = autoGenNormalMap(primary.spriteName(), primary.key(), primaryType, primary.frame());
                } finally {
                    TextureDataPreloadState.bypassAutoGenSingle = false;
                }
                if (fallbackSprite != null) {
                    TextureEntry created = new TextureEntry(fallbackSprite, cacheRelPath, 1f, !primary.autoGenOverride(), true, true, forceLoad);
                    if (!preloadAll && !forceLoad) {
                        int texId = created.sprite.getTextureId();
                        Global.getSettings().unloadTexture(created.spriteName);
                        GlibRuntimeBridge.deleteTexture(texId);
                        created.sprite = null;
                        created.loaded = false;
                        vramUsageBytes -= created.vramSize;
                    }
                    normalSpriteNameToEntry.put(primary.spriteName(), created);
                    if (created.spriteName != null) {
                        mnsSpritePathSet.add(created.spriteName);
                    }
                    for (NormalBakeExecutor.SpecCandidate member : group) {
                        ObjectType memberType = allTypes[member.typeOrdinal()];
                        String memberKey = getTextureDataKey(member.key(), memberType, member.frame());
                        if (memberKey != null) {
                            normalKeyToEntry.put(memberKey, created);
                        }
                    }
                }
            }
        }

        ssoGlib$LOGGER.info("[SSO-GraphicsLib] 并行法线烘焙完成: 总计=" + results.size()
                + ", 增量命中=" + cacheHitCount
                + ", 收编旧缓存=" + adoptedCount
                + ", CPU烘焙=" + bakedCount
                + ", GL回退=" + fallbackCount
                + ", 免上传注册=" + skippedUploadCount
                + ", 耗时=" + bakeMs + "ms");
    }

    @Unique
    private static @Nullable SpriteAPI ssoGlib$reloadSpriteTexture(String cacheRelPath, boolean forceReplaceExisting) {
        SpriteAPI existing = Global.getSettings().getSprite(cacheRelPath);
        if (existing != null && existing.getHeight() >= 1) {
            if (!forceReplaceExisting) {
                return existing;
            }
            int texId = existing.getTextureId();
            vramUsageBytes -= ssoGlib$estimateSpriteVram(existing);
            Global.getSettings().unloadTexture(cacheRelPath);
            GlibRuntimeBridge.deleteTexture(texId);
        }
        try {
            Global.getSettings().forceMipmapsFor(cacheRelPath, true);
            Global.getSettings().loadTexture(cacheRelPath);
        } catch (IOException | RuntimeException e) {
            Global.getLogger(TextureData.class).log(Level.ERROR,
                    "Failed to load cached normal map " + cacheRelPath + ": " + e.getMessage());
            return null;
        }
        SpriteAPI loaded = Global.getSettings().getSprite(cacheRelPath);
        if (loaded != null && loaded.getHeight() >= 1) {
            vramUsageBytes += ssoGlib$estimateSpriteVram(loaded);
            return loaded;
        }
        Global.getLogger(TextureData.class).log(Level.WARN,
                "Loaded normal map sprite is empty or missing for " + cacheRelPath);
        return null;
    }

    @Unique
    private static List<String> ssoGlib$collectEnabledModPaths(List<ModSpecAPI> enabledMods) {
        List<String> paths = new ArrayList<>(enabledMods.size());
        for (ModSpecAPI mod : enabledMods) {
            String pathStr = mod.getPath();
            if (pathStr != null && !pathStr.isEmpty()) {
                paths.add(pathStr);
            }
        }
        return paths;
    }

    @Unique
    private static @Nullable String ssoGlib$resolveGraphicsLibPath() {
        ModSpecAPI spec = Global.getSettings().getModManager().getModSpec("shaderLib");
        if (spec == null || spec.getPath() == null || spec.getPath().isEmpty()) {
            return null;
        }
        return spec.getPath();
    }

    @Unique
    private static void ssoGlib$addCoverCandidate(List<NormalBakeExecutor.SpecCandidate> candidates,
                                                  String styleKey,
                                                  JSONObject styleObj,
                                                  String fieldName,
                                                  ObjectType objectType) {
        if (!styleObj.has(fieldName)) {
            return;
        }
        try {
            ssoGlib$addCandidate(candidates, styleKey, styleObj.getString(fieldName), objectType, 0, true, false);
        } catch (JSONException e) {
            Global.getLogger(TextureData.class).log(Level.ERROR, "JSON error for hull style " + styleKey + ": " + e.getMessage());
        }
    }

    @Unique
    private static void ssoGlib$addCandidate(List<NormalBakeExecutor.SpecCandidate> candidates,
                                             @Nullable String key,
                                             @Nullable String spriteName,
                                             ObjectType type,
                                             int frame,
                                             boolean autoGenAllowed,
                                             boolean autoGenOverride) {
        if (key == null || key.isEmpty() || spriteName == null || spriteName.isEmpty()) {
            return;
        }
        String resolvedSprite = frame > 0 ? getAnimNameForFrame(spriteName, frame) : spriteName;
        candidates.add(new NormalBakeExecutor.SpecCandidate(
                key,
                resolvedSprite,
                type.ordinal(),
                frame,
                autoGenAllowed,
                autoGenOverride
        ));
    }

    @Unique
    private static @Nullable JSONObject ssoGlib$tryLoadJson(String path) {
        try {
            return Global.getSettings().loadJSON(path);
        } catch (IOException | JSONException | RuntimeException ex) {
            return null;
        }
    }

    @Unique
    private static Map<String, List<String>> ssoGlib$indexFighterSkins(Set<String> npcSkins, Set<String> playerSkins) {
        Set<String> allSkinKeys = new LinkedHashSet<>(npcSkins.size() + playerSkins.size());
        allSkinKeys.addAll(npcSkins);
        allSkinKeys.addAll(playerSkins);
        Map<String, List<String>> byHullId = new HashMap<>();
        for (String skinKey : allSkinKeys) {
            for (String hullStyle : allHullStyles) {
                int suffixLen = hullStyle.length() + 1;
                if (skinKey.length() > suffixLen
                        && skinKey.charAt(skinKey.length() - suffixLen) == '_'
                        && skinKey.endsWith(hullStyle)) {
                    String hullId = skinKey.substring(0, skinKey.length() - suffixLen);
                    byHullId.computeIfAbsent(hullId, k -> new ArrayList<>(2)).add(skinKey);
                }
            }
        }
        return byHullId;
    }

    @Unique
    private static Map<String, List<String>> ssoGlib$indexWeaponSkins(Set<String> npcSkins, Set<String> playerSkins) {
        Set<String> allSkinKeys = new LinkedHashSet<>(npcSkins.size() + playerSkins.size());
        allSkinKeys.addAll(npcSkins);
        allSkinKeys.addAll(playerSkins);
        Map<String, List<String>> byWeaponId = new HashMap<>();
        for (String skinKey : allSkinKeys) {
            int firstColon = skinKey.indexOf(':');
            int lastColon = skinKey.lastIndexOf(':');
            if (firstColon <= 0 || lastColon <= firstColon + 1) {
                continue;
            }
            String hullStyle = skinKey.substring(firstColon + 1, lastColon);
            if (!allHullStyles.contains(hullStyle)) {
                continue;
            }
            String weaponId = skinKey.substring(0, firstColon);
            byWeaponId.computeIfAbsent(weaponId, k -> new ArrayList<>(4)).add(skinKey);
        }
        return byWeaponId;
    }

    @Unique
    private static boolean ssoGlib$isForceLoad(String key, ObjectType type) {
        if (type == ObjectType.SHIP) {
            return isAlwaysPreload(key, "ship");
        }
        if (type == ObjectType.TURRET) {
            return isAlwaysPreload(key, "turret");
        }
        if (type == ObjectType.TURRET_BARREL) {
            return isAlwaysPreload(key, "turretbarrel");
        }
        if (type == ObjectType.TURRET_UNDER) {
            return isAlwaysPreload(key, "turretunder");
        }
        if (type == ObjectType.HARDPOINT) {
            return isAlwaysPreload(key, "hardpoint");
        }
        if (type == ObjectType.HARDPOINT_BARREL) {
            return isAlwaysPreload(key, "hardpointbarrel");
        }
        if (type == ObjectType.HARDPOINT_UNDER) {
            return isAlwaysPreload(key, "hardpointunder");
        }
        if (type == ObjectType.MISSILE) {
            return isAlwaysPreload(key, "missile");
        }
        return false;
    }

    @Unique
    private static @Nullable TextureEntry ssoGlib$lookupShipPreloadEntry(ShipHullSpecAPI hullSpec,
                                                                         @Nullable String fighterSpriteKey,
                                                                         TextureDataType type,
                                                                         Object autoGenMarker) {
        TextureEntry entry = null;
        if (fighterSpriteKey != null) {
            entry = getTextureDataWithAutoGen(fighterSpriteKey, type, ObjectType.SHIP, 0, null, true);
        }
        if (entry == null) {
            entry = getTextureDataWithAutoGen(hullSpec.getHullId(), type, ObjectType.SHIP, 0, null, true);
        }
        if (entry == null) {
            entry = getTextureDataWithAutoGen(hullSpec.getDParentHullId(), type, ObjectType.SHIP, 0, null, true);
        }
        if (entry == null) {
            entry = getTextureDataWithAutoGen(hullSpec.getBaseHullId(), type, ObjectType.SHIP, 0, null, true);
        }
        if (entry == null && fighterSpriteKey != null) {
            entry = getTextureDataWithAutoGen(fighterSpriteKey, type, ObjectType.SHIP, 0, autoGenMarker, true);
        }
        if (entry == null) {
            entry = getTextureDataWithAutoGen(hullSpec.getHullId(), type, ObjectType.SHIP, 0, autoGenMarker, true);
        }
        if (entry == null) {
            entry = getTextureDataWithAutoGen(hullSpec.getDParentHullId(), type, ObjectType.SHIP, 0, autoGenMarker, true);
        }
        if (entry == null) {
            entry = getTextureDataWithAutoGen(hullSpec.getBaseHullId(), type, ObjectType.SHIP, 0, autoGenMarker, true);
        }
        return entry;
    }

    @Unique
    private static @Nullable TextureEntry ssoGlib$lookupWeaponPreloadEntry(String skinId,
                                                                           String weaponId,
                                                                           TextureDataType type,
                                                                           ObjectType objectType,
                                                                           int frame,
                                                                           Object autoGenMarker) {
        TextureEntry entry = getTextureDataWithAutoGen(skinId, type, objectType, frame, null, true);
        if (entry == null && !skinId.equals(weaponId)) {
            entry = getTextureDataWithAutoGen(weaponId, type, objectType, frame, null, true);
        }
        if (entry == null) {
            entry = getTextureDataWithAutoGen(skinId, type, objectType, frame, autoGenMarker, true);
        }
        if (entry == null && !skinId.equals(weaponId)) {
            entry = getTextureDataWithAutoGen(weaponId, type, objectType, frame, autoGenMarker, true);
        }
        return entry;
    }

    @Unique
    private static ObjectType ssoGlib$coverObjectType(WeaponSlotAPI slot) {
        boolean hardpoint = slot.isHardpoint();
        com.fs.starfarer.api.combat.WeaponAPI.WeaponSize size = slot.getSlotSize();
        if (size == com.fs.starfarer.api.combat.WeaponAPI.WeaponSize.MEDIUM) {
            return hardpoint ? ObjectType.HARDPOINT_COVER_MEDIUM : ObjectType.TURRET_COVER_MEDIUM;
        }
        if (size == com.fs.starfarer.api.combat.WeaponAPI.WeaponSize.LARGE) {
            return hardpoint ? ObjectType.HARDPOINT_COVER_LARGE : ObjectType.TURRET_COVER_LARGE;
        }
        return hardpoint ? ObjectType.HARDPOINT_COVER_SMALL : ObjectType.TURRET_COVER_SMALL;
    }

    @Unique
    private static @Nullable String ssoGlib$resolveFighterSkinKey(ShipHullSpecAPI fighterSpec,
                                                                  ShipHullSpecAPI carrierSpec,
                                                                  List<String> playerOnly,
                                                                  List<String> playerAndNpc,
                                                                  Set<String> noSharing) {
        String fighterStyle = baseHullIdToHullStyle.get(fighterSpec.getBaseHullId());
        String carrierStyle = baseHullIdToHullStyle.get(carrierSpec.getBaseHullId());
        if (carrierStyle == null) {
            return null;
        }
        if (fighterStyle != null && carrierStyle.equals(fighterStyle)) {
            return null;
        }
        String skin = ssoGlib$matchFighterSkin("fighterSkinsPlayerOnly", playerOnly, noSharing, fighterSpec.getHullId(), carrierStyle, carrierSpec);
        if (skin != null) {
            return skin;
        }
        return ssoGlib$matchFighterSkin("fighterSkinsPlayerAndNPC", playerAndNpc, noSharing, fighterSpec.getHullId(), carrierStyle, carrierSpec);
    }

    @Unique
    private static @Nullable String ssoGlib$matchFighterSkin(String category,
                                                             List<String> skins,
                                                             Set<String> noSharing,
                                                             String hullId,
                                                             String carrierStyle,
                                                             ShipHullSpecAPI carrierSpec) {
        String exactKey = hullId + "_" + carrierStyle;
        List<String> candidates = null;
        for (String key : skins) {
            if (key.equals(exactKey)) {
                return key;
            }
            if (key.startsWith(hullId) && !noSharing.contains(key)) {
                if (candidates == null) {
                    candidates = new ArrayList<>(4);
                }
                candidates.add(key);
            }
        }
        if (candidates == null) {
            return null;
        }
        SpriteAPI carrierSprite = Global.getSettings().getSprite(carrierSpec.getSpriteName());
        if (carrierSprite == null) {
            return null;
        }
        String best = null;
        float minDist = Float.MAX_VALUE;
        for (String candidateKey : candidates) {
            SpriteAPI sprite = Global.getSettings().getSprite(category, candidateKey);
            if (sprite == null) {
                continue;
            }
            float dist = Misc.getColorDist(carrierSprite.getAverageBrightColor(), sprite.getAverageBrightColor());
            if (dist < minDist) {
                best = candidateKey;
                minDist = dist;
            }
        }
        return best;
    }

    @Unique
    private static String ssoGlib$cachedWeaponSkinKey(Map<String, String> cache,
                                                      ShipHullSpecAPI hullSpec,
                                                      String weaponId,
                                                      WeaponSkinType skinType,
                                                      List<String> playerOnly,
                                                      List<String> playerAndNpc,
                                                      Set<String> noSharing) {
        String style = baseHullIdToHullStyle.get(hullSpec.getBaseHullId());
        if (style == null) {
            return weaponId;
        }
        String cacheKey = hullSpec.getHullId() + "|" + weaponId + "|" + skinType.name();
        String cached = cache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        String skin = ssoGlib$matchWeaponSkin("weaponSkinsPlayerOnly", playerOnly, noSharing, weaponId, style, skinType, hullSpec);
        if (skin == null) {
            skin = ssoGlib$matchWeaponSkin("weaponSkinsPlayerAndNPC", playerAndNpc, noSharing, weaponId, style, skinType, hullSpec);
        }
        String resolved = skin != null ? skin : weaponId;
        cache.put(cacheKey, resolved);
        return resolved;
    }

    @Unique
    private static @Nullable String ssoGlib$matchWeaponSkin(String category,
                                                            List<String> skins,
                                                            Set<String> noSharing,
                                                            String weaponId,
                                                            String style,
                                                            WeaponSkinType skinType,
                                                            ShipHullSpecAPI hullSpec) {
        String exactKey = weaponId + ":" + style + ":" + skinType.name();
        List<String> candidates = null;
        for (String key : skins) {
            if (key.equals(exactKey)) {
                return key;
            }
            if (key.startsWith(weaponId) && !noSharing.contains(key)) {
                if (candidates == null) {
                    candidates = new ArrayList<>(4);
                }
                candidates.add(key);
            }
        }
        if (candidates == null) {
            return null;
        }
        SpriteAPI shipSprite = Global.getSettings().getSprite(hullSpec.getSpriteName());
        if (shipSprite == null) {
            return null;
        }
        String best = null;
        float minDist = Float.MAX_VALUE;
        for (String candidateKey : candidates) {
            SpriteAPI sprite = Global.getSettings().getSprite(category, candidateKey);
            if (sprite == null) {
                continue;
            }
            float dist = Misc.getColorDist(shipSprite.getAverageBrightColor(), sprite.getAverageBrightColor());
            if (dist < minDist) {
                best = candidateKey;
                minDist = dist;
            }
        }
        return best;
    }

    @Unique
    private static long ssoGlib$estimateSpriteVram(SpriteAPI sprite) {
        return Math.round((double) (16 * (Math.round(sprite.getWidth() / sprite.getTextureWidth())
                * Math.round(sprite.getHeight() / sprite.getTextureHeight()))) / 3.0);
    }

}
