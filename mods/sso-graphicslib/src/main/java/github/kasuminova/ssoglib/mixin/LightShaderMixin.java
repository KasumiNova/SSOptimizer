package github.kasuminova.ssoglib.mixin;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.BoundsAPI;
import com.fs.starfarer.api.combat.CombatAsteroidAPI;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.combat.MissileAPI;
import com.fs.starfarer.api.combat.MissileRenderDataAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.loading.MissileSpecAPI;
import github.kasuminova.ssoglib.pipeline.BarrelCaptureSprite;
import github.kasuminova.ssoglib.pipeline.EmptySlotCache;
import github.kasuminova.ssoglib.pipeline.LightBatchPacker;
import github.kasuminova.ssoglib.pipeline.LightFrameData;
import github.kasuminova.ssoglib.pipeline.MrtFrameData;
import github.kasuminova.ssoglib.pipeline.MrtSliceWorkspace;
import github.kasuminova.ssoglib.pipeline.ShipGlibCache;
import github.kasuminova.ssoglib.pipeline.ShipSortBuffer;
import github.kasuminova.ssoglib.render.GlibRuntimeBridge;
import github.kasuminova.ssoglib.render.direct.DirectLightAndBloomRenderer;
import github.kasuminova.ssoglib.render.direct.DirectMrtRenderer;
import github.kasuminova.ssoptimizer.api.concurrent.FrameRangeScheduler;
import github.kasuminova.ssoptimizer.api.geometry.PolygonTriangulator;
import github.kasuminova.ssoptimizer.api.render.RenderThreadExecutor;
import org.apache.log4j.Level;
import org.dark.shaders.ShaderModPlugin;
import org.dark.shaders.light.LightAPI;
import org.dark.shaders.light.LightShader;
import org.dark.shaders.util.GraphicsLibSettings;
import org.dark.shaders.util.MapObjectAPI;
import org.dark.shaders.util.ShaderLib;
import org.dark.shaders.util.TextureData;
import org.dark.shaders.util.TextureData.ObjectType;
import org.dark.shaders.util.TextureData.TextureDataType;
import org.dark.shaders.util.TextureEntry;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL43;
import org.lwjgl.util.vector.Vector2f;
import org.lwjgl.util.vector.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.awt.Color;
import java.nio.IntBuffer;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Mixin(value = LightShader.class, remap = false)
public abstract class LightShaderMixin {

    @Unique
    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0);

    @Unique
    private static final float INV_255 = 1.0f / 255.0f;

    @Unique
    private static final int ssoGlib$WEAPON_RESYNC_BASE_FRAMES = 64;

    @Shadow
    private boolean enabled;

    @Shadow
    private boolean normalEnabled;

    @Shadow
    private boolean bloomEnabled;

    @Shadow
    private int normalBufferId;

    @Shadow
    private int normalTex;

    @Shadow
    private int hdrBufferId;

    @Shadow
    private int hdrBuffer2Id;

    @Shadow
    private int hdrBuffer3Id;

    @Shadow
    private int hdrTex;

    @Shadow
    private int hdrTex2;

    @Shadow
    private int hdrTex3;

    @Shadow
    private int programAux;

    @Shadow
    private int[] indexAux;

    @Shadow
    private void drawNormalMaps(ViewportAPI viewport) {
    }

    @Shadow
    private void drawSurfaceMaps(ViewportAPI viewport) {
    }

    @Unique
    private DirectMrtRenderer ssoGlib$directMrt;

    @Unique
    private DirectLightAndBloomRenderer ssoGlib$directLightAndBloom;

    @Unique
    private MrtFrameData.Pool ssoGlib$framePool;

    @Unique
    private LightFrameData.Pool ssoGlib$lightFramePool;

    @Unique
    private BarrelCaptureSprite ssoGlib$barrelCapture;

    @Unique
    private IntBuffer ssoGlib$compatDrawBuffers3;

    @Unique
    private IntBuffer ssoGlib$compatDrawBuffer1;

    @Unique
    private boolean ssoGlib$fallbackLogged;

    @Unique
    private LightBatchPacker ssoGlib$lightPacker;

    @Unique
    private ShipSortBuffer<ShipGlibCache.ShipCacheEntry<TextureEntry>> ssoGlib$shipSortBuffer;

    @Unique
    private EmptySlotCache ssoGlib$emptySlotCache;

    @Unique
    private ShipGlibCache<TextureEntry> ssoGlib$shipGlibCache;

    @Unique
    private MrtSliceWorkspace ssoGlib$sliceWorkspace;

    @Unique
    private List<LightAPI> ssoGlib$currentLights;

    @Unique
    private int ssoGlib$cachedAuxTexEpoch = -1;

    @Unique
    private final HashMap<String, ShipGlibCache.ChannelTexEntry<TextureEntry>> ssoGlib$missileTexCache = new HashMap<>(256);

    @Unique
    private final HashMap<Integer, ShipGlibCache.ChannelTexEntry<TextureEntry>> ssoGlib$asteroidTexCache = new HashMap<>(64);

    @Unique
    private final HashMap<String, ShipGlibCache.ChannelTexEntry<TextureEntry>[]> ssoGlib$coverTexCache = new HashMap<>(64);

    @Unique
    private final Vector2f ssoGlib$scratchUv = new Vector2f();

    @Unique
    private final Vector2f ssoGlib$scratchUv2 = new Vector2f();

    @Unique
    private final Vector2f ssoGlib$scratchPos = new Vector2f();

    @Inject(method = "<init>", at = @At("RETURN"))
    private void ssoGlib$onInit(CallbackInfo ci) {
        if (!enabled) {
            return;
        }
        ssoGlib$shipSortBuffer = new ShipSortBuffer<>();
        ssoGlib$emptySlotCache = new EmptySlotCache();
        ssoGlib$shipGlibCache = new ShipGlibCache<>();
        ssoGlib$sliceWorkspace = new MrtSliceWorkspace();
        ssoGlib$lightPacker = new LightBatchPacker();
        ssoGlib$framePool = new MrtFrameData.Pool();
        ssoGlib$lightFramePool = new LightFrameData.Pool();
        ssoGlib$barrelCapture = new BarrelCaptureSprite();
        ssoGlib$compatDrawBuffers3 = BufferUtils.createIntBuffer(3);
        ssoGlib$compatDrawBuffers3.put(GL30.GL_COLOR_ATTACHMENT0);
        ssoGlib$compatDrawBuffers3.put(GL30.GL_COLOR_ATTACHMENT1);
        ssoGlib$compatDrawBuffers3.put(GL30.GL_COLOR_ATTACHMENT2);
        ssoGlib$compatDrawBuffers3.flip();
        ssoGlib$compatDrawBuffer1 = BufferUtils.createIntBuffer(1);

        RenderThreadExecutor executor = GlibRuntimeBridge.renderThreadExecutor();
        String mrtMode = normalEnabled ? "disabled" : "not-needed";
        boolean mrtReady = !normalEnabled;
        if (normalEnabled && normalTex != 0 && GlibRuntimeBridge.isBridgeReady()) {
            int internalW = ShaderLib.getInternalWidth();
            int internalH = ShaderLib.getInternalHeight();
            int matTex = GlibRuntimeBridge.getForegroundTextureId();
            int surfTex = GlibRuntimeBridge.getAuxiliaryTextureId();

            DirectMrtRenderer direct = new DirectMrtRenderer(executor, ssoGlib$framePool);
            boolean directOk = Boolean.TRUE.equals(executor.invokeAndWait(
                    () -> direct.initialize(matTex, normalTex, surfTex, internalW, internalH)));
            if (directOk) {
                ssoGlib$directMrt = direct;
                mrtMode = direct.modeSummary();
                mrtReady = true;
            } else {
                executor.runAndWait(direct::destroy);
            }
        }

        String lightBloomMode = "disabled";
        if (mrtReady) {
            float initialHdrScale = bloomEnabled ? (1.0f / 16.0f) : 1.0f;
            float specMult = GraphicsLibSettings.specularIntensity();
            float specHard = GraphicsLibSettings.specularHardness();
            float visibleU = ShaderLib.getVisibleU();
            float visibleV = ShaderLib.getVisibleV();
            float squareTrans = ShaderLib.getSquareTransform();
            int bloomQuality = GraphicsLibSettings.bloomQuality();
            int bloomMips = Math.max(1, GraphicsLibSettings.bloomMips());
            int bloomDiv = 1 << (bloomMips - 1);
            float bloomW = Math.max(1, ShaderLib.getInternalWidth() / bloomDiv);
            float bloomH = Math.max(1, ShaderLib.getInternalHeight() / bloomDiv);
            float bloomScale = GraphicsLibSettings.bloomScale();
            float bloomIntensity = GraphicsLibSettings.bloomIntensity();

            DirectLightAndBloomRenderer directLight = new DirectLightAndBloomRenderer(ssoGlib$lightFramePool);
            boolean directLightOk = Boolean.TRUE.equals(executor.invokeAndWait(
                    () -> directLight.initialize(
                            normalEnabled, squareTrans, initialHdrScale,
                            specMult, specHard, visibleU, visibleV,
                            bloomEnabled, bloomQuality, bloomW, bloomH,
                            bloomScale, bloomIntensity, 16.0f)));
            if (directLightOk && (!bloomEnabled || directLight.isBloomReady())) {
                ssoGlib$directLightAndBloom = directLight;
                lightBloomMode = directLight.modeSummary();
            } else {
                executor.runAndWait(directLight::destroy);
                if (ssoGlib$directMrt != null) {
                    DirectMrtRenderer toDestroy = ssoGlib$directMrt;
                    ssoGlib$directMrt = null;
                    executor.runAndWait(toDestroy::destroy);
                    mrtMode = "disabled";
                }
            }
        }

        if (ssoGlib$directLightAndBloom != null) {
            Global.getLogger(LightShader.class).log(Level.INFO,
                    "[SSO-GraphicsLib] LightShader 加速通道已初始化: MRT管线=" + mrtMode
                            + ", 光照Bloom=" + lightBloomMode
                            + ", bloom=" + bloomEnabled + ", normal=" + normalEnabled);
        } else {
            ssoGlib$fallbackLogged = true;
            Global.getLogger(LightShader.class).log(Level.WARN,
                    "[SSO-GraphicsLib] LightShader 现代渲染管线不可用 (MRT管线=" + mrtMode
                            + ", 光照Bloom=" + lightBloomMode
                            + ", bloom=" + bloomEnabled + ", normal=" + normalEnabled
                            + ")，已退回 GraphicsLib 原版 drawLights 渲染路径");
        }
    }

    @Inject(method = "initCombat", at = @At("RETURN"))
    private void ssoGlib$onInitCombat(CallbackInfo ci) {
        ssoGlib$clearCombatCaches();
    }

    @Inject(method = "destroy", at = @At("HEAD"))
    private void ssoGlib$onDestroy(CallbackInfo ci) {
        ssoGlib$clearCombatCaches();
        GlibRuntimeBridge.releaseRenderbufferForFbo(normalBufferId);
        GlibRuntimeBridge.releaseRenderbufferForFbo(hdrBufferId);
        GlibRuntimeBridge.releaseRenderbufferForFbo(hdrBuffer2Id);
        GlibRuntimeBridge.releaseRenderbufferForFbo(hdrBuffer3Id);
        if (ssoGlib$directMrt != null) {
            DirectMrtRenderer toDestroy = ssoGlib$directMrt;
            ssoGlib$directMrt = null;
            GlibRuntimeBridge.renderThreadExecutor().runAndWait(toDestroy::destroy);
        }
        if (ssoGlib$directLightAndBloom != null) {
            DirectLightAndBloomRenderer toDestroy = ssoGlib$directLightAndBloom;
            ssoGlib$directLightAndBloom = null;
            GlibRuntimeBridge.renderThreadExecutor().runAndWait(toDestroy::destroy);
        }
    }

    @Redirect(
            method = "renderInWorldCoords",
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/util/Collections;sort(Ljava/util/List;Ljava/util/Comparator;)V"
            )
    )
    private void ssoGlib$captureLights(List<LightAPI> lights, Comparator<LightAPI> comparator) {
        if (lights.size() > 1) {
            Collections.sort(lights, comparator);
        }
        ssoGlib$currentLights = lights;
    }

    @Inject(method = "drawLights", at = @At("HEAD"), cancellable = true)
    private void ssoGlib$fastDrawLights(ViewportAPI viewport, CallbackInfo ci) {
        if (ssoGlib$currentLights == null) {
            return;
        }
        boolean canDirectLight = ssoGlib$directLightAndBloom != null
                && ssoGlib$directLightAndBloom.isReady()
                && (!bloomEnabled || ssoGlib$directLightAndBloom.isBloomReady());
        boolean canDirectMrt = normalEnabled
                && ssoGlib$directMrt != null
                && ssoGlib$directMrt.isReady()
                && GlibRuntimeBridge.isBridgeReady();
        if (!canDirectLight || (normalEnabled && !canDirectMrt)) {
            if (!ssoGlib$fallbackLogged) {
                ssoGlib$fallbackLogged = true;
                Global.getLogger(LightShader.class).log(Level.WARN,
                        "[SSO-GraphicsLib] DirectMrtRenderer 或 DirectLightAndBloomRenderer 不可用，"
                                + "已退回 GraphicsLib 原版 drawLights 渲染路径");
            }
            return;
        }
        ci.cancel();

        if (ShaderLib.DEBUG_CALLBACK_NO_VANILLA) {
            GL11.glEnable(GL43.GL_DEBUG_OUTPUT);
        }

        if (canDirectMrt && !GlibRuntimeBridge.isForegroundRendered()) {
            int objectCount = ssoGlib$renderMrtScene(viewport);
            GlibRuntimeBridge.markForegroundState(true, objectCount <= 0);
            if (objectCount <= 0) {
                if (ShaderLib.DEBUG_CALLBACK_NO_VANILLA) {
                    GL11.glDisable(GL43.GL_DEBUG_OUTPUT);
                }
                return;
            }
        } else {
            if (ShaderLib.isForegroundEmpty(viewport)) {
                if (ShaderLib.DEBUG_CALLBACK_NO_VANILLA) {
                    GL11.glDisable(GL43.GL_DEBUG_OUTPUT);
                }
                return;
            }
            if (normalEnabled) {
                drawNormalMaps(viewport);
                drawSurfaceMaps(viewport);
            }
        }

        ssoGlib$renderLightsDirect(viewport);

        if (ShaderLib.DEBUG_CALLBACK_NO_VANILLA) {
            GL11.glDisable(GL43.GL_DEBUG_OUTPUT);
        }
    }

    @Unique
    private void ssoGlib$clearCombatCaches() {
        if (ssoGlib$emptySlotCache != null) {
            ssoGlib$emptySlotCache.clear();
        }
        if (ssoGlib$shipGlibCache != null) {
            ssoGlib$shipGlibCache.clear();
        }
        if (ssoGlib$sliceWorkspace != null) {
            ssoGlib$sliceWorkspace.resetAll();
        }
        ssoGlib$missileTexCache.clear();
        ssoGlib$asteroidTexCache.clear();
        ssoGlib$coverTexCache.clear();
        ssoGlib$cachedAuxTexEpoch = -1;
        ssoGlib$currentLights = null;
    }

    @Unique
    private void ssoGlib$syncAuxTexCachesEpoch(int textureEpoch) {
        if (ssoGlib$cachedAuxTexEpoch != textureEpoch) {
            ssoGlib$missileTexCache.clear();
            ssoGlib$asteroidTexCache.clear();
            ssoGlib$coverTexCache.clear();
            ssoGlib$cachedAuxTexEpoch = textureEpoch;
        }
    }

    @Unique
    @SuppressWarnings("unchecked")
    private int ssoGlib$renderMrtScene(ViewportAPI viewport) {
        CombatEngineAPI engine = Global.getCombatEngine();
        float defaultMatBrightness = GraphicsLibSettings.defaultMaterialBrightness();
        float normalFlatness = GraphicsLibSettings.normalFlatness();
        boolean optimizeNormals = GraphicsLibSettings.optimizeNormals();
        boolean loadMaterial = TextureData.isLoadMaterial();
        boolean loadNormal = TextureData.isLoadNormal();
        boolean loadSurface = TextureData.isLoadSurface();

        float llx = viewport.getLLX();
        float lly = viewport.getLLY();
        float visibleW = viewport.getVisibleWidth();
        float visibleH = viewport.getVisibleHeight();
        float scaleFactor = Display.getPixelScaleFactor();
        int physW = (int) (Global.getSettings().getScreenWidthPixels() * scaleFactor);
        int physH = (int) (Global.getSettings().getScreenHeightPixels() * scaleFactor);

        DirectMrtRenderer renderer = ssoGlib$directMrt;
        RenderThreadExecutor executor = GlibRuntimeBridge.renderThreadExecutor();
        ShipGlibCache<TextureEntry> shipCache = ssoGlib$shipGlibCache;
        int textureEpoch = GlibRuntimeBridge.textureEpoch();
        shipCache.syncEpoch(textureEpoch);
        ssoGlib$syncAuxTexCachesEpoch(textureEpoch);

        MrtFrameData frame = ssoGlib$framePool.acquire();
        boolean cleared = false;
        int objectCount = 0;

        try {
            List<CombatEntityAPI> asteroids = engine.getAsteroids();
            for (int i = 0, n = asteroids.size(); i < n; i++) {
                CombatEntityAPI entity = asteroids.get(i);
                if (!(entity instanceof CombatAsteroidAPI asteroid)) {
                    continue;
                }
                Map<String, Object> asteroidData = asteroid.getCustomData();
                if (asteroidData != null && !asteroidData.isEmpty() && asteroidData.containsKey(LightShader.DO_NOT_RENDER)) {
                    continue;
                }
                Vector2f loc = asteroid.getLocation();
                if (!ShaderLib.isOnScreen(loc, 100f)) {
                    continue;
                }
                SpriteAPI orig = asteroid.getSpriteAPI();
                if (orig == null) {
                    continue;
                }
                int asteroidTexId = orig.getTextureId();
                if (asteroidTexId <= 0) {
                    continue;
                }
                ShipGlibCache.ChannelTexEntry<TextureEntry> tex = ssoGlib$resolveAsteroidTextures(
                        asteroid, asteroidTexId, loadMaterial, loadNormal, loadSurface);
                ssoGlib$recordSpriteDirectWithTexId(frame, MrtFrameData.NO_STENCIL, orig, asteroidTexId,
                        tex.matTexId, tex.normTexId, tex.surfTexId, tex.normMagnitude,
                        orig.getBlendSrc(), orig.getBlendDest(),
                        loc.x, loc.y, orig.getAngle(), orig.getAlphaMult(),
                        defaultMatBrightness, true, false, normalFlatness);
                objectCount++;
            }

            ShipSortBuffer<ShipGlibCache.ShipCacheEntry<TextureEntry>> sortBuf = ssoGlib$shipSortBuffer;
            sortBuf.reset();
            List<ShipAPI> allShips = engine.getShips();
            for (int i = 0, n = allShips.size(); i < n; i++) {
                ShipAPI ship = allShips.get(i);
                if (ship.isDoNotRender()) {
                    continue;
                }
                Map<String, Object> shipData = ship.getCustomData();
                if (shipData != null && !shipData.isEmpty() && shipData.containsKey(LightShader.DO_NOT_RENDER)) {
                    continue;
                }
                if (!ShaderLib.isOnScreen(ship.getLocation(), 1.25f * ship.getCollisionRadius())) {
                    continue;
                }
                ShipGlibCache.ShipCacheEntry<TextureEntry> shipEntry = shipCache.getOrCreate(ship);
                shipEntry.ensureHullMeta(ship);
                sortBuf.add(ship, shipEntry, shipEntry.hullId, shipEntry.underParent);
            }
            sortBuf.sort();

            int shipCount = sortBuf.size();
            if (shipCount > 0) {
                Map<String, Object> engineData = engine.getCustomData();
                Map<ShipAPI, String> shipOvdMap = null;
                Map<WeaponAPI, String> wpnOvdMap = null;
                if (engineData != null && !engineData.isEmpty()) {
                    Map<ShipAPI, String> rawShipOvd = (Map<ShipAPI, String>) engineData.get("SL_shipTexOvd");
                    if (rawShipOvd != null && !rawShipOvd.isEmpty()) {
                        shipOvdMap = rawShipOvd;
                    }
                    Map<WeaponAPI, String> rawWpnOvd = (Map<WeaponAPI, String>) engineData.get("SL_wpnTexOvd");
                    if (rawWpnOvd != null && !rawWpnOvd.isEmpty()) {
                        wpnOvdMap = rawWpnOvd;
                    }
                }

                ssoGlib$prepareVisibleShips(
                        sortBuf, shipCount, shipCache,
                        shipOvdMap, wpnOvdMap,
                        optimizeNormals, loadMaterial, loadNormal, loadSurface,
                        GlibRuntimeBridge.polygonTriangulator());

                FrameRangeScheduler scheduler = GlibRuntimeBridge.frameRangeScheduler();
                int sliceCount = MrtSliceWorkspace.computeSliceCount(shipCount, scheduler.workerCount());
                if (sliceCount <= 1) {
                    BarrelCaptureSprite barrelCapture = ssoGlib$barrelCapture;
                    Vector2f scratchPos = ssoGlib$scratchPos;
                    for (int i = 0; i < shipCount; i++) {
                        ssoGlib$packShipDirect(frame, sortBuf.get(i), sortBuf.getCacheEntry(i),
                                barrelCapture, scratchPos, defaultMatBrightness, normalFlatness);
                    }
                } else {
                    MrtSliceWorkspace workspace = ssoGlib$sliceWorkspace;
                    workspace.ensureCapacity(sliceCount);
                    try {
                        scheduler.executeRanges(sliceCount, 1, (sliceStart, sliceEnd) -> {
                            for (int sliceIdx = sliceStart; sliceIdx < sliceEnd; sliceIdx++) {
                                MrtFrameData sliceFrame = workspace.frame(sliceIdx);
                                // 调度器支持失败重跑，入口复位确保单个切片多次执行幂等。
                                sliceFrame.reset();
                                BarrelCaptureSprite sliceBarrel = workspace.barrelCapture(sliceIdx);
                                Vector2f sliceScratchPos = workspace.scratchPos(sliceIdx);
                                int startShip = MrtSliceWorkspace.sliceStart(shipCount, sliceCount, sliceIdx);
                                int endShip = MrtSliceWorkspace.sliceEnd(shipCount, sliceCount, sliceIdx);
                                for (int i = startShip; i < endShip; i++) {
                                    ssoGlib$packShipDirect(sliceFrame, sortBuf.get(i), sortBuf.getCacheEntry(i),
                                            sliceBarrel, sliceScratchPos, defaultMatBrightness, normalFlatness);
                                }
                            }
                        });
                        workspace.mergeIntoAndReset(frame, sliceCount);
                    } catch (RuntimeException | Error failure) {
                        workspace.resetAll();
                        throw failure;
                    }
                }
                objectCount += shipCount;
            }

            frame.setWriteNormSurf(true);

            List<MapObjectAPI> mapObjects = ShaderLib.getMapObjects();
            if (mapObjects != null && !mapObjects.isEmpty()) {
                boolean anyVisibleMapObj = false;
                for (int i = 0, n = mapObjects.size(); i < n; i++) {
                    MapObjectAPI mo = mapObjects.get(i);
                    if (ShaderLib.isOnScreen(mo.getLocation(), 1.25f * mo.getRenderRadius())) {
                        anyVisibleMapObj = true;
                        break;
                    }
                }
                if (anyVisibleMapObj) {
                    if (!frame.isEmpty()) {
                        frame.configureFrame(llx, lly, visibleW, visibleH, physW, physH, !cleared);
                        MrtFrameData preSegment = frame;
                        frame = null;
                        executor.submit(() -> renderer.renderFrameAndRecycle(preSegment));
                        cleared = true;
                        frame = ssoGlib$framePool.acquire();
                    }
                    cleared = ssoGlib$renderMapObjectsCompatDirect(
                            renderer.fboId(), mapObjects, viewport, normalFlatness,
                            llx, lly, visibleW, visibleH, physW, physH, cleared);
                    objectCount++;
                }
            }

            List<MissileAPI> missiles = engine.getMissiles();
            String lastMissileSpecId = null;
            ShipGlibCache.ChannelTexEntry<TextureEntry> lastMissileTex = null;
            int missileMask = ssoGlib$channelMask(loadMaterial, loadNormal, loadSurface);
            for (int i = 0, n = missiles.size(); i < n; i++) {
                MissileAPI missile = missiles.get(i);
                Map<String, Object> missileData = missile.getCustomData();
                if (missileData != null && !missileData.isEmpty() && missileData.containsKey(LightShader.DO_NOT_RENDER)) {
                    continue;
                }
                MissileSpecAPI spec = missile.getSpec();
                String typeStr = spec != null ? spec.getTypeString() : null;
                if (typeStr != null && (typeStr.equals("MOTE") || typeStr.startsWith("FLARE"))) {
                    continue;
                }
                Vector2f mLoc = missile.getLocation();
                if (!ShaderLib.isOnScreen(mLoc, 1.25f * missile.getCollisionRadius())) {
                    continue;
                }
                String specId = missile.getProjectileSpecId();
                if (specId == null) {
                    continue;
                }
                SpriteAPI origMsl = missile.getSpriteAPI();
                if (origMsl == null) {
                    continue;
                }
                ShipGlibCache.ChannelTexEntry<TextureEntry> tex;
                if (lastMissileTex != null
                        && (specId == lastMissileSpecId || specId.equals(lastMissileSpecId))
                        && lastMissileTex.mask == missileMask
                        && lastMissileTex.allLoaded) {
                    tex = lastMissileTex;
                } else {
                    tex = ssoGlib$resolveMissileTextures(specId, missile, loadMaterial, loadNormal, loadSurface);
                    lastMissileSpecId = specId;
                    lastMissileTex = tex;
                }
                ssoGlib$recordSpriteDirect(frame, origMsl,
                        tex.matTexId, tex.normTexId, tex.surfTexId, tex.normMagnitude,
                        origMsl.getBlendSrc(), origMsl.getBlendDest(),
                        mLoc.x, mLoc.y, origMsl.getAngle(), origMsl.getAlphaMult(),
                        1.0f, false, true, normalFlatness);
                objectCount++;
            }

            if (objectCount > 0 && (!frame.isEmpty() || !cleared)) {
                frame.configureFrame(llx, lly, visibleW, visibleH, physW, physH, !cleared);
                MrtFrameData finalSegment = frame;
                frame = null;
                executor.submit(() -> renderer.renderFrameAndRecycle(finalSegment));
            }
        } finally {
            if (frame != null) {
                ssoGlib$framePool.recycle(frame);
            }
        }

        return objectCount;
    }

    @Unique
    private boolean ssoGlib$renderMapObjectsCompatDirect(int fboId, List<MapObjectAPI> mapObjects,
                                                         ViewportAPI viewport, float normalFlatness,
                                                         float llx, float lly, float visibleW, float visibleH,
                                                         int physW, int physH, boolean alreadyCleared) {
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId);
        GL20.glDrawBuffers(ssoGlib$compatDrawBuffers3);
        GL11.glViewport(0, 0, physW, physH);

        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(llx, llx + visibleW, lly, lly + visibleH, -2000, 2000);
        GL11.glMatrixMode(GL11.GL_TEXTURE);
        GL11.glPushMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();

        if (!alreadyCleared) {
            GL11.glColorMask(true, true, true, true);
            GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        }

        ssoGlib$selectCompatSingleAttachment(GL30.GL_COLOR_ATTACHMENT0);
        GL20.glUseProgram(0);
        boolean first = true;
        for (int i = 0, n = mapObjects.size(); i < n; i++) {
            MapObjectAPI mo = mapObjects.get(i);
            if (!ShaderLib.isOnScreen(mo.getLocation(), 1.25f * mo.getRenderRadius())) {
                continue;
            }
            mo.render(CombatEngineLayers.ABOVE_SHIPS_LAYER, viewport, TextureDataType.MATERIAL_MAP, first);
            first = false;
        }

        ssoGlib$selectCompatSingleAttachment(GL30.GL_COLOR_ATTACHMENT1);
        GL20.glUseProgram(programAux);
        first = true;
        for (int i = 0, n = mapObjects.size(); i < n; i++) {
            MapObjectAPI mo = mapObjects.get(i);
            if (!ShaderLib.isOnScreen(mo.getLocation(), 1.25f * mo.getRenderRadius())) {
                continue;
            }
            float moFlatness = mo.hasNormal() ? 1.0f - ((1.0f - normalFlatness) * mo.getNormalMagnitude()) : 2.0f;
            GL20.glUniform4f(indexAux[1],
                    mo.getNormalAngle(),
                    moFlatness,
                    mo.getNormalFlipHorizontal() ? -1.0f : 1.0f,
                    mo.getNormalFlipVertical() ? -1.0f : 1.0f);
            mo.render(CombatEngineLayers.ABOVE_SHIPS_LAYER, viewport, TextureDataType.NORMAL_MAP, first);
            first = false;
        }

        ssoGlib$selectCompatSingleAttachment(GL30.GL_COLOR_ATTACHMENT2);
        GL20.glUseProgram(0);
        first = true;
        for (int i = 0, n = mapObjects.size(); i < n; i++) {
            MapObjectAPI mo = mapObjects.get(i);
            if (!ShaderLib.isOnScreen(mo.getLocation(), 1.25f * mo.getRenderRadius())) {
                continue;
            }
            mo.render(CombatEngineLayers.ABOVE_SHIPS_LAYER, viewport, TextureDataType.SURFACE_MAP, first);
            first = false;
        }

        GL20.glDrawBuffers(ssoGlib$compatDrawBuffers3);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_TEXTURE);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        GL11.glPopAttrib();
        return true;
    }

    @Unique
    private void ssoGlib$selectCompatSingleAttachment(int attachmentEnum) {
        ssoGlib$compatDrawBuffer1.clear();
        ssoGlib$compatDrawBuffer1.put(attachmentEnum).flip();
        GL20.glDrawBuffers(ssoGlib$compatDrawBuffer1);
    }

    @Unique
    private void ssoGlib$prepareVisibleShips(ShipSortBuffer<ShipGlibCache.ShipCacheEntry<TextureEntry>> sortBuf,
                                             int shipCount,
                                             ShipGlibCache<TextureEntry> shipCache,
                                             Map<ShipAPI, String> shipOvdMap,
                                             Map<WeaponAPI, String> wpnOvdMap,
                                             boolean optimizeNormals,
                                             boolean loadMaterial,
                                             boolean loadNormal,
                                             boolean loadSurface,
                                             PolygonTriangulator triangulator) {
        for (int i = 0; i < shipCount; i++) {
            ShipAPI ship = sortBuf.get(i);
            ShipGlibCache.ShipCacheEntry<TextureEntry> shipEntry = sortBuf.getCacheEntry(i);
            boolean isHulk = ship.isHulk();
            boolean skipNormSurf = optimizeNormals && isHulk;
            boolean renderSprite = !ship.isDoNotRenderSprite();
            boolean renderWeapons = !ship.isDoNotRenderWeapons();
            BoundsAPI bounds = ship.getVisualBounds();

            shipEntry.frameIsHulk = isHulk;
            shipEntry.frameSkipNormSurf = skipNormSurf;
            shipEntry.frameRenderSprite = renderSprite;
            shipEntry.frameRenderWeapons = renderWeapons;
            shipEntry.frameBounds = bounds;

            if (renderSprite) {
                SpriteAPI origShip = ship.getSpriteAPI();
                shipEntry.frameShipSprite = origShip;
                if (origShip != null) {
                    ssoGlib$resolveShipTexturesCached(
                            ship, shipEntry, shipOvdMap,
                            loadMaterial, !skipNormSurf && loadNormal, !skipNormSurf && !isHulk && loadSurface);
                    int shipTexId = origShip.getTextureId();
                    // Ship.getSpriteAPI() 每次创建新 SpriteAPIImpl 包装，按纹理 ID 与尺寸/UV 判定变化。
                    ShipGlibCache.SpriteMeta shipMeta = shipEntry.shipSpriteMeta;
                    if (shipTexId <= 0
                            || shipTexId != shipMeta.baseTexId
                            || origShip.getWidth() != shipMeta.width
                            || origShip.getHeight() != shipMeta.height
                            || origShip.getTexX() != shipMeta.texX
                            || origShip.getTexY() != shipMeta.texY) {
                        shipMeta.captureWithTexId(origShip, shipTexId);
                    }
                    shipEntry.frameStencilTris = bounds != null
                            ? ShipGlibCache.resolveStencilTriangles(shipEntry, bounds, triangulator)
                            : null;
                } else {
                    shipEntry.frameStencilTris = null;
                }
            } else {
                shipEntry.frameShipSprite = null;
                shipEntry.frameStencilTris = null;
            }

            if (!renderWeapons) {
                continue;
            }

            boolean needResync = !shipEntry.weaponsSynced
                    || shipEntry.lastHulkState != isHulk
                    || shipEntry.weaponsResyncCountdown <= 0
                    || (bounds == null && shipEntry.coverSlots == null);
            if (needResync) {
                List<WeaponAPI> weapons = ship.getAllWeapons();
                boolean changed = shipCache.syncVisibleWeapons(shipEntry, weapons);
                boolean firstSync = !shipEntry.weaponsSynced;
                shipEntry.weaponsSynced = true;
                shipEntry.lastHulkState = isHulk;
                shipEntry.weaponsResyncCountdown = firstSync
                        ? 1
                        : (ssoGlib$WEAPON_RESYNC_BASE_FRAMES + (shipEntry.entryId & 31));
                if (bounds == null && (changed || shipEntry.coverSlots == null
                        || shipEntry.coverSlotsWeaponCount != weapons.size())) {
                    Vector2f shipLoc = ship.getLocation();
                    shipEntry.coverSlots = ssoGlib$emptySlotCache.computeEmptyCoverSlots(
                            ship, weapons, shipLoc.x, shipLoc.y, ship.getFacing());
                    shipEntry.coverSlotsWeaponCount = weapons.size();
                    shipEntry.coverPreparedMask = -1;
                }
            } else {
                shipEntry.weaponsResyncCountdown--;
            }

            boolean wLoadNorm = !skipNormSurf && loadNormal;
            boolean wLoadSurf = !skipNormSurf && loadSurface;
            int wpnMask = ssoGlib$channelMask(loadMaterial, wLoadNorm, wLoadSurf);

            if (bounds == null && shipEntry.coverSlots != null && shipEntry.coverSlots.count > 0) {
                if (shipEntry.coverPreparedMask != wpnMask || !shipEntry.coverAllLoaded) {
                    ssoGlib$prepareCoverSlots(ship, shipEntry, wpnMask, loadMaterial, wLoadNorm, wLoadSurf);
                }
            }

            WeaponAPI[] visibleWeapons = shipEntry.visibleWeapons;
            ShipGlibCache.WeaponCacheEntry<TextureEntry>[] weaponEntries = shipEntry.weaponEntries;
            for (int w = 0, wn = visibleWeapons.length; w < wn; w++) {
                WeaponAPI weapon = visibleWeapons[w];
                ShipGlibCache.WeaponCacheEntry<TextureEntry> we = weaponEntries[w];
                if (!we.spritesInitialized) {
                    SpriteAPI under = weapon.getUnderSpriteAPI();
                    if (under != null) {
                        we.underSprite = under;
                        we.underMeta.capture(under);
                        we.hasUnder = true;
                    }
                    SpriteAPI barrel = weapon.getBarrelSpriteAPI();
                    if (barrel != null) {
                        we.barrelSprite = barrel;
                        we.barrelMeta.capture(barrel);
                        we.hasBarrel = true;
                        we.renderBarrelBelow = weapon.isRenderBarrelBelow();
                    }
                    we.animation = weapon.getAnimation();
                    we.hasAnimation = we.animation != null;
                    SpriteAPI main = weapon.getSprite();
                    if (main != null) {
                        we.mainSprite = main;
                        if (!we.hasAnimation) {
                            we.mainMeta.capture(main);
                        }
                    }
                    we.spritesInitialized = true;
                } else {
                    if (we.underSprite != null && we.underMeta.baseTexId <= 0) {
                        we.underMeta.capture(we.underSprite);
                    }
                    if (we.barrelSprite != null && we.barrelMeta.baseTexId <= 0) {
                        we.barrelMeta.capture(we.barrelSprite);
                    }
                }

                int animFrame = 0;
                if (we.hasAnimation) {
                    animFrame = we.animation.getFrame();
                    SpriteAPI main = weapon.getSprite();
                    we.mainSprite = main;
                    we.frameMainSprite = main;
                    if (main != null) {
                        ShipGlibCache.SpriteMeta frameMeta = we.getOrCreateAnimMeta(animFrame);
                        if (frameMeta.baseTexId <= 0
                                || frameMeta.sprite != main
                                || animFrame < 0
                                || animFrame >= ShipGlibCache.MAX_CACHED_ANIM_FRAMES) {
                            frameMeta.capture(main);
                        }
                        we.frameMainMeta = frameMeta;
                    } else {
                        we.frameMainMeta = null;
                    }
                } else {
                    we.frameMainSprite = we.mainSprite;
                    if (we.mainSprite != null && we.mainMeta.baseTexId <= 0) {
                        we.mainMeta.capture(we.mainSprite);
                    }
                    we.frameMainMeta = we.mainMeta;
                }

                boolean hasMainNow = we.frameMainSprite != null;
                ssoGlib$resolveWeaponTexturesCached(
                        weapon, we, wpnOvdMap, animFrame, wpnMask,
                        loadMaterial, wLoadNorm, wLoadSurf,
                        we.hasUnder, we.hasBarrel, hasMainNow);

                if (we.canHaveMissiles) {
                    ssoGlib$prepareWeaponMissiles(weapon, we, wpnMask, loadMaterial, wLoadNorm, wLoadSurf);
                } else {
                    we.frameMissileData = null;
                }
            }
        }
    }

    @Unique
    private void ssoGlib$prepareCoverSlots(ShipAPI ship,
                                           ShipGlibCache.ShipCacheEntry<TextureEntry> shipEntry,
                                           int coverMask,
                                           boolean loadMaterial,
                                           boolean loadNormal,
                                           boolean loadSurface) {
        EmptySlotCache.CoverSlots coverSlots = shipEntry.coverSlots;
        int[] coverIndices = coverSlots.coverSlotIndex;
        int seenBits = 0;
        boolean allLoaded = true;
        String hullStyleId = shipEntry.hullStyleId;
        for (int s = 0, sn = coverSlots.count; s < sn; s++) {
            int coverIdx = coverIndices[s];
            int bit = 1 << coverIdx;
            if ((seenBits & bit) != 0) {
                continue;
            }
            seenBits |= bit;
            if (!shipEntry.coverTypeProbed[coverIdx]) {
                SpriteAPI coverSprite = ssoGlib$resolveCoverSpriteByIndex(ship, coverIdx);
                shipEntry.coverTypeSprites[coverIdx] = coverSprite;
                shipEntry.coverTypeProbed[coverIdx] = true;
                if (coverSprite != null) {
                    shipEntry.getOrCreateCoverMeta(coverIdx).capture(coverSprite);
                }
            } else {
                SpriteAPI coverSprite = shipEntry.coverTypeSprites[coverIdx];
                if (coverSprite != null) {
                    ShipGlibCache.SpriteMeta meta = shipEntry.getOrCreateCoverMeta(coverIdx);
                    if (meta.baseTexId <= 0) {
                        meta.capture(coverSprite);
                    }
                }
            }
            SpriteAPI coverSprite = shipEntry.coverTypeSprites[coverIdx];
            ShipGlibCache.SpriteMeta meta = shipEntry.coverTypeMetas[coverIdx];
            if (coverSprite == null) {
                continue;
            }
            if (meta == null || meta.baseTexId <= 0) {
                allLoaded = false;
                continue;
            }
            ShipGlibCache.ChannelTexEntry<TextureEntry> tex = ssoGlib$resolveCoverTextures(
                    hullStyleId, coverIdx, ship, loadMaterial, loadNormal, loadSurface);
            shipEntry.coverTypeTexEntries[coverIdx] = tex;
            if (!tex.allLoaded) {
                allLoaded = false;
            }
        }
        shipEntry.coverPreparedMask = coverMask;
        shipEntry.coverAllLoaded = allLoaded;
    }

    @Unique
    @SuppressWarnings("unchecked")
    private void ssoGlib$prepareWeaponMissiles(WeaponAPI weapon,
                                               ShipGlibCache.WeaponCacheEntry<TextureEntry> we,
                                               int wpnMask,
                                               boolean loadMaterial,
                                               boolean loadNormal,
                                               boolean loadSurface) {
        if (weapon.usesAmmo() && weapon.getAmmo() <= 0) {
            we.frameMissileData = null;
            return;
        }
        List<MissileRenderDataAPI> mslList = weapon.getMissileRenderData();
        if (mslList == null || mslList.isEmpty()) {
            we.frameMissileData = null;
            return;
        }
        int mn = mslList.size();
        String firstSpecId = mslList.get(0).getMissileSpecId();
        boolean uniformSpec = firstSpecId != null;
        if (uniformSpec) {
            for (int m = 1; m < mn; m++) {
                String id = mslList.get(m).getMissileSpecId();
                if (id != firstSpecId && !firstSpecId.equals(id)) {
                    uniformSpec = false;
                    break;
                }
            }
        }

        if (uniformSpec) {
            we.frameMissileMultiTex = null;
            we.frameMissileMultiMeta = null;
            boolean sameSpec = we.cachedMissileSpecId != null
                    && (firstSpecId == we.cachedMissileSpecId || firstSpecId.equals(we.cachedMissileSpecId));
            if (!sameSpec || we.cachedMissileTex == null
                    || we.cachedMissileTex.mask != wpnMask
                    || !we.cachedMissileTex.allLoaded) {
                we.cachedMissileTex = ssoGlib$resolveMissileTextures(
                        firstSpecId, weapon, loadMaterial, loadNormal, loadSurface);
            }
            if (!sameSpec || we.cachedMissileMeta.baseTexId <= 0) {
                SpriteAPI sampleSprite = mslList.get(0).getSprite();
                if (sampleSprite != null) {
                    we.cachedMissileMeta.capture(sampleSprite);
                } else {
                    we.cachedMissileMeta.clear();
                }
            }
            we.cachedMissileSpecId = firstSpecId;
            we.frameMissileData = we.cachedMissileMeta.baseTexId > 0 ? mslList : null;
            return;
        }

        if (we.frameMissileMultiTex == null || we.frameMissileMultiTex.length < mn) {
            we.frameMissileMultiTex = (ShipGlibCache.ChannelTexEntry<TextureEntry>[]) new ShipGlibCache.ChannelTexEntry<?>[mn];
            we.frameMissileMultiMeta = new ShipGlibCache.SpriteMeta[mn];
            for (int m = 0; m < mn; m++) {
                we.frameMissileMultiMeta[m] = new ShipGlibCache.SpriteMeta();
            }
        }
        for (int m = 0; m < mn; m++) {
            MissileRenderDataAPI msl = mslList.get(m);
            String specId = msl.getMissileSpecId();
            if (specId == null) {
                we.frameMissileMultiTex[m] = null;
                we.frameMissileMultiMeta[m].clear();
                continue;
            }
            SpriteAPI origMsl = msl.getSprite();
            if (origMsl == null) {
                we.frameMissileMultiTex[m] = null;
                we.frameMissileMultiMeta[m].clear();
                continue;
            }
            we.frameMissileMultiTex[m] = ssoGlib$resolveMissileTextures(
                    specId, weapon, loadMaterial, loadNormal, loadSurface);
            we.frameMissileMultiMeta[m].capture(origMsl);
        }
        we.frameMissileData = mslList;
    }

    @Unique
    private static void ssoGlib$packShipDirect(MrtFrameData frame,
                                               ShipAPI ship,
                                               ShipGlibCache.ShipCacheEntry<TextureEntry> shipEntry,
                                               BarrelCaptureSprite barrelCapture,
                                               Vector2f scratchPos,
                                               float defaultMatBrightness,
                                               float normalFlatness) {
        boolean isHulk = shipEntry.frameIsHulk;
        frame.setWriteNormSurf(!shipEntry.frameSkipNormSurf);

        float shipFacing = ship.getFacing();
        float shipAlpha = ship.getCombinedAlphaMult();
        Vector2f shipLoc = ship.getLocation();

        if (shipEntry.frameRenderSprite) {
            SpriteAPI origShip = shipEntry.frameShipSprite;
            ShipGlibCache.SpriteMeta shipMeta = shipEntry.shipSpriteMeta;
            if (origShip != null && shipMeta.baseTexId > 0) {
                int surfTexId = isHulk ? 0 : shipEntry.shipSurfTexId;
                float alphaMult = Math.min(shipAlpha, origShip.getAlphaMult());
                if (shipEntry.frameBounds != null) {
                    float[] stencilTris = shipEntry.frameStencilTris;
                    if (stencilTris != null && stencilTris.length >= 6) {
                        int stencilIdx = frame.addStencilMask(
                                stencilTris, shipLoc.x, shipLoc.y, shipFacing * DEG_TO_RAD);
                        ssoGlib$recordSpriteDirectCachedWithStencil(frame, stencilIdx, origShip, shipMeta,
                                shipEntry.shipMatTexId, shipEntry.shipNormTexId, surfTexId, shipEntry.shipNormMagnitude,
                                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                                shipLoc.x, shipLoc.y, origShip.getAngle(), alphaMult,
                                defaultMatBrightness, true, true, normalFlatness);
                    }
                } else {
                    ssoGlib$recordSpriteDirectCached(frame, origShip, shipMeta,
                            shipEntry.shipMatTexId, shipEntry.shipNormTexId, surfTexId, shipEntry.shipNormMagnitude,
                            shipMeta.blendSrc, shipMeta.blendDst,
                            shipLoc.x, shipLoc.y, origShip.getAngle(), alphaMult,
                            defaultMatBrightness, true, true, normalFlatness);
                }
            }
        }

        if (!shipEntry.frameRenderWeapons) {
            return;
        }

        EmptySlotCache.CoverSlots coverSlots = shipEntry.frameBounds == null ? shipEntry.coverSlots : null;
        int coverCount = coverSlots != null ? coverSlots.count : 0;
        WeaponAPI[] visibleWeapons = shipEntry.visibleWeapons;
        int weaponCount = visibleWeapons.length;
        if (coverCount == 0 && weaponCount == 0) {
            return;
        }

        float rad = shipFacing * DEG_TO_RAD;
        float shipCos = (float) Math.cos(rad);
        float shipSin = (float) Math.sin(rad);
        Vector2f rawOffset = ship.getRenderOffset();
        float offsetX = 0f;
        float offsetY = 0f;
        if (rawOffset != null && (rawOffset.x != 0f || rawOffset.y != 0f)) {
            offsetX = rawOffset.x * shipCos - rawOffset.y * shipSin;
            offsetY = rawOffset.x * shipSin + rawOffset.y * shipCos;
        }
        float baseX = shipLoc.x + offsetX;
        float baseY = shipLoc.y + offsetY;

        if (coverCount > 0) {
            float[] localX = coverSlots.localX;
            float[] localY = coverSlots.localY;
            float[] slotAngles = coverSlots.slotAngle;
            int[] coverIndices = coverSlots.coverSlotIndex;
            SpriteAPI[] coverSprites = shipEntry.coverTypeSprites;
            ShipGlibCache.SpriteMeta[] coverMetas = shipEntry.coverTypeMetas;
            ShipGlibCache.ChannelTexEntry<TextureEntry>[] coverTexEntries = shipEntry.coverTypeTexEntries;
            float baseCoverAngle = shipFacing - 90f;
            for (int s = 0; s < coverCount; s++) {
                int coverIdx = coverIndices[s];
                SpriteAPI origCover = coverSprites[coverIdx];
                ShipGlibCache.SpriteMeta coverMeta = coverMetas[coverIdx];
                if (origCover == null || coverMeta == null || coverMeta.baseTexId <= 0) {
                    continue;
                }
                ShipGlibCache.ChannelTexEntry<TextureEntry> tex = coverTexEntries[coverIdx];
                int matTexId = tex != null ? tex.matTexId : 0;
                int normTexId = tex != null ? tex.normTexId : 0;
                int surfTexId = tex != null ? tex.surfTexId : 0;
                float normMag = tex != null ? tex.normMagnitude : 1.0f;
                float lx = localX[s];
                float ly = localY[s];
                float sx = baseX + lx * shipCos - ly * shipSin;
                float sy = baseY + lx * shipSin + ly * shipCos;
                float angle = slotAngles[s] + baseCoverAngle;
                float alphaMult = Math.min(shipAlpha, origCover.getAlphaMult());
                ssoGlib$recordSpriteDirectCached(frame, origCover, coverMeta,
                        matTexId, normTexId, surfTexId, normMag,
                        coverMeta.blendSrc, coverMeta.blendDst,
                        sx, sy, angle, alphaMult,
                        defaultMatBrightness, true, false, normalFlatness);
            }
        }

        ShipGlibCache.WeaponCacheEntry<TextureEntry>[] weaponEntries = shipEntry.weaponEntries;
        for (int w = 0; w < weaponCount; w++) {
            WeaponAPI weapon = visibleWeapons[w];
            ShipGlibCache.WeaponCacheEntry<TextureEntry> we = weaponEntries[w];
            float wx;
            float wy;
            Vector2f slotLocal = we.slotLocalPos;
            if (slotLocal != null) {
                wx = baseX + slotLocal.x * shipCos - slotLocal.y * shipSin;
                wy = baseY + slotLocal.x * shipSin + slotLocal.y * shipCos;
            } else {
                Vector2f wLoc = weapon.getLocation();
                wx = wLoc.x + offsetX;
                wy = wLoc.y + offsetY;
            }
            if (we.isDecoBeam) {
                Vector2f decoOffset = weapon.getRenderOffsetForDecorativeBeamWeaponsOnly();
                if (decoOffset != null && (decoOffset.x != 0f || decoOffset.y != 0f)) {
                    wx += decoOffset.x * shipCos - decoOffset.y * shipSin;
                    wy += decoOffset.x * shipSin + decoOffset.y * shipCos;
                }
            }

            if (we.hasUnder && we.underMeta.baseTexId > 0) {
                SpriteAPI underSprite = we.underSprite;
                ssoGlib$recordSpriteDirectCached(frame, underSprite, we.underMeta,
                        we.underMatTexId, we.underNormTexId, we.underSurfTexId, we.underNormMagnitude,
                        we.underMeta.blendSrc, we.underMeta.blendDst,
                        wx, wy, underSprite.getAngle(), Math.min(shipAlpha, underSprite.getAlphaMult()),
                        1.0f, false, true, normalFlatness);
            }

            boolean hasBarrel = we.hasBarrel && we.barrelMeta.baseTexId > 0;
            boolean barrelBelow = hasBarrel && we.renderBarrelBelow;
            if (barrelBelow) {
                SpriteAPI barrelSprite = we.barrelSprite;
                ssoGlib$captureWeaponBarrelCached(frame, barrelCapture, scratchPos, weapon, barrelSprite, we.barrelMeta,
                        we.barrelMatTexId, we.barrelNormTexId, we.barrelSurfTexId, we.barrelNormMagnitude,
                        wx, wy, Math.min(shipAlpha, barrelSprite.getAlphaMult()), normalFlatness);
            }

            SpriteAPI mainSprite = we.frameMainSprite;
            ShipGlibCache.SpriteMeta mainMeta = we.frameMainMeta;
            if (mainSprite != null && mainMeta != null && mainMeta.baseTexId > 0) {
                ssoGlib$recordSpriteDirectCached(frame, mainSprite, mainMeta,
                        we.mainMatTexId, we.mainNormTexId, we.mainSurfTexId, we.mainNormMagnitude,
                        mainMeta.blendSrc, mainMeta.blendDst,
                        wx, wy, mainSprite.getAngle(), Math.min(shipAlpha, mainSprite.getAlphaMult()),
                        1.0f, false, true, normalFlatness);
            }

            if (hasBarrel && !barrelBelow) {
                SpriteAPI barrelSprite = we.barrelSprite;
                ssoGlib$captureWeaponBarrelCached(frame, barrelCapture, scratchPos, weapon, barrelSprite, we.barrelMeta,
                        we.barrelMatTexId, we.barrelNormTexId, we.barrelSurfTexId, we.barrelNormMagnitude,
                        wx, wy, Math.min(shipAlpha, barrelSprite.getAlphaMult()), normalFlatness);
            }

            List<MissileRenderDataAPI> missileRenderData = we.frameMissileData;
            if (missileRenderData != null) {
                ShipGlibCache.ChannelTexEntry<TextureEntry>[] multiTex = we.frameMissileMultiTex;
                ShipGlibCache.SpriteMeta[] multiMeta = we.frameMissileMultiMeta;
                for (int m = 0, mn = missileRenderData.size(); m < mn; m++) {
                    MissileRenderDataAPI msl = missileRenderData.get(m);
                    ShipGlibCache.SpriteMeta mMeta = multiMeta != null ? multiMeta[m] : we.cachedMissileMeta;
                    if (mMeta == null || mMeta.baseTexId <= 0) {
                        continue;
                    }
                    SpriteAPI origMsl = msl.getSprite();
                    if (origMsl == null) {
                        continue;
                    }
                    ShipGlibCache.ChannelTexEntry<TextureEntry> mTex = multiTex != null ? multiTex[m] : we.cachedMissileTex;
                    int matTexId = mTex != null ? mTex.matTexId : 0;
                    int normTexId = mTex != null ? mTex.normTexId : 0;
                    int surfTexId = mTex != null ? mTex.surfTexId : 0;
                    float normMag = mTex != null ? mTex.normMagnitude : 1.0f;
                    Vector2f mLoc = msl.getMissileCenterLocation();
                    float mslAlpha = Math.min(shipAlpha, origMsl.getAlphaMult()) * msl.getBrightness();
                    ssoGlib$recordSpriteDirectCached(frame, origMsl, mMeta,
                            matTexId, normTexId, surfTexId, normMag,
                            mMeta.blendSrc, mMeta.blendDst,
                            mLoc.x + offsetX, mLoc.y + offsetY, msl.getMissileFacing() - 90f, mslAlpha,
                            1.0f, false, true, normalFlatness);
                }
            }
        }
    }

    @Unique
    private static void ssoGlib$captureWeaponBarrelCached(MrtFrameData frame,
                                                          BarrelCaptureSprite capture,
                                                          Vector2f scratchPos,
                                                          WeaponAPI weapon,
                                                          SpriteAPI origBarrel,
                                                          ShipGlibCache.SpriteMeta barrelMeta,
                                                          int matTexId, int normTexId, int surfTexId, float normMagnitude,
                                                          float wx, float wy, float alphaMult, float normalFlatness) {
        float oneMinusFlat = normTexId > 0 ? (1.0f - normalFlatness) * normMagnitude : -1.0f;
        capture.beginCaptureCached(frame, origBarrel, barrelMeta,
                matTexId, normTexId, surfTexId,
                origBarrel.getAngle(), origBarrel.getColor(), alphaMult, oneMinusFlat);
        try {
            scratchPos.set(wx, wy);
            weapon.renderBarrel(capture, scratchPos, alphaMult);
        } finally {
            capture.endCapture();
        }
    }

    @Unique
    private static void ssoGlib$recordSpriteDirectCached(MrtFrameData frame, SpriteAPI orig,
                                                         ShipGlibCache.SpriteMeta meta,
                                                         int matTexId, int normTexId, int surfTexId, float normMagnitude,
                                                         int blendSrc, int blendDst,
                                                         float pivotX, float pivotY, float angleDeg, float alphaMult,
                                                         float defaultMatBrightness, boolean darkenMissingMat,
                                                         boolean tintPresentMatWithOrigColor, float normalFlatness) {
        ssoGlib$recordSpriteDirectCachedWithStencil(frame, MrtFrameData.NO_STENCIL, orig, meta,
                matTexId, normTexId, surfTexId, normMagnitude,
                blendSrc, blendDst,
                pivotX, pivotY, angleDeg, alphaMult,
                defaultMatBrightness, darkenMissingMat, tintPresentMatWithOrigColor, normalFlatness);
    }

    @Unique
    private static void ssoGlib$recordSpriteDirectCachedWithStencil(MrtFrameData frame, int stencilIndex,
                                                                    SpriteAPI orig, ShipGlibCache.SpriteMeta meta,
                                                                    int matTexId, int normTexId, int surfTexId, float normMagnitude,
                                                                    int blendSrc, int blendDst,
                                                                    float pivotX, float pivotY, float angleDeg, float alphaMult,
                                                                    float defaultMatBrightness, boolean darkenMissingMat,
                                                                    boolean tintPresentMatWithOrigColor, float normalFlatness) {
        int baseTex = meta.baseTexId;
        if (baseTex <= 0) {
            return;
        }

        Color c = orig.getColor();
        float cr = c != null ? c.getRed() * INV_255 : 1.0f;
        float cg = c != null ? c.getGreen() * INV_255 : 1.0f;
        float cb = c != null ? c.getBlue() * INV_255 : 1.0f;
        float ca = c != null ? c.getAlpha() * INV_255 : 1.0f;

        float matR;
        float matG;
        float matB;
        float matA;
        if (matTexId > 0) {
            if (tintPresentMatWithOrigColor) {
                matR = cr;
                matG = cg;
                matB = cb;
                matA = ca * alphaMult;
            } else {
                matR = 1.0f;
                matG = 1.0f;
                matB = 1.0f;
                matA = alphaMult;
            }
        } else if (darkenMissingMat) {
            matR = cr * defaultMatBrightness;
            matG = cg * defaultMatBrightness;
            matB = cb * defaultMatBrightness;
            matA = ca * alphaMult;
        } else {
            matR = cr;
            matG = cg;
            matB = cb;
            matA = ca * alphaMult;
        }

        float oneMinusFlat = normTexId > 0 ? (1.0f - normalFlatness) * normMagnitude : -1.0f;
        float normSurfAlpha = ca * alphaMult;

        frame.addInstanceWithStencil(
                stencilIndex,
                baseTex, matTexId, normTexId, surfTexId,
                blendSrc, blendDst,
                pivotX, pivotY,
                meta.width, meta.height,
                meta.resolvedCenterX, meta.resolvedCenterY,
                angleDeg,
                meta.texX, meta.texY, meta.texWidth, meta.texHeight,
                MrtFrameData.packRgbaUnorm8(matR, matG, matB, matA),
                angleDeg, oneMinusFlat, normSurfAlpha
        );
    }

    @Unique
    private static void ssoGlib$recordSpriteDirect(MrtFrameData frame, SpriteAPI orig,
                                                   int matTexId, int normTexId, int surfTexId, float normMagnitude,
                                                   int blendSrc, int blendDst,
                                                   float pivotX, float pivotY, float angleDeg, float alphaMult,
                                                   float defaultMatBrightness, boolean darkenMissingMat,
                                                   boolean tintPresentMatWithOrigColor, float normalFlatness) {
        int baseTex = orig.getTextureId();
        if (baseTex <= 0) {
            return;
        }
        ssoGlib$recordSpriteDirectWithTexId(frame, MrtFrameData.NO_STENCIL, orig, baseTex,
                matTexId, normTexId, surfTexId, normMagnitude,
                blendSrc, blendDst,
                pivotX, pivotY, angleDeg, alphaMult,
                defaultMatBrightness, darkenMissingMat, tintPresentMatWithOrigColor, normalFlatness);
    }

    @Unique
    private static void ssoGlib$recordSpriteDirectWithTexId(MrtFrameData frame, int stencilIndex, SpriteAPI orig, int baseTex,
                                                            int matTexId, int normTexId, int surfTexId, float normMagnitude,
                                                            int blendSrc, int blendDst,
                                                            float pivotX, float pivotY, float angleDeg, float alphaMult,
                                                            float defaultMatBrightness, boolean darkenMissingMat,
                                                            boolean tintPresentMatWithOrigColor, float normalFlatness) {
        if (baseTex <= 0) {
            return;
        }

        Color c = orig.getColor();
        float cr = c != null ? c.getRed() * INV_255 : 1.0f;
        float cg = c != null ? c.getGreen() * INV_255 : 1.0f;
        float cb = c != null ? c.getBlue() * INV_255 : 1.0f;
        float ca = c != null ? c.getAlpha() * INV_255 : 1.0f;

        float matR;
        float matG;
        float matB;
        float matA;
        if (matTexId > 0) {
            if (tintPresentMatWithOrigColor) {
                matR = cr;
                matG = cg;
                matB = cb;
                matA = ca * alphaMult;
            } else {
                matR = 1.0f;
                matG = 1.0f;
                matB = 1.0f;
                matA = alphaMult;
            }
        } else if (darkenMissingMat) {
            matR = cr * defaultMatBrightness;
            matG = cg * defaultMatBrightness;
            matB = cb * defaultMatBrightness;
            matA = ca * alphaMult;
        } else {
            matR = cr;
            matG = cg;
            matB = cb;
            matA = ca * alphaMult;
        }

        float oneMinusFlat = normTexId > 0 ? (1.0f - normalFlatness) * normMagnitude : -1.0f;
        float normSurfAlpha = ca * alphaMult;
        float w = orig.getWidth();
        float h = orig.getHeight();
        float rawCx = orig.getCenterX();
        float rawCy = orig.getCenterY();
        float effCx = MrtFrameData.resolveCenterX(rawCx, rawCy, w);
        float effCy = MrtFrameData.resolveCenterY(rawCx, rawCy, h);

        frame.addInstanceWithStencil(
                stencilIndex,
                baseTex, matTexId, normTexId, surfTexId,
                blendSrc, blendDst,
                pivotX, pivotY,
                w, h,
                effCx, effCy,
                angleDeg,
                orig.getTexX(), orig.getTexY(), orig.getTexWidth(), orig.getTexHeight(),
                MrtFrameData.packRgbaUnorm8(matR, matG, matB, matA),
                angleDeg, oneMinusFlat, normSurfAlpha
        );
    }

    @Unique
    private void ssoGlib$renderLightsDirect(ViewportAPI viewport) {
        LightBatchPacker packer = ssoGlib$lightPacker;
        packer.reset();

        float sizeScale = GraphicsLibSettings.sizeScale();
        float intensityScale = GraphicsLibSettings.intensityScale();
        float lightDepth = GraphicsLibSettings.lightDepth();
        int maxLineLights = GraphicsLibSettings.maximumLineLights();
        int maxLights = Math.min(GraphicsLibSettings.maximumLights(), LightBatchPacker.MAX_LIGHTS);
        float scaleFactor = Display.getPixelScaleFactor();
        float safePixelScale = (Float.isFinite(scaleFactor) && scaleFactor > 1.0f) ? scaleFactor : 1.0f;
        float screenScaleMult = Global.getSettings().getScreenScaleMult();
        float scaleToUvX = (screenScaleMult * safePixelScale) / ShaderLib.getInternalWidth();
        float scaleToUvY = (screenScaleMult * safePixelScale) / ShaderLib.getInternalHeight();
        float unitsToUvScale = safePixelScale / (ShaderLib.getInternalHeight() * viewport.getViewMult());
        int lineCount = 0;

        List<LightAPI> lights = ssoGlib$currentLights;
        for (int i = 0, n = lights.size(); i < n; i++) {
            if (packer.totalCount() >= maxLights) {
                break;
            }
            LightAPI light = lights.get(i);
            int type = light.getType();
            if (type == 1 && lineCount >= maxLineLights) {
                continue;
            }
            float intensity = light.getIntensity() * intensityScale;
            if (intensity <= 0f) {
                continue;
            }

            if (type == 3) {
                Vector3f dir = light.getDirection();
                Vector3f col = light.getColor();
                packer.addDirectional(dir.x, dir.y, dir.z, col.x, col.y, col.z,
                        light.getSpecularIntensity(), intensity);
                continue;
            }

            float rawSize = light.getSize();
            float sizeWorld = rawSize * sizeScale;
            if (sizeWorld <= 0f) {
                continue;
            }
            float heightWorld = Math.max(light.getHeight(), rawSize * lightDepth);

            Vector2f loc = light.getLocation();
            if (type == 1) {
                Vector2f loc2 = light.getLocation2();
                if (!ShaderLib.isOnScreen(loc, loc2, sizeWorld)) {
                    continue;
                }
                ssoGlib$worldToUv(loc, viewport, scaleToUvX, scaleToUvY, ssoGlib$scratchUv);
                ssoGlib$worldToUv(loc2, viewport, scaleToUvX, scaleToUvY, ssoGlib$scratchUv2);
                Vector3f col = light.getColor();
                packer.addLine(
                        ssoGlib$scratchUv.x, ssoGlib$scratchUv.y,
                        ssoGlib$scratchUv2.x, ssoGlib$scratchUv2.y,
                        sizeWorld * unitsToUvScale,
                        col.x, col.y, col.z,
                        intensity,
                        heightWorld * unitsToUvScale);
                lineCount++;
            } else if (type == 2) {
                if (!ShaderLib.isOnScreen(loc, sizeWorld)) {
                    continue;
                }
                ssoGlib$worldToUv(loc, viewport, scaleToUvX, scaleToUvY, ssoGlib$scratchUv);
                Vector3f col = light.getColor();
                packer.addCone(
                        ssoGlib$scratchUv.x, ssoGlib$scratchUv.y,
                        sizeWorld * unitsToUvScale,
                        col.x, col.y, col.z,
                        intensity,
                        light.getArcStart() * DEG_TO_RAD,
                        light.getArcEnd() * DEG_TO_RAD,
                        heightWorld * unitsToUvScale);
            } else {
                if (!ShaderLib.isOnScreen(loc, sizeWorld)) {
                    continue;
                }
                ssoGlib$worldToUv(loc, viewport, scaleToUvX, scaleToUvY, ssoGlib$scratchUv);
                Vector3f col = light.getColor();
                packer.addPoint(
                        ssoGlib$scratchUv.x, ssoGlib$scratchUv.y,
                        sizeWorld * unitsToUvScale,
                        col.x, col.y, col.z,
                        intensity,
                        light.getSpecularIntensity(),
                        heightWorld * unitsToUvScale);
            }
        }

        int screenTex = ShaderLib.getScreenTexture();
        int fgTex = ShaderLib.getForegroundTexture(viewport);
        int auxTex = ShaderLib.getAuxiliaryBufferTexture();
        float visibleU = ShaderLib.getVisibleU();
        float visibleV = ShaderLib.getVisibleV();
        int displayW = (int) Global.getSettings().getScreenWidthPixels();
        int displayH = (int) Global.getSettings().getScreenHeightPixels();
        int physW = (int) (displayW * scaleFactor);
        int physH = (int) (displayH * scaleFactor);

        int fboApiMode = ssoGlib$fboApiMode();
        DirectLightAndBloomRenderer directLight = ssoGlib$directLightAndBloom;
        int rttW = ShaderLib.getInternalWidth();
        int rttH = ShaderLib.getInternalHeight();
        boolean firstScreenCopy = GlibRuntimeBridge.consumeFirstScreenCopy();
        int bloomViewportW = 0;
        int bloomViewportH = 0;
        if (bloomEnabled) {
            int bloomMips = Math.max(1, GraphicsLibSettings.bloomMips());
            float bloomScale = 1.0f / (float) (1 << (bloomMips - 1));
            bloomViewportW = Math.max(1, Math.round(physW * bloomScale));
            bloomViewportH = Math.max(1, Math.round(physH * bloomScale));
        }
        LightFrameData lightFrame = ssoGlib$lightFramePool.acquire();
        lightFrame.packLightsFrom(packer);
        lightFrame.configureScreenAndTextures(
                screenTex, fgTex, normalTex, auxTex,
                firstScreenCopy, rttW, rttH,
                visibleU, visibleV, physW, physH,
                fboApiMode, GraphicsLibSettings.extraScreenClear());
        lightFrame.configureBloom(
                bloomEnabled, bloomViewportW, bloomViewportH,
                hdrBufferId, hdrBuffer2Id, hdrBuffer3Id,
                hdrTex, hdrTex2, hdrTex3);
        GlibRuntimeBridge.renderThreadExecutor().submit(() -> directLight.renderFrameAndRecycle(lightFrame));
    }

    @Unique
    private static int ssoGlib$fboApiMode() {
        if (ShaderLib.useBufferCore()) {
            return DirectLightAndBloomRenderer.FBO_API_CORE;
        }
        if (ShaderLib.useBufferARB()) {
            return DirectLightAndBloomRenderer.FBO_API_ARB;
        }
        return DirectLightAndBloomRenderer.FBO_API_EXT;
    }

    @Unique
    private static void ssoGlib$worldToUv(Vector2f worldPos, ViewportAPI viewport,
                                          float scaleToUvX, float scaleToUvY, Vector2f outUv) {
        outUv.x = viewport.convertWorldXtoScreenX(worldPos.x) * scaleToUvX;
        outUv.y = viewport.convertWorldYtoScreenY(worldPos.y) * scaleToUvY;
    }

    @Unique
    private static int ssoGlib$channelMask(boolean loadMat, boolean loadNorm, boolean loadSurf) {
        return (loadMat ? 1 : 0) | (loadNorm ? 2 : 0) | (loadSurf ? 4 : 0);
    }

    @Unique
    private static int ssoGlib$extractTexId(TextureEntry entry) {
        return (entry != null && entry.sprite != null) ? entry.sprite.getTextureId() : 0;
    }

    @Unique
    private static float ssoGlib$extractNormMagnitude(TextureEntry entry, int normTexId) {
        return (normTexId > 0 && entry != null) ? entry.magnitude : 1.0f;
    }

    @Unique
    private static boolean ssoGlib$entryReady(TextureEntry entry, int texId) {
        return entry == null || (entry.loaded && entry.sprite != null && texId > 0);
    }

    @Unique
    private static void ssoGlib$fillChannelEntry(ShipGlibCache.ChannelTexEntry<TextureEntry> dst, int mask,
                                                 TextureEntry mat, TextureEntry norm, TextureEntry surf) {
        int matTexId = ssoGlib$extractTexId(mat);
        int normTexId = ssoGlib$extractTexId(norm);
        int surfTexId = ssoGlib$extractTexId(surf);
        dst.mask = mask;
        dst.matEntry = mat;
        dst.normEntry = norm;
        dst.surfEntry = surf;
        dst.matTexId = matTexId;
        dst.normTexId = normTexId;
        dst.surfTexId = surfTexId;
        dst.normMagnitude = ssoGlib$extractNormMagnitude(norm, normTexId);
        dst.allLoaded = ssoGlib$entryReady(mat, matTexId)
                && ssoGlib$entryReady(norm, normTexId)
                && ssoGlib$entryReady(surf, surfTexId);
    }

    @Unique
    private ShipGlibCache.ChannelTexEntry<TextureEntry> ssoGlib$resolveAsteroidTextures(
            CombatAsteroidAPI asteroid, int key,
            boolean loadMat, boolean loadNorm, boolean loadSurf) {
        int mask = ssoGlib$channelMask(loadMat, loadNorm, loadSurf);
        ShipGlibCache.ChannelTexEntry<TextureEntry> cached = ssoGlib$asteroidTexCache.get(key);
        if (cached != null && cached.mask == mask && cached.allLoaded) {
            return cached;
        }
        String asteroidType = ShaderModPlugin.ASTEROID_MAP.getOrDefault(key, "nil");
        TextureEntry mat = loadMat ? TextureData.getTextureData(asteroidType, TextureDataType.MATERIAL_MAP, ObjectType.ASTEROID, 0) : null;
        TextureEntry norm = loadNorm ? TextureData.getTextureDataWithAutoGen(asteroidType, TextureDataType.NORMAL_MAP, ObjectType.ASTEROID, 0, asteroid, false) : null;
        TextureEntry surf = loadSurf ? TextureData.getTextureData(asteroidType, TextureDataType.SURFACE_MAP, ObjectType.ASTEROID, 0) : null;
        if (cached == null) {
            cached = new ShipGlibCache.ChannelTexEntry<>();
            ssoGlib$asteroidTexCache.put(key, cached);
        }
        ssoGlib$fillChannelEntry(cached, mask, mat, norm, surf);
        return cached;
    }

    @Unique
    private void ssoGlib$resolveShipTexturesCached(ShipAPI ship,
                                                   ShipGlibCache.ShipCacheEntry<TextureEntry> entry,
                                                   Map<ShipAPI, String> ovdMap,
                                                   boolean loadMat, boolean loadNorm, boolean loadSurf) {
        int mask = ssoGlib$channelMask(loadMat, loadNorm, loadSurf);
        String currentOvd = ovdMap != null ? ovdMap.get(ship) : null;
        if (entry.lastShipMask == mask && entry.shipAllLoaded && Objects.equals(entry.lastShipOvd, currentOvd)) {
            return;
        }
        TextureEntry mat = loadMat ? ShaderLib.getShipTexture(ship, TextureDataType.MATERIAL_MAP) : null;
        TextureEntry norm = loadNorm ? ShaderLib.getShipTexture(ship, TextureDataType.NORMAL_MAP) : null;
        TextureEntry surf = loadSurf ? ShaderLib.getShipTexture(ship, TextureDataType.SURFACE_MAP) : null;
        int matTexId = ssoGlib$extractTexId(mat);
        int normTexId = ssoGlib$extractTexId(norm);
        int surfTexId = ssoGlib$extractTexId(surf);
        entry.shipMat = mat;
        entry.shipNorm = norm;
        entry.shipSurf = surf;
        entry.shipMatTexId = matTexId;
        entry.shipNormTexId = normTexId;
        entry.shipSurfTexId = surfTexId;
        entry.shipNormMagnitude = ssoGlib$extractNormMagnitude(norm, normTexId);
        entry.lastShipMask = mask;
        entry.lastShipOvd = currentOvd;
        entry.shipAllLoaded = ssoGlib$entryReady(mat, matTexId)
                && ssoGlib$entryReady(norm, normTexId)
                && ssoGlib$entryReady(surf, surfTexId);
    }

    @Unique
    @SuppressWarnings("unchecked")
    private ShipGlibCache.ChannelTexEntry<TextureEntry> ssoGlib$resolveCoverTextures(
            String hullStyleId, int coverSlotIndex, ShipAPI ship,
            boolean loadMat, boolean loadNorm, boolean loadSurf) {
        int mask = ssoGlib$channelMask(loadMat, loadNorm, loadSurf);
        ShipGlibCache.ChannelTexEntry<TextureEntry>[] bucket = ssoGlib$coverTexCache.get(hullStyleId);
        ShipGlibCache.ChannelTexEntry<TextureEntry> cached = bucket != null ? bucket[coverSlotIndex] : null;
        if (cached != null && cached.mask == mask && cached.allLoaded) {
            return cached;
        }
        ObjectType coverType = ssoGlib$coverObjectTypeByIndex(coverSlotIndex);
        TextureEntry mat = loadMat ? TextureData.getTextureData(hullStyleId, TextureDataType.MATERIAL_MAP, coverType, 0) : null;
        TextureEntry norm = loadNorm ? TextureData.getTextureDataWithAutoGen(hullStyleId, TextureDataType.NORMAL_MAP, coverType, 0, ship, false) : null;
        TextureEntry surf = loadSurf ? TextureData.getTextureData(hullStyleId, TextureDataType.SURFACE_MAP, coverType, 0) : null;
        if (bucket == null) {
            bucket = (ShipGlibCache.ChannelTexEntry<TextureEntry>[]) new ShipGlibCache.ChannelTexEntry<?>[6];
            ssoGlib$coverTexCache.put(hullStyleId, bucket);
        }
        if (cached == null) {
            cached = new ShipGlibCache.ChannelTexEntry<>();
            bucket[coverSlotIndex] = cached;
        }
        ssoGlib$fillChannelEntry(cached, mask, mat, norm, surf);
        return cached;
    }

    @Unique
    private void ssoGlib$resolveWeaponTexturesCached(WeaponAPI weapon,
                                                     ShipGlibCache.WeaponCacheEntry<TextureEntry> we,
                                                     Map<WeaponAPI, String> ovdMap,
                                                     int frame, int mask,
                                                     boolean loadMat, boolean loadNorm, boolean loadSurf,
                                                     boolean hasUnderNow, boolean hasBarrelNow, boolean hasMainNow) {
        String currentOvd = ovdMap != null ? ovdMap.get(weapon) : null;
        boolean ovdSame = (currentOvd == we.lastWpnOvd) || (currentOvd != null && currentOvd.equals(we.lastWpnOvd));
        boolean structureMatch = we.lastWpnMask == mask
                && we.hasUnder == hasUnderNow
                && we.hasBarrel == hasBarrelNow
                && we.hasMain == hasMainNow
                && ovdSame;
        if (structureMatch && we.staticAllLoaded) {
            if (we.lastAnimFrame == frame && we.mainAllLoaded) {
                return;
            }
            if (hasMainNow) {
                if (we.hasAnimation) {
                    ShipGlibCache.ChannelTexEntry<TextureEntry> animEntry = we.getOrCreateAnimMainTex(frame);
                    if (animEntry != null && animEntry.mask == mask && animEntry.allLoaded) {
                        we.mainMat = animEntry.matEntry;
                        we.mainNorm = animEntry.normEntry;
                        we.mainSurf = animEntry.surfEntry;
                        we.mainMatTexId = animEntry.matTexId;
                        we.mainNormTexId = animEntry.normTexId;
                        we.mainSurfTexId = animEntry.surfTexId;
                        we.mainNormMagnitude = animEntry.normMagnitude;
                        we.lastAnimFrame = frame;
                        we.mainAllLoaded = true;
                        return;
                    }
                    ObjectType mainType = we.isHardpoint ? ObjectType.HARDPOINT : ObjectType.TURRET;
                    TextureEntry mat = loadMat ? ShaderLib.getWeaponTexture(weapon, TextureDataType.MATERIAL_MAP, mainType, frame) : null;
                    TextureEntry norm = loadNorm ? ShaderLib.getWeaponTexture(weapon, TextureDataType.NORMAL_MAP, mainType, frame) : null;
                    TextureEntry surf = loadSurf ? ShaderLib.getWeaponTexture(weapon, TextureDataType.SURFACE_MAP, mainType, frame) : null;
                    int matTexId = ssoGlib$extractTexId(mat);
                    int normTexId = ssoGlib$extractTexId(norm);
                    int surfTexId = ssoGlib$extractTexId(surf);
                    float normMag = ssoGlib$extractNormMagnitude(norm, normTexId);
                    boolean loaded = ssoGlib$entryReady(mat, matTexId)
                            && ssoGlib$entryReady(norm, normTexId)
                            && ssoGlib$entryReady(surf, surfTexId);
                    we.mainMat = mat;
                    we.mainNorm = norm;
                    we.mainSurf = surf;
                    we.mainMatTexId = matTexId;
                    we.mainNormTexId = normTexId;
                    we.mainSurfTexId = surfTexId;
                    we.mainNormMagnitude = normMag;
                    we.lastAnimFrame = frame;
                    we.mainAllLoaded = loaded;
                    if (animEntry != null) {
                        animEntry.mask = mask;
                        animEntry.matEntry = mat;
                        animEntry.normEntry = norm;
                        animEntry.surfEntry = surf;
                        animEntry.matTexId = matTexId;
                        animEntry.normTexId = normTexId;
                        animEntry.surfTexId = surfTexId;
                        animEntry.normMagnitude = normMag;
                        animEntry.allLoaded = loaded;
                    }
                    return;
                }
                ObjectType mainType = we.isHardpoint ? ObjectType.HARDPOINT : ObjectType.TURRET;
                we.mainMat = loadMat ? ShaderLib.getWeaponTexture(weapon, TextureDataType.MATERIAL_MAP, mainType, frame) : null;
                we.mainNorm = loadNorm ? ShaderLib.getWeaponTexture(weapon, TextureDataType.NORMAL_MAP, mainType, frame) : null;
                we.mainSurf = loadSurf ? ShaderLib.getWeaponTexture(weapon, TextureDataType.SURFACE_MAP, mainType, frame) : null;
                we.mainMatTexId = ssoGlib$extractTexId(we.mainMat);
                we.mainNormTexId = ssoGlib$extractTexId(we.mainNorm);
                we.mainSurfTexId = ssoGlib$extractTexId(we.mainSurf);
                we.mainNormMagnitude = ssoGlib$extractNormMagnitude(we.mainNorm, we.mainNormTexId);
                we.lastAnimFrame = frame;
                we.mainAllLoaded = ssoGlib$entryReady(we.mainMat, we.mainMatTexId)
                        && ssoGlib$entryReady(we.mainNorm, we.mainNormTexId)
                        && ssoGlib$entryReady(we.mainSurf, we.mainSurfTexId);
                return;
            }
            we.lastAnimFrame = frame;
            we.mainAllLoaded = true;
            return;
        }

        if (we.lastWpnMask != mask || !ovdSame) {
            we.clearAnimMainTexCache();
        }
        we.hasUnder = hasUnderNow;
        we.hasBarrel = hasBarrelNow;
        we.hasMain = hasMainNow;
        we.lastWpnMask = mask;
        we.lastAnimFrame = frame;

        if (hasUnderNow) {
            ObjectType underType = we.isHardpoint ? ObjectType.HARDPOINT_UNDER : ObjectType.TURRET_UNDER;
            we.underMat = loadMat ? ShaderLib.getWeaponTexture(weapon, TextureDataType.MATERIAL_MAP, underType, 0) : null;
            we.underNorm = loadNorm ? ShaderLib.getWeaponTexture(weapon, TextureDataType.NORMAL_MAP, underType, 0) : null;
            we.underSurf = loadSurf ? ShaderLib.getWeaponTexture(weapon, TextureDataType.SURFACE_MAP, underType, 0) : null;
            we.underMatTexId = ssoGlib$extractTexId(we.underMat);
            we.underNormTexId = ssoGlib$extractTexId(we.underNorm);
            we.underSurfTexId = ssoGlib$extractTexId(we.underSurf);
            we.underNormMagnitude = ssoGlib$extractNormMagnitude(we.underNorm, we.underNormTexId);
        } else {
            we.underMat = null;
            we.underNorm = null;
            we.underSurf = null;
            we.underMatTexId = 0;
            we.underNormTexId = 0;
            we.underSurfTexId = 0;
            we.underNormMagnitude = 1.0f;
        }

        if (hasBarrelNow) {
            ObjectType barrelType = we.isHardpoint ? ObjectType.HARDPOINT_BARREL : ObjectType.TURRET_BARREL;
            we.barrelMat = loadMat ? ShaderLib.getWeaponTexture(weapon, TextureDataType.MATERIAL_MAP, barrelType, 0) : null;
            we.barrelNorm = loadNorm ? ShaderLib.getWeaponTexture(weapon, TextureDataType.NORMAL_MAP, barrelType, 0) : null;
            we.barrelSurf = loadSurf ? ShaderLib.getWeaponTexture(weapon, TextureDataType.SURFACE_MAP, barrelType, 0) : null;
            we.barrelMatTexId = ssoGlib$extractTexId(we.barrelMat);
            we.barrelNormTexId = ssoGlib$extractTexId(we.barrelNorm);
            we.barrelSurfTexId = ssoGlib$extractTexId(we.barrelSurf);
            we.barrelNormMagnitude = ssoGlib$extractNormMagnitude(we.barrelNorm, we.barrelNormTexId);
        } else {
            we.barrelMat = null;
            we.barrelNorm = null;
            we.barrelSurf = null;
            we.barrelMatTexId = 0;
            we.barrelNormTexId = 0;
            we.barrelSurfTexId = 0;
            we.barrelNormMagnitude = 1.0f;
        }

        if (hasMainNow) {
            ObjectType mainType = we.isHardpoint ? ObjectType.HARDPOINT : ObjectType.TURRET;
            we.mainMat = loadMat ? ShaderLib.getWeaponTexture(weapon, TextureDataType.MATERIAL_MAP, mainType, frame) : null;
            we.mainNorm = loadNorm ? ShaderLib.getWeaponTexture(weapon, TextureDataType.NORMAL_MAP, mainType, frame) : null;
            we.mainSurf = loadSurf ? ShaderLib.getWeaponTexture(weapon, TextureDataType.SURFACE_MAP, mainType, frame) : null;
            we.mainMatTexId = ssoGlib$extractTexId(we.mainMat);
            we.mainNormTexId = ssoGlib$extractTexId(we.mainNorm);
            we.mainSurfTexId = ssoGlib$extractTexId(we.mainSurf);
            we.mainNormMagnitude = ssoGlib$extractNormMagnitude(we.mainNorm, we.mainNormTexId);
        } else {
            we.mainMat = null;
            we.mainNorm = null;
            we.mainSurf = null;
            we.mainMatTexId = 0;
            we.mainNormTexId = 0;
            we.mainSurfTexId = 0;
            we.mainNormMagnitude = 1.0f;
        }

        we.lastWpnOvd = currentOvd;
        we.staticAllLoaded = ssoGlib$entryReady(we.underMat, we.underMatTexId)
                && ssoGlib$entryReady(we.underNorm, we.underNormTexId)
                && ssoGlib$entryReady(we.underSurf, we.underSurfTexId)
                && ssoGlib$entryReady(we.barrelMat, we.barrelMatTexId)
                && ssoGlib$entryReady(we.barrelNorm, we.barrelNormTexId)
                && ssoGlib$entryReady(we.barrelSurf, we.barrelSurfTexId);
        we.mainAllLoaded = ssoGlib$entryReady(we.mainMat, we.mainMatTexId)
                && ssoGlib$entryReady(we.mainNorm, we.mainNormTexId)
                && ssoGlib$entryReady(we.mainSurf, we.mainSurfTexId);
        if (hasMainNow && we.hasAnimation) {
            ShipGlibCache.ChannelTexEntry<TextureEntry> animEntry = we.getOrCreateAnimMainTex(frame);
            if (animEntry != null) {
                animEntry.mask = mask;
                animEntry.matEntry = we.mainMat;
                animEntry.normEntry = we.mainNorm;
                animEntry.surfEntry = we.mainSurf;
                animEntry.matTexId = we.mainMatTexId;
                animEntry.normTexId = we.mainNormTexId;
                animEntry.surfTexId = we.mainSurfTexId;
                animEntry.normMagnitude = we.mainNormMagnitude;
                animEntry.allLoaded = we.mainAllLoaded;
            }
        }
    }

    @Unique
    private ShipGlibCache.ChannelTexEntry<TextureEntry> ssoGlib$resolveMissileTextures(
            String specId, Object object,
            boolean loadMat, boolean loadNorm, boolean loadSurf) {
        int mask = ssoGlib$channelMask(loadMat, loadNorm, loadSurf);
        ShipGlibCache.ChannelTexEntry<TextureEntry> cached = ssoGlib$missileTexCache.get(specId);
        if (cached != null && cached.mask == mask && cached.allLoaded) {
            return cached;
        }
        TextureEntry mat = loadMat ? TextureData.getTextureData(specId, TextureDataType.MATERIAL_MAP, ObjectType.MISSILE, 0) : null;
        TextureEntry norm = loadNorm ? TextureData.getTextureDataWithAutoGen(specId, TextureDataType.NORMAL_MAP, ObjectType.MISSILE, 0, object, false) : null;
        TextureEntry surf = loadSurf ? TextureData.getTextureData(specId, TextureDataType.SURFACE_MAP, ObjectType.MISSILE, 0) : null;
        if (cached == null) {
            cached = new ShipGlibCache.ChannelTexEntry<>();
            ssoGlib$missileTexCache.put(specId, cached);
        }
        ssoGlib$fillChannelEntry(cached, mask, mat, norm, surf);
        return cached;
    }

    @Unique
    private static SpriteAPI ssoGlib$resolveCoverSpriteByIndex(ShipAPI ship, int coverIdx) {
        if (coverIdx == 0) {
            return ship.getSmallHardpointCover();
        }
        if (coverIdx == 1) {
            return ship.getMediumHardpointCover();
        }
        if (coverIdx == 2) {
            return ship.getLargeHardpointCover();
        }
        if (coverIdx == 3) {
            return ship.getSmallTurretCover();
        }
        if (coverIdx == 4) {
            return ship.getMediumTurretCover();
        }
        return ship.getLargeTurretCover();
    }

    @Unique
    private static ObjectType ssoGlib$coverObjectTypeByIndex(int index) {
        if (index == 0) {
            return ObjectType.HARDPOINT_COVER_SMALL;
        }
        if (index == 1) {
            return ObjectType.HARDPOINT_COVER_MEDIUM;
        }
        if (index == 2) {
            return ObjectType.HARDPOINT_COVER_LARGE;
        }
        if (index == 3) {
            return ObjectType.TURRET_COVER_SMALL;
        }
        if (index == 4) {
            return ObjectType.TURRET_COVER_MEDIUM;
        }
        return ObjectType.TURRET_COVER_LARGE;
    }
}
