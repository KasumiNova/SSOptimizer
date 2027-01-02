package github.kasuminova.ssoglib.mixin;

import com.fs.starfarer.api.AnimationAPI;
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
import github.kasuminova.flare2d.memory.NativeDirectBuffers;
import github.kasuminova.ssoglib.pipeline.BarrelCaptureSprite;
import github.kasuminova.ssoglib.pipeline.EmptySlotCache;
import github.kasuminova.ssoglib.pipeline.LightBatchPacker;
import github.kasuminova.ssoglib.pipeline.LightFrameData;
import github.kasuminova.ssoglib.pipeline.MrtFrameBatch;
import github.kasuminova.ssoglib.pipeline.MrtFrameData;
import github.kasuminova.ssoglib.pipeline.MrtSliceWorkspace;
import github.kasuminova.ssoglib.pipeline.ShipGlibCache;
import github.kasuminova.ssoglib.pipeline.ShipSortBuffer;
import github.kasuminova.ssoglib.render.GlibRuntimeBridge;
import github.kasuminova.ssoglib.render.LightShaderState;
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
import org.jspecify.annotations.Nullable;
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

    @Unique
    private static final int ssoGlib$SPRITE_VERIFY_BASE_FRAMES = 32;

    @Unique
    private static final int ssoGlib$WPN_OVD_SCAN_LIMIT = 64;

    @Unique
    private static final ShipGlibCache.ChannelTexEntry<TextureEntry> ssoGlib$SKIP_MISSILE = new ShipGlibCache.ChannelTexEntry<>();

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
    private final LightShaderState<LightAPI, TextureEntry> ssoGlib$state = new LightShaderState<>();

    @Inject(method = "<init>", at = @At("RETURN"))
    private void ssoGlib$onInit(CallbackInfo ci) {
        if (!enabled) {
            return;
        }
        LightShaderState<LightAPI, TextureEntry> state = ssoGlib$state;
        state.shipSortBuffer = new ShipSortBuffer<>();
        state.emptySlotCache = new EmptySlotCache();
        state.shipGlibCache = new ShipGlibCache<>();
        state.sliceWorkspace = new MrtSliceWorkspace();
        state.lightPacker = new LightBatchPacker();
        MrtFrameData.Pool framePool = new MrtFrameData.Pool();
        MrtFrameBatch.Pool batchPool = new MrtFrameBatch.Pool();
        LightFrameData.Pool lightFramePool = new LightFrameData.Pool();
        state.framePool = framePool;
        state.batchPool = batchPool;
        state.lightFramePool = lightFramePool;
        state.barrelCapture = new BarrelCaptureSprite();
        IntBuffer compatDrawBuffers3 = NativeDirectBuffers
                .allocateGcManaged(3 * Integer.BYTES)
                .asIntBuffer();
        compatDrawBuffers3.put(GL30.GL_COLOR_ATTACHMENT0);
        compatDrawBuffers3.put(GL30.GL_COLOR_ATTACHMENT1);
        compatDrawBuffers3.put(GL30.GL_COLOR_ATTACHMENT2);
        compatDrawBuffers3.flip();
        state.compatDrawBuffers3 = compatDrawBuffers3;
        state.compatDrawBuffer1 = NativeDirectBuffers
                .allocateGcManaged(Integer.BYTES)
                .asIntBuffer();

        RenderThreadExecutor executor = GlibRuntimeBridge.renderThreadExecutor();
        String mrtMode = normalEnabled ? "disabled" : "not-needed";
        boolean mrtReady = !normalEnabled;
        if (normalEnabled && normalTex != 0 && GlibRuntimeBridge.isBridgeReady()) {
            int internalW = ShaderLib.getInternalWidth();
            int internalH = ShaderLib.getInternalHeight();
            int matTex = GlibRuntimeBridge.getForegroundTextureId();
            int surfTex = GlibRuntimeBridge.getAuxiliaryTextureId();

            DirectMrtRenderer direct = new DirectMrtRenderer(executor, framePool, batchPool);
            boolean directOk = Boolean.TRUE.equals(executor.invokeAndWait(
                    () -> direct.initialize(matTex, normalTex, surfTex, internalW, internalH)));
            if (directOk) {
                state.directMrt = direct;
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

            DirectLightAndBloomRenderer directLight = new DirectLightAndBloomRenderer(lightFramePool);
            boolean directLightOk = Boolean.TRUE.equals(executor.invokeAndWait(
                    () -> directLight.initialize(
                            normalEnabled, squareTrans, initialHdrScale,
                            specMult, specHard, visibleU, visibleV,
                            bloomEnabled, bloomQuality, bloomW, bloomH,
                            bloomScale, bloomIntensity, 16.0f)));
            if (directLightOk && (!bloomEnabled || directLight.isBloomReady())) {
                state.directLightAndBloom = directLight;
                lightBloomMode = directLight.modeSummary();
            } else {
                executor.runAndWait(directLight::destroy);
                if (state.directMrt != null) {
                    DirectMrtRenderer toDestroy = state.directMrt;
                    state.directMrt = null;
                    executor.runAndWait(toDestroy::destroy);
                    mrtMode = "disabled";
                }
            }
        }

        if (state.directLightAndBloom != null) {
            Global.getLogger(LightShader.class).log(Level.INFO,
                    "[SSO-GraphicsLib] LightShader 加速通道已初始化: MRT管线=" + mrtMode
                            + ", 光照Bloom=" + lightBloomMode
                            + ", bloom=" + bloomEnabled + ", normal=" + normalEnabled);
        } else {
            state.fallbackLogged = true;
            Global.getLogger(LightShader.class).log(Level.WARN,
                    "[SSO-GraphicsLib] LightShader 现代渲染管线不可用 (MRT管线=" + mrtMode
                            + ", 光照Bloom=" + lightBloomMode
                            + ", bloom=" + bloomEnabled + ", normal=" + normalEnabled
                            + ")，已退回 GraphicsLib 原版 drawLights 渲染路径");
        }
    }

    @Inject(method = "initCombat", at = @At("RETURN"))
    private void ssoGlib$onInitCombat(CallbackInfo ci) {
        ssoGlib$state.clearCombatCaches();
    }

    @Inject(method = "destroy", at = @At("HEAD"))
    private void ssoGlib$onDestroy(CallbackInfo ci) {
        LightShaderState<LightAPI, TextureEntry> state = ssoGlib$state;
        state.clearCombatCaches();
        GlibRuntimeBridge.releaseRenderbufferForFbo(normalBufferId);
        GlibRuntimeBridge.releaseRenderbufferForFbo(hdrBufferId);
        GlibRuntimeBridge.releaseRenderbufferForFbo(hdrBuffer2Id);
        GlibRuntimeBridge.releaseRenderbufferForFbo(hdrBuffer3Id);
        if (state.directMrt != null) {
            DirectMrtRenderer toDestroy = state.directMrt;
            state.directMrt = null;
            GlibRuntimeBridge.renderThreadExecutor().runAndWait(toDestroy::destroy);
        }
        if (state.directLightAndBloom != null) {
            DirectLightAndBloomRenderer toDestroy = state.directLightAndBloom;
            state.directLightAndBloom = null;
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
        ssoGlib$state.currentLights = lights;
    }

    @Inject(method = "drawLights", at = @At("HEAD"), cancellable = true)
    private void ssoGlib$fastDrawLights(ViewportAPI viewport, CallbackInfo ci) {
        LightShaderState<LightAPI, TextureEntry> state = ssoGlib$state;
        if (state.currentLights == null) {
            return;
        }
        boolean canDirectLight = state.directLightAndBloom != null
                && state.directLightAndBloom.isReady()
                && (!bloomEnabled || state.directLightAndBloom.isBloomReady());
        boolean canDirectMrt = normalEnabled
                && state.directMrt != null
                && state.directMrt.isReady()
                && GlibRuntimeBridge.isBridgeReady();
        if (!canDirectLight || (normalEnabled && !canDirectMrt)) {
            if (!state.fallbackLogged) {
                state.fallbackLogged = true;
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
    @SuppressWarnings("unchecked")
    private int ssoGlib$renderMrtScene(ViewportAPI viewport) {
        LightShaderState<LightAPI, TextureEntry> state = ssoGlib$state;
        CombatEngineAPI engine = Global.getCombatEngine();
        float defaultMatBrightness = GraphicsLibSettings.defaultMaterialBrightness();
        float normalFlatness = GraphicsLibSettings.normalFlatness();
        boolean optimizeNormals = GraphicsLibSettings.optimizeNormals();
        boolean autoGenNormals = GraphicsLibSettings.autoGenNormals();
        boolean loadMaterial = TextureData.isLoadMaterial();
        boolean loadNormal = TextureData.isLoadNormal();
        boolean loadSurface = TextureData.isLoadSurface();

        float llx = viewport.getLLX();
        float lly = viewport.getLLY();
        float visibleW = viewport.getVisibleWidth();
        float visibleH = viewport.getVisibleHeight();
        float scaleFactor = GlibRuntimeBridge.displayPixelScaleFactor();
        int physW = (int) (Global.getSettings().getScreenWidthPixels() * scaleFactor);
        int physH = (int) (Global.getSettings().getScreenHeightPixels() * scaleFactor);

        DirectMrtRenderer renderer = state.directMrt;
        RenderThreadExecutor executor = GlibRuntimeBridge.renderThreadExecutor();
        ShipGlibCache<TextureEntry> shipCache = state.shipGlibCache;
        MrtFrameBatch.Pool batchPool = state.batchPool;
        MrtFrameData.Pool framePool = state.framePool;
        ShipSortBuffer<ShipGlibCache.ShipCacheEntry<TextureEntry>> sortBuf = state.shipSortBuffer;
        MrtSliceWorkspace workspace = state.sliceWorkspace;
        BarrelCaptureSprite barrelCapture = state.barrelCapture;
        if (renderer == null || shipCache == null || batchPool == null || framePool == null
                || sortBuf == null || workspace == null || barrelCapture == null) {
            return 0;
        }
        int textureEpoch = GlibRuntimeBridge.textureEpoch();
        shipCache.syncEpoch(textureEpoch);
        state.syncAuxTexCachesEpoch(textureEpoch);
        int frameSeq = ++state.frameSeq;
        if (frameSeq == 0) {
            frameSeq = ++state.frameSeq;
        }

        MrtFrameBatch batch = batchPool.acquire();
        MrtFrameData activeAuxFrame = null;
        int acquiredSlices = 0;
        boolean cleared = false;
        int objectCount = 0;
        int fullMask = ssoGlib$channelMask(loadMaterial, loadNormal, loadSurface, autoGenNormals);

        try {
            List<CombatEntityAPI> asteroids = engine.getAsteroids();
            int asteroidCount = asteroids.size();
            if (asteroidCount > 0) {
                for (int i = 0; i < asteroidCount; i++) {
                    CombatEntityAPI entity = asteroids.get(i);
                    if (!(entity instanceof CombatAsteroidAPI asteroid)) {
                        continue;
                    }
                    Vector2f loc = asteroid.getLocation();
                    if (!ShaderLib.isOnScreen(loc, 100f)) {
                        continue;
                    }
                    Map<String, Object> asteroidData = asteroid.getCustomData();
                    if (asteroidData != null && !asteroidData.isEmpty() && asteroidData.containsKey(LightShader.DO_NOT_RENDER)) {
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
                    ShipGlibCache.ChannelTexEntry<TextureEntry> lastAstTex = state.lastAsteroidTex;
                    ShipGlibCache.ChannelTexEntry<TextureEntry> tex;
                    if (asteroidTexId == state.lastAsteroidTexId
                            && lastAstTex != null
                            && lastAstTex.mask == fullMask
                            && lastAstTex.allLoaded) {
                        tex = lastAstTex;
                    } else {
                        tex = ssoGlib$resolveAsteroidTextures(
                                asteroid, asteroidTexId, fullMask, loadMaterial, loadNormal, loadSurface, autoGenNormals);
                        state.lastAsteroidTexId = asteroidTexId;
                        state.lastAsteroidTex = tex;
                    }
                    if (activeAuxFrame == null) {
                        activeAuxFrame = framePool.acquire();
                    }
                    ShipGlibCache.SpriteMeta astMeta = tex.defaultSpriteMeta;
                    if (astMeta.baseTexId <= 0) {
                        astMeta.captureWithTexId(orig, asteroidTexId);
                    }
                    if (astMeta.baseTexId == asteroidTexId && astMeta.matchesGeometry(orig)) {
                        ssoGlib$recordSpriteDirectCachedWithStencil(activeAuxFrame, MrtFrameData.NO_STENCIL, orig, astMeta,
                                tex.matTexId, tex.normTexId, tex.surfTexId, tex.normMagnitude,
                                astMeta.blendSrc, astMeta.blendDst,
                                loc.x, loc.y, orig.getAngle(), orig.getAlphaMult(),
                                defaultMatBrightness, true, false, normalFlatness);
                    } else {
                        ssoGlib$recordSpriteDirectWithTexId(activeAuxFrame, MrtFrameData.NO_STENCIL, orig, asteroidTexId,
                                tex.matTexId, tex.normTexId, tex.surfTexId, tex.normMagnitude,
                                orig.getBlendSrc(), orig.getBlendDest(),
                                loc.x, loc.y, orig.getAngle(), orig.getAlphaMult(),
                                defaultMatBrightness, true, false, normalFlatness);
                    }
                    objectCount++;
                }
                if (activeAuxFrame != null) {
                    if (!activeAuxFrame.isEmpty()) {
                        batch.addPart(activeAuxFrame);
                    } else {
                        framePool.recycle(activeAuxFrame);
                    }
                    activeAuxFrame = null;
                }
            }

            sortBuf.reset();
            shipCache.beginFrame();
            List<ShipAPI> allShips = engine.getShips();
            for (int i = 0, n = allShips.size(); i < n; i++) {
                ShipAPI ship = allShips.get(i);
                if (ship.isDoNotRender()) {
                    continue;
                }
                if (!ShaderLib.isOnScreen(ship.getLocation(), 1.25f * ship.getCollisionRadius())) {
                    continue;
                }
                Map<String, Object> shipData = ship.getCustomData();
                if (shipData != null && !shipData.isEmpty() && shipData.containsKey(LightShader.DO_NOT_RENDER)) {
                    continue;
                }
                ShipGlibCache.ShipCacheEntry<TextureEntry> shipEntry = shipCache.getOrCreate(ship);
                shipEntry.lastVisibleFrameSeq = frameSeq;
                if (!shipEntry.hullMetaInitialized) {
                    shipEntry.ensureHullMeta(ship);
                }
                sortBuf.add(ship, shipEntry, shipEntry.hullId, shipEntry.hullSortPrefix, shipEntry.underParent);
            }
            shipCache.endFrame();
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

                boolean shipOvdFallbackAll = false;
                if (shipOvdMap != null) {
                    if (shipOvdMap.size() <= shipCount) {
                        for (Map.Entry<ShipAPI, String> ovdEntry : shipOvdMap.entrySet()) {
                            ShipAPI ovdShip = ovdEntry.getKey();
                            if (ovdShip == null) {
                                continue;
                            }
                            ShipGlibCache.ShipCacheEntry<TextureEntry> entry = shipCache.getExisting(ovdShip);
                            if (entry != null && entry.lastVisibleFrameSeq == frameSeq) {
                                entry.frameShipOvd = ovdEntry.getValue();
                                entry.shipOvdFrameSeq = frameSeq;
                            }
                        }
                    } else {
                        shipOvdFallbackAll = true;
                    }
                }

                boolean wpnOvdFallbackAll = false;
                if (wpnOvdMap != null) {
                    if (wpnOvdMap.size() <= ssoGlib$WPN_OVD_SCAN_LIMIT) {
                        for (Map.Entry<WeaponAPI, String> ovdEntry : wpnOvdMap.entrySet()) {
                            WeaponAPI ovdWeapon = ovdEntry.getKey();
                            if (ovdWeapon == null || ovdEntry.getValue() == null) {
                                continue;
                            }
                            ShipAPI owner = ovdWeapon.getShip();
                            if (owner == null) {
                                wpnOvdFallbackAll = true;
                                break;
                            }
                            ShipGlibCache.ShipCacheEntry<TextureEntry> entry = shipCache.getExisting(owner);
                            if (entry != null) {
                                entry.wpnOvdFrameSeq = frameSeq;
                            }
                        }
                    } else {
                        wpnOvdFallbackAll = true;
                    }
                }

                int[] shipWeights = workspace.ensureShipWeightBuffer(shipCount);
                ssoGlib$prepareVisibleShips(
                        sortBuf, shipCount, shipCache, shipWeights,
                        frameSeq, shipOvdMap, shipOvdFallbackAll, wpnOvdMap, wpnOvdFallbackAll,
                        fullMask, optimizeNormals, loadMaterial, loadNormal, loadSurface, autoGenNormals);

                PolygonTriangulator triangulator = GlibRuntimeBridge.polygonTriangulator();
                FrameRangeScheduler scheduler = GlibRuntimeBridge.frameRangeScheduler();
                int sliceCount = workspace.planWeightedSlices(shipCount, scheduler.workerCount());
                if (sliceCount <= 1) {
                    activeAuxFrame = framePool.acquire();
                    Vector2f scratchPos = state.scratchPos;
                    for (int i = 0; i < shipCount; i++) {
                        ShipGlibCache.ShipCacheEntry<TextureEntry> shipEntry = sortBuf.getCacheEntry(i);
                        if (shipEntry == null) {
                            continue;
                        }
                        ssoGlib$packShipDirectMain(activeAuxFrame, sortBuf.get(i), shipEntry,
                                barrelCapture, scratchPos, defaultMatBrightness, normalFlatness, triangulator,
                                loadMaterial, loadNormal, loadSurface, autoGenNormals);
                    }
                    if (!activeAuxFrame.isEmpty()) {
                        batch.addPart(activeAuxFrame);
                    } else {
                        framePool.recycle(activeAuxFrame);
                    }
                    activeAuxFrame = null;
                } else {
                    workspace.acquireSliceFrames(framePool, sliceCount);
                    acquiredSlices = sliceCount;
                    try {
                        scheduler.executeRanges(sliceCount, 1, (sliceStart, sliceEnd) -> {
                            for (int sliceIdx = sliceStart; sliceIdx < sliceEnd; sliceIdx++) {
                                MrtFrameData sliceFrame = workspace.sliceFrame(sliceIdx);
                                if (sliceFrame == null) {
                                    workspace.markSliceFallbackNeeded(sliceIdx);
                                    continue;
                                }
                                sliceFrame.reset();
                                BarrelCaptureSprite sliceBarrel = workspace.barrelCapture(sliceIdx);
                                Vector2f sliceScratchPos = workspace.scratchPos(sliceIdx);
                                int startShip = workspace.sliceStart(sliceIdx);
                                int endShip = workspace.sliceEnd(sliceIdx);
                                boolean failed = false;
                                for (int i = startShip; i < endShip; i++) {
                                    ShipGlibCache.ShipCacheEntry<TextureEntry> shipEntry = sortBuf.getCacheEntry(i);
                                    if (shipEntry == null) {
                                        continue;
                                    }
                                    if (!ssoGlib$packShipDirectWorker(sliceFrame, sortBuf.get(i), shipEntry,
                                            sliceBarrel, sliceScratchPos, defaultMatBrightness, normalFlatness, triangulator)) {
                                        workspace.markSliceFallbackNeeded(sliceIdx);
                                        failed = true;
                                        break;
                                    }
                                }
                                if (!failed) {
                                    workspace.markSliceCompleted(sliceIdx, !sliceFrame.isEmpty());
                                }
                            }
                        });
                        workspace.cancelPending(sliceCount);
                        for (int sliceIdx = 0; sliceIdx < sliceCount; sliceIdx++) {
                            if (workspace.isSliceFallbackNeeded(sliceIdx)) {
                                MrtFrameData sliceFrame = workspace.sliceFrame(sliceIdx);
                                if (sliceFrame == null) {
                                    continue;
                                }
                                sliceFrame.reset();
                                int startShip = workspace.sliceStart(sliceIdx);
                                int endShip = workspace.sliceEnd(sliceIdx);
                                for (int i = startShip; i < endShip; i++) {
                                    ShipGlibCache.ShipCacheEntry<TextureEntry> shipEntry = sortBuf.getCacheEntry(i);
                                    if (shipEntry == null) {
                                        continue;
                                    }
                                    ssoGlib$packShipDirectMain(sliceFrame, sortBuf.get(i), shipEntry,
                                            barrelCapture, state.scratchPos, defaultMatBrightness, normalFlatness,
                                            triangulator, loadMaterial, loadNormal, loadSurface, autoGenNormals);
                                }
                                workspace.markSliceCompleted(sliceIdx, !sliceFrame.isEmpty());
                            }
                        }
                        workspace.detachSliceFramesInto(batch, framePool, sliceCount);
                        acquiredSlices = 0;
                    } catch (RuntimeException | Error failure) {
                        workspace.recycleUnattachedSliceFrames(framePool, acquiredSlices);
                        acquiredSlices = 0;
                        workspace.resetAll();
                        throw failure;
                    }
                }
                objectCount += shipCount;
            }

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
                    if (!batch.isEmpty()) {
                        batch.configureFrame(llx, lly, visibleW, visibleH, physW, physH, !cleared);
                        MrtFrameBatch preBatch = batch;
                        batch = null;
                        try {
                            executor.submit(() -> renderer.renderBatchAndRecycle(preBatch));
                        } catch (RuntimeException | Error failure) {
                            preBatch.recyclePartsAndReset(framePool);
                            batchPool.recycle(preBatch);
                            throw failure;
                        }
                        cleared = true;
                        batch = batchPool.acquire();
                    }
                    cleared = ssoGlib$renderMapObjectsCompatDirect(
                            renderer.fboId(), mapObjects, viewport, normalFlatness,
                            llx, lly, visibleW, visibleH, physW, physH, cleared);
                    objectCount++;
                }
            }

            List<MissileAPI> missiles = engine.getMissiles();
            int missileCount = missiles.size();
            if (missileCount > 0) {
                objectCount += ssoGlib$packVisibleMissiles(
                        missiles, missileCount, batch, fullMask,
                        loadMaterial, loadNormal, loadSurface, autoGenNormals, normalFlatness);
            }

            if (objectCount > 0 && (!batch.isEmpty() || !cleared)) {
                batch.configureFrame(llx, lly, visibleW, visibleH, physW, physH, !cleared);
                MrtFrameBatch finalBatch = batch;
                batch = null;
                try {
                    executor.submit(() -> renderer.renderBatchAndRecycle(finalBatch));
                } catch (RuntimeException | Error failure) {
                    finalBatch.recyclePartsAndReset(framePool);
                    batchPool.recycle(finalBatch);
                    throw failure;
                }
            }
        } finally {
            if (acquiredSlices > 0) {
                workspace.recycleUnattachedSliceFrames(framePool, acquiredSlices);
            }
            if (activeAuxFrame != null) {
                framePool.recycle(activeAuxFrame);
            }
            if (batch != null) {
                batch.recyclePartsAndReset(framePool);
                batchPool.recycle(batch);
            }
        }

        return objectCount;
    }

    @Unique
    private boolean ssoGlib$renderMapObjectsCompatDirect(int fboId, List<MapObjectAPI> mapObjects,
                                                         ViewportAPI viewport, float normalFlatness,
                                                         float llx, float lly, float visibleW, float visibleH,
                                                         int physW, int physH, boolean alreadyCleared) {
        IntBuffer drawBuffers3 = ssoGlib$state.compatDrawBuffers3;
        if (drawBuffers3 == null) {
            return alreadyCleared;
        }
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId);
        GL20.glDrawBuffers(drawBuffers3);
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

        GL20.glDrawBuffers(drawBuffers3);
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
        IntBuffer drawBuffer1 = ssoGlib$state.compatDrawBuffer1;
        if (drawBuffer1 == null) {
            return;
        }
        drawBuffer1.clear();
        drawBuffer1.put(attachmentEnum).flip();
        GL20.glDrawBuffers(drawBuffer1);
    }

    @Unique
    private int ssoGlib$packVisibleMissiles(List<MissileAPI> missiles,
                                            int missileCount,
                                            MrtFrameBatch batch,
                                            int fullMask,
                                            boolean loadMaterial,
                                            boolean loadNormal,
                                            boolean loadSurface,
                                            boolean autoGenNormals,
                                            float normalFlatness) {
        LightShaderState<LightAPI, TextureEntry> state = ssoGlib$state;
        MrtFrameData.Pool framePool = state.framePool;
        if (framePool == null) {
            return 0;
        }
        MrtFrameData missileFrame = null;
        int count = 0;
        MissileSpecAPI lastSpec = null;
        ShipGlibCache.ChannelTexEntry<TextureEntry> lastTex = null;
        try {
            for (int i = 0; i < missileCount; i++) {
                MissileAPI missile = missiles.get(i);
                Vector2f mLoc = missile.getLocation();
                if (!ShaderLib.isOnScreen(mLoc, 1.25f * missile.getCollisionRadius())) {
                    continue;
                }
                MissileSpecAPI spec = missile.getSpec();
                ShipGlibCache.ChannelTexEntry<TextureEntry> tex = null;
                if (spec != null) {
                    if (spec == lastSpec) {
                        tex = lastTex;
                        if (tex == ssoGlib$SKIP_MISSILE) {
                            continue;
                        }
                    } else {
                        tex = state.missileSpecCache.get(spec);
                        if (tex == ssoGlib$SKIP_MISSILE) {
                            lastSpec = spec;
                            lastTex = tex;
                            continue;
                        }
                        if (tex == null) {
                            String typeStr = spec.getTypeString();
                            if (typeStr != null && (typeStr.equals("MOTE") || typeStr.startsWith("FLARE"))) {
                                state.missileSpecCache.put(spec, ssoGlib$SKIP_MISSILE);
                                lastSpec = spec;
                                lastTex = ssoGlib$SKIP_MISSILE;
                                continue;
                            }
                        }
                    }
                }
                Map<String, Object> missileData = missile.getCustomData();
                if (missileData != null && !missileData.isEmpty() && missileData.containsKey(LightShader.DO_NOT_RENDER)) {
                    continue;
                }
                SpriteAPI origMsl = missile.getSpriteAPI();
                if (origMsl == null) {
                    continue;
                }
                if (tex == null || tex.mask != fullMask || !tex.allLoaded) {
                    String specId = missile.getProjectileSpecId();
                    if (specId == null) {
                        continue;
                    }
                    tex = ssoGlib$resolveMissileTextures(
                            specId, fullMask, missile, loadMaterial, loadNormal, loadSurface, autoGenNormals);
                    if (spec != null && tex.mask == fullMask && tex.allLoaded) {
                        state.missileSpecCache.put(spec, tex);
                        lastSpec = spec;
                        lastTex = tex;
                    }
                } else if (spec != null && spec != lastSpec) {
                    lastSpec = spec;
                    lastTex = tex;
                }
                if (missileFrame == null) {
                    missileFrame = framePool.acquire();
                }
                ShipGlibCache.SpriteMeta mslMeta = tex.defaultSpriteMeta;
                if (mslMeta.baseTexId <= 0) {
                    mslMeta.capture(origMsl);
                    if (mslMeta.baseTexId > 0) {
                        ssoGlib$recordSpriteDirectCached(missileFrame, origMsl, mslMeta,
                                tex.matTexId, tex.normTexId, tex.surfTexId, tex.normMagnitude,
                                mslMeta.blendSrc, mslMeta.blendDst,
                                mLoc.x, mLoc.y, origMsl.getAngle(), origMsl.getAlphaMult(),
                                1.0f, false, true, normalFlatness);
                    }
                } else {
                    float w = origMsl.getWidth();
                    float h = origMsl.getHeight();
                    if (w == mslMeta.width && h == mslMeta.height
                            && origMsl.getTexX() == mslMeta.texX && origMsl.getTexY() == mslMeta.texY) {
                        ssoGlib$recordSpriteDirectCached(missileFrame, origMsl, mslMeta,
                                tex.matTexId, tex.normTexId, tex.surfTexId, tex.normMagnitude,
                                mslMeta.blendSrc, mslMeta.blendDst,
                                mLoc.x, mLoc.y, origMsl.getAngle(), origMsl.getAlphaMult(),
                                1.0f, false, true, normalFlatness);
                    } else {
                        int baseTex = origMsl.getTextureId();
                        if (baseTex > 0) {
                            ssoGlib$recordSpriteDirectWithTexIdAndDims(
                                    missileFrame, MrtFrameData.NO_STENCIL, origMsl, baseTex, w, h,
                                    tex.matTexId, tex.normTexId, tex.surfTexId, tex.normMagnitude,
                                    origMsl.getBlendSrc(), origMsl.getBlendDest(),
                                    mLoc.x, mLoc.y, origMsl.getAngle(), origMsl.getAlphaMult(),
                                    1.0f, false, true, normalFlatness);
                        }
                    }
                }
                count++;
            }
            if (missileFrame != null) {
                if (!missileFrame.isEmpty()) {
                    batch.addPart(missileFrame);
                } else {
                    framePool.recycle(missileFrame);
                }
                missileFrame = null;
            }
            return count;
        } finally {
            if (missileFrame != null) {
                framePool.recycle(missileFrame);
            }
        }
    }

    @Unique
    private void ssoGlib$prepareVisibleShips(ShipSortBuffer<ShipGlibCache.ShipCacheEntry<TextureEntry>> sortBuf,
                                             int shipCount,
                                             ShipGlibCache<TextureEntry> shipCache,
                                             int[] shipWeights,
                                             int frameSeq,
                                             @Nullable Map<ShipAPI, String> shipOvdMap,
                                             boolean shipOvdFallbackAll,
                                             @Nullable Map<WeaponAPI, String> wpnOvdMap,
                                             boolean wpnOvdFallbackAll,
                                             int fullMask,
                                             boolean optimizeNormals,
                                             boolean loadMaterial,
                                             boolean loadNormal,
                                             boolean loadSurface,
                                             boolean autoGenNormals) {
        int hulkShipMask = ssoGlib$channelMask(loadMaterial, !optimizeNormals && loadNormal, false, autoGenNormals);
        int hulkWpnMask = ssoGlib$channelMask(loadMaterial, !optimizeNormals && loadNormal, !optimizeNormals && loadSurface, autoGenNormals);
        for (int i = 0; i < shipCount; i++) {
            ShipAPI ship = sortBuf.get(i);
            ShipGlibCache.ShipCacheEntry<TextureEntry> shipEntry = sortBuf.getCacheEntry(i);
            if (shipEntry == null) {
                continue;
            }
            boolean isHulk = ship.isHulk();
            boolean skipNormSurf = optimizeNormals && isHulk;
            boolean renderSprite = !ship.isDoNotRenderSprite();
            boolean renderWeapons = !ship.isDoNotRenderWeapons();
            BoundsAPI bounds = ship.getVisualBounds();
            boolean hulkChanged = shipEntry.lastHulkState != isHulk;

            shipEntry.frameIsHulk = isHulk;
            shipEntry.frameSkipNormSurf = skipNormSurf;
            shipEntry.frameRenderSprite = renderSprite;
            shipEntry.frameRenderWeapons = renderWeapons;
            shipEntry.frameBounds = bounds;

            if (renderSprite) {
                boolean sLoadNorm = !skipNormSurf && loadNormal;
                boolean sLoadSurf = !skipNormSurf && !isHulk && loadSurface;
                int shipMask = isHulk ? hulkShipMask : fullMask;
                String currentShipOvd;
                if (shipOvdFallbackAll && shipOvdMap != null) {
                    currentShipOvd = shipOvdMap.get(ship);
                } else if (shipEntry.shipOvdFrameSeq == frameSeq) {
                    currentShipOvd = shipEntry.frameShipOvd;
                    shipEntry.frameShipOvd = null;
                } else {
                    currentShipOvd = null;
                }
                if (currentShipOvd != null
                        || shipEntry.lastShipOvd != null
                        || shipEntry.lastShipMask != shipMask
                        || !shipEntry.shipAllLoaded) {
                    ssoGlib$resolveShipTexturesCached(
                            ship, shipEntry, currentShipOvd, shipMask,
                            loadMaterial, sLoadNorm, sLoadSurf, autoGenNormals);
                }

                ShipGlibCache.SpriteMeta shipMeta = shipEntry.shipSpriteMeta;
                boolean needSpriteCheck = shipMeta.sprite == null
                        || (shipMeta.baseTexId <= 0 && !shipEntry.shipSpriteEmptyConfirmed)
                        || shipEntry.dynamicShipSprite
                        || hulkChanged
                        || shipEntry.shipSpriteRecheck
                        || shipEntry.spriteVerifyCountdown <= 0;
                if (needSpriteCheck) {
                    SpriteAPI origShip = ship.getSpriteAPI();
                    shipEntry.frameShipSprite = origShip;
                    shipEntry.shipSpriteRecheck = false;
                    if (origShip != null) {
                        int shipTexId = origShip.getTextureId();
                        if (shipMeta.baseTexId > 0 && shipTexId > 0 && shipTexId != shipMeta.baseTexId && !hulkChanged) {
                            shipEntry.dynamicShipSprite = true;
                        }
                        if (shipTexId <= 0) {
                            if (origShip == shipMeta.sprite && shipMeta.baseTexId <= 0 && !hulkChanged) {
                                shipEntry.shipSpriteEmptyConfirmed = true;
                            } else {
                                shipMeta.captureWithTexId(origShip, 0);
                                shipEntry.shipSpriteEmptyConfirmed = false;
                            }
                        } else {
                            shipEntry.shipSpriteEmptyConfirmed = false;
                            boolean spriteChanged = origShip != shipMeta.sprite
                                    || shipTexId != shipMeta.baseTexId
                                    || origShip.getWidth() != shipMeta.width
                                    || origShip.getHeight() != shipMeta.height
                                    || origShip.getTexX() != shipMeta.texX
                                    || origShip.getTexY() != shipMeta.texY;
                            if (spriteChanged) {
                                shipMeta.captureWithTexId(origShip, shipTexId);
                            }
                        }
                    } else if (shipMeta.sprite != null) {
                        shipMeta.clear();
                        shipEntry.shipSpriteEmptyConfirmed = false;
                    }
                    shipEntry.spriteVerifyCountdown = ssoGlib$SPRITE_VERIFY_BASE_FRAMES + (shipEntry.entryId & 31);
                } else {
                    shipEntry.frameShipSprite = null;
                    shipEntry.spriteVerifyCountdown--;
                }
            } else {
                shipEntry.frameShipSprite = null;
                shipEntry.frameShipOvd = null;
            }

            if (!renderWeapons) {
                shipEntry.lastHulkState = isHulk;
                shipWeights[i] = bounds != null ? 3 : 1;
                continue;
            }

            boolean needResync = !shipEntry.weaponsSynced
                    || hulkChanged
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
                if (shipEntry.weaponEntries != null) {
                    ShipGlibCache.WeaponCacheEntry<TextureEntry>[] wEntries = shipEntry.weaponEntries;
                    for (int w = 0, wn = wEntries.length; w < wn; w++) {
                        ShipGlibCache.WeaponCacheEntry<TextureEntry> we = wEntries[w];
                        if (!changed && we.canHaveMissiles) {
                            we.usesAmmo = we.weapon.usesAmmo();
                            if (we.missileStaticEmpty) {
                                we.missileStaticEmpty = false;
                            }
                        }
                        if (we.emptySpriteMask != 0) {
                            boolean recovered = false;
                            if ((we.emptySpriteMask & 1) != 0 && we.underSprite != null) {
                                we.underMeta.capture(we.underSprite);
                                if (we.underMeta.baseTexId > 0) {
                                    we.emptySpriteMask &= ~1;
                                    recovered = true;
                                }
                            }
                            if ((we.emptySpriteMask & 2) != 0 && we.barrelSprite != null) {
                                we.barrelMeta.capture(we.barrelSprite);
                                if (we.barrelMeta.baseTexId > 0) {
                                    we.emptySpriteMask &= ~2;
                                    recovered = true;
                                }
                            }
                            if ((we.emptySpriteMask & 4) != 0 && !we.hasAnimation && we.mainSprite != null) {
                                we.mainMeta.capture(we.mainSprite);
                                if (we.mainMeta.baseTexId > 0) {
                                    we.emptySpriteMask &= ~4;
                                    recovered = true;
                                }
                            }
                            if (recovered) {
                                shipEntry.allWeaponsReadyMask = -1;
                            }
                        }
                    }
                }
                if (hulkChanged) {
                    shipEntry.allWeaponsReadyMask = -1;
                }
                if (bounds == null && (changed || shipEntry.coverSlots == null
                        || shipEntry.coverSlotsWeaponCount != weapons.size())) {
                    EmptySlotCache slotCache = ssoGlib$state.emptySlotCache;
                    if (slotCache != null) {
                        Vector2f shipLoc = ship.getLocation();
                        shipEntry.coverSlots = slotCache.computeEmptyCoverSlots(
                                ship, weapons, shipLoc.x, shipLoc.y, ship.getFacing());
                        shipEntry.coverSlotsWeaponCount = weapons.size();
                        shipEntry.coverPreparedMask = -1;
                    }
                }
            } else {
                shipEntry.weaponsResyncCountdown--;
            }

            boolean wLoadNorm = !skipNormSurf && loadNormal;
            boolean wLoadSurf = !skipNormSurf && loadSurface;
            int wpnMask = isHulk ? hulkWpnMask : fullMask;
            shipEntry.frameWpnMask = wpnMask;

            int coverCount = 0;
            EmptySlotCache.CoverSlots coverSlots = shipEntry.coverSlots;
            if (bounds == null && coverSlots != null && coverSlots.count > 0) {
                coverCount = coverSlots.count;
                if (shipEntry.coverPreparedMask != wpnMask || !shipEntry.coverAllLoaded) {
                    ssoGlib$prepareCoverSlots(ship, shipEntry, wpnMask, loadMaterial, wLoadNorm, wLoadSurf, autoGenNormals);
                }
            }

            boolean shipNeedsWpnOvd = wpnOvdFallbackAll
                    || shipEntry.wpnOvdFrameSeq == frameSeq
                    || shipEntry.hadWpnOvd;
            if (!shipNeedsWpnOvd && shipEntry.allWeaponsReadyMask == wpnMask) {
                ShipGlibCache.WeaponCacheEntry<TextureEntry>[] animWeapons = shipEntry.animatedWeapons;
                if (animWeapons != null && animWeapons.length > 0) {
                    for (int a = 0, an = animWeapons.length; a < an; a++) {
                        ssoGlib$prepareAnimatedWeaponFrame(
                                animWeapons[a], wpnMask, loadMaterial, wLoadNorm, wLoadSurf, autoGenNormals);
                    }
                }
            } else {
                ssoGlib$prepareAllShipWeapons(
                        shipEntry, shipNeedsWpnOvd ? wpnOvdMap : null, wpnOvdFallbackAll,
                        wpnMask, loadMaterial, wLoadNorm, wLoadSurf, autoGenNormals);
            }

            shipWeights[i] = 1 + (shipEntry.visibleWeapons.length << 1) + coverCount + (bounds != null ? 2 : 0);
        }
    }

    @Unique
    private void ssoGlib$prepareAnimatedWeaponFrame(ShipGlibCache.WeaponCacheEntry<TextureEntry> we,
                                                    int wpnMask,
                                                    boolean loadMaterial,
                                                    boolean wLoadNorm,
                                                    boolean wLoadSurf,
                                                    boolean autoGenNormals) {
        AnimationAPI anim = we.animation;
        if (anim == null) {
            return;
        }
        int animFrame = anim.getFrame();
        ShipGlibCache.SpriteMeta existingFrameMeta = we.frameMainMeta;
        if (animFrame == we.lastAnimFrame && we.mainAllLoaded
                && existingFrameMeta != null && existingFrameMeta.baseTexId > 0) {
            we.frameMainSprite = null;
            return;
        }
        SpriteAPI main = we.weapon.getSprite();
        we.mainSprite = main;
        we.frameMainSprite = main;
        if (main != null) {
            ShipGlibCache.SpriteMeta frameMeta = we.getOrCreateAnimMeta(animFrame);
            boolean outOfRange = animFrame < 0 || animFrame >= ShipGlibCache.MAX_CACHED_ANIM_FRAMES;
            if (outOfRange || frameMeta.baseTexId <= 0) {
                frameMeta.capture(main);
            } else if (frameMeta.sprite != main) {
                if (!frameMeta.matchesGeometry(main)) {
                    frameMeta.capture(main);
                } else {
                    frameMeta.sprite = main;
                }
            }
            we.frameMainMeta = frameMeta;
        } else {
            we.frameMainMeta = null;
        }
        ssoGlib$resolveWeaponTexturesCached(
                we.weapon, we, null, animFrame, wpnMask,
                loadMaterial, wLoadNorm, wLoadSurf, autoGenNormals,
                we.hasUnder, we.hasBarrel, main != null);
    }

    @Unique
    private void ssoGlib$prepareAllShipWeapons(ShipGlibCache.ShipCacheEntry<TextureEntry> shipEntry,
                                               @Nullable Map<WeaponAPI, String> wpnOvdMap,
                                               boolean wpnOvdFallbackAll,
                                               int wpnMask,
                                               boolean loadMaterial,
                                               boolean wLoadNorm,
                                               boolean wLoadSurf,
                                               boolean autoGenNormals) {
        WeaponAPI[] visibleWeapons = shipEntry.visibleWeapons;
        ShipGlibCache.WeaponCacheEntry<TextureEntry>[] weaponEntries = shipEntry.weaponEntries;
        if (weaponEntries == null) {
            return;
        }
        boolean allReady = !wpnOvdFallbackAll;
        boolean anyWpnOvdActive = false;
        boolean anyNewlyInitialized = false;
        for (int w = 0, wn = visibleWeapons.length; w < wn; w++) {
            WeaponAPI weapon = visibleWeapons[w];
            ShipGlibCache.WeaponCacheEntry<TextureEntry> we = weaponEntries[w];
            boolean justInitialized = false;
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
                we.mainSprite = weapon.getSprite();
                we.emptySpriteMask = 0;
                we.spritesInitialized = true;
                justInitialized = true;
                anyNewlyInitialized = true;
            } else {
                if (we.underSprite != null && we.underMeta.baseTexId <= 0 && (we.emptySpriteMask & 1) == 0) {
                    we.underMeta.capture(we.underSprite);
                    if (we.underMeta.baseTexId <= 0) {
                        we.emptySpriteMask |= 1;
                    }
                }
                if (we.barrelSprite != null && we.barrelMeta.baseTexId <= 0 && (we.emptySpriteMask & 2) == 0) {
                    we.barrelMeta.capture(we.barrelSprite);
                    if (we.barrelMeta.baseTexId <= 0) {
                        we.emptySpriteMask |= 2;
                    }
                }
            }

            int animFrame = 0;
            AnimationAPI anim = we.animation;
            if (we.hasAnimation && anim != null) {
                animFrame = anim.getFrame();
                SpriteAPI main = weapon.getSprite();
                we.mainSprite = main;
                we.frameMainSprite = main;
                if (main != null) {
                    ShipGlibCache.SpriteMeta frameMeta = we.getOrCreateAnimMeta(animFrame);
                    boolean outOfRange = animFrame < 0 || animFrame >= ShipGlibCache.MAX_CACHED_ANIM_FRAMES;
                    if (outOfRange || frameMeta.baseTexId <= 0) {
                        frameMeta.capture(main);
                    } else if (frameMeta.sprite != main) {
                        if (!frameMeta.matchesGeometry(main)) {
                            frameMeta.capture(main);
                        } else {
                            frameMeta.sprite = main;
                        }
                    }
                    we.frameMainMeta = frameMeta;
                } else {
                    we.frameMainMeta = null;
                }
            } else {
                we.frameMainSprite = we.mainSprite;
                if (we.mainSprite != null && we.mainMeta.baseTexId <= 0 && (we.emptySpriteMask & 4) == 0) {
                    we.mainMeta.capture(we.mainSprite);
                    if (!justInitialized && we.mainMeta.baseTexId <= 0) {
                        we.emptySpriteMask |= 4;
                    }
                }
                we.frameMainMeta = we.mainMeta;
            }

            boolean hasMainNow = we.frameMainSprite != null;
            ssoGlib$resolveWeaponTexturesCached(
                    weapon, we, wpnOvdMap, animFrame, wpnMask,
                    loadMaterial, wLoadNorm, wLoadSurf, autoGenNormals,
                    we.hasUnder, we.hasBarrel, hasMainNow);
            if (we.lastWpnOvd != null) {
                anyWpnOvdActive = true;
            }

            if (we.canHaveMissiles) {
                if (we.missileNeedsMainPrepare || we.missilePreparedMask != wpnMask
                        || (!we.missileUniformReady && !we.missileCheckedEmpty)) {
                    ssoGlib$prepareWeaponMissiles(
                            weapon, we, wpnMask, loadMaterial, wLoadNorm, wLoadSurf, autoGenNormals);
                }
                if (!we.missileUniformReady && !we.missileCheckedEmpty) {
                    allReady = false;
                }
            } else {
                we.frameMissileData = null;
            }

            if (allReady) {
                if (!we.staticAllLoaded || (!we.hasAnimation && !we.mainAllLoaded)) {
                    allReady = false;
                } else if ((we.underSprite != null && we.underMeta.baseTexId <= 0 && (we.emptySpriteMask & 1) == 0)
                        || (we.barrelSprite != null && we.barrelMeta.baseTexId <= 0 && (we.emptySpriteMask & 2) == 0)
                        || (!we.hasAnimation && we.mainSprite != null && we.mainMeta.baseTexId <= 0 && (we.emptySpriteMask & 4) == 0)) {
                    allReady = false;
                }
            }
        }
        if (anyNewlyInitialized || shipEntry.animatedWeapons == null) {
            shipEntry.rebuildAnimatedWeaponsList();
        }
        shipEntry.hadWpnOvd = anyWpnOvdActive;
        shipEntry.allWeaponsReadyMask = (!anyWpnOvdActive && allReady) ? wpnMask : -1;
    }

    @Unique
    private void ssoGlib$prepareCoverSlots(ShipAPI ship,
                                           ShipGlibCache.ShipCacheEntry<TextureEntry> shipEntry,
                                           int coverMask,
                                           boolean loadMaterial,
                                           boolean loadNormal,
                                           boolean loadSurface,
                                           boolean autoGenNormals) {
        EmptySlotCache.CoverSlots coverSlots = shipEntry.coverSlots;
        if (coverSlots == null) {
            return;
        }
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
            if (hullStyleId == null) {
                shipEntry.coverTypeTexEntries[coverIdx] = null;
                continue;
            }
            ShipGlibCache.ChannelTexEntry<TextureEntry> tex = ssoGlib$resolveCoverTextures(
                    hullStyleId, coverIdx, coverMask, ship, loadMaterial, loadNormal, loadSurface, autoGenNormals);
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
    private @Nullable List<MissileRenderDataAPI> ssoGlib$prepareWeaponMissiles(WeaponAPI weapon,
                                                                               ShipGlibCache.WeaponCacheEntry<TextureEntry> we,
                                                                               int wpnMask,
                                                                               boolean loadMaterial,
                                                                               boolean loadNormal,
                                                                               boolean loadSurface,
                                                                               boolean autoGenNormals) {
        we.missileNeedsMainPrepare = false;
        boolean usesAmmo = weapon.usesAmmo();
        we.usesAmmo = usesAmmo;
        if (usesAmmo && weapon.getAmmo() <= 0) {
            we.frameMissileData = null;
            we.missileCheckedEmpty = !we.missileUniformReady;
            we.missileStaticEmpty = false;
            if (!we.missileUniformReady) {
                we.missilePreparedMask = wpnMask;
            }
            return null;
        }
        List<MissileRenderDataAPI> mslList = weapon.getMissileRenderData();
        if (mslList == null || mslList.isEmpty()) {
            we.frameMissileData = null;
            we.missileCheckedEmpty = !we.missileUniformReady;
            we.missileStaticEmpty = !we.missileUniformReady
                    && !weapon.isFiring()
                    && weapon.getCooldownRemaining() <= 0f
                    && (!usesAmmo || weapon.getAmmo() >= weapon.getMaxAmmo());
            if (!we.missileUniformReady) {
                we.missilePreparedMask = wpnMask;
            }
            return null;
        }
        we.missileStaticEmpty = false;
        we.missileCheckedEmpty = false;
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
                        firstSpecId, wpnMask, weapon, loadMaterial, loadNormal, loadSurface, autoGenNormals);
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
            boolean ready = we.cachedMissileMeta.baseTexId > 0
                    && we.cachedMissileTex != null
                    && we.cachedMissileTex.mask == wpnMask
                    && we.cachedMissileTex.allLoaded;
            we.missileUniformReady = ready;
            we.missilePreparedMask = ready ? wpnMask : -1;
            we.frameMissileData = (!ready && we.cachedMissileMeta.baseTexId > 0) ? mslList : null;
            return we.cachedMissileMeta.baseTexId > 0 ? mslList : null;
        }

        we.missileUniformReady = false;
        we.missilePreparedMask = -1;
        ShipGlibCache.@Nullable ChannelTexEntry<TextureEntry>[] multiTex = we.frameMissileMultiTex;
        ShipGlibCache.@Nullable SpriteMeta[] multiMeta = we.frameMissileMultiMeta;
        if (multiTex == null || multiTex.length < mn || multiMeta == null || multiMeta.length < mn) {
            multiTex = (ShipGlibCache.@Nullable ChannelTexEntry<TextureEntry>[]) new ShipGlibCache.ChannelTexEntry<?>[mn];
            multiMeta = new ShipGlibCache.SpriteMeta[mn];
            for (int m = 0; m < mn; m++) {
                multiMeta[m] = new ShipGlibCache.SpriteMeta();
            }
            we.frameMissileMultiTex = multiTex;
            we.frameMissileMultiMeta = multiMeta;
        }
        for (int m = 0; m < mn; m++) {
            ShipGlibCache.SpriteMeta meta = multiMeta[m];
            if (meta == null) {
                meta = new ShipGlibCache.SpriteMeta();
                multiMeta[m] = meta;
            }
            MissileRenderDataAPI msl = mslList.get(m);
            String specId = msl.getMissileSpecId();
            if (specId == null) {
                multiTex[m] = null;
                meta.clear();
                continue;
            }
            SpriteAPI origMsl = msl.getSprite();
            if (origMsl == null) {
                multiTex[m] = null;
                meta.clear();
                continue;
            }
            multiTex[m] = ssoGlib$resolveMissileTextures(
                    specId, wpnMask, weapon, loadMaterial, loadNormal, loadSurface, autoGenNormals);
            meta.capture(origMsl);
        }
        we.frameMissileData = mslList;
        return mslList;
    }

    @Unique
    private static boolean ssoGlib$packShipDirectWorker(MrtFrameData frame,
                                                        ShipAPI ship,
                                                        ShipGlibCache.ShipCacheEntry<TextureEntry> shipEntry,
                                                        BarrelCaptureSprite barrelCapture,
                                                        Vector2f scratchPos,
                                                        float defaultMatBrightness,
                                                        float normalFlatness,
                                                        @Nullable PolygonTriangulator triangulator) {
        boolean isHulk = shipEntry.frameIsHulk;
        frame.setWriteNormSurf(!shipEntry.frameSkipNormSurf);

        float shipFacing = ship.getFacing();
        float shipAlpha = ship.getCombinedAlphaMult();
        Vector2f shipLoc = ship.getLocation();

        if (shipEntry.frameRenderSprite) {
            ShipGlibCache.SpriteMeta shipMeta = shipEntry.shipSpriteMeta;
            SpriteAPI origShip = shipEntry.frameShipSprite != null ? shipEntry.frameShipSprite : ship.getSpriteAPI();
            if (origShip != null) {
                if (shipEntry.frameShipSprite == null
                        && (shipMeta.baseTexId > 0
                                ? !shipMeta.matchesInstanceAndGeometry(origShip)
                                : shipMeta.sprite != origShip)) {
                    shipEntry.shipSpriteRecheck = true;
                    shipEntry.dynamicShipSprite = true;
                    shipEntry.shipSpriteEmptyConfirmed = false;
                    return false;
                }
                if (shipMeta.baseTexId > 0) {
                    int surfTexId = isHulk ? 0 : shipEntry.shipSurfTexId;
                    float alphaMult = Math.min(shipAlpha, origShip.getAlphaMult());
                    BoundsAPI bounds = shipEntry.frameBounds;
                    if (bounds != null) {
                        float[] stencilTris = ShipGlibCache.resolveStencilTriangles(shipEntry, bounds, triangulator);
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
        }

        if (!shipEntry.frameRenderWeapons) {
            return true;
        }

        EmptySlotCache.CoverSlots coverSlots = shipEntry.frameBounds == null ? shipEntry.coverSlots : null;
        int coverCount = coverSlots != null ? coverSlots.count : 0;
        WeaponAPI[] visibleWeapons = shipEntry.visibleWeapons;
        int weaponCount = visibleWeapons.length;
        if (coverCount == 0 && weaponCount == 0) {
            return true;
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

        if (coverSlots != null && coverCount > 0) {
            ssoGlib$packCoverSlots(frame, shipEntry, coverSlots, coverCount,
                    baseX, baseY, shipCos, shipSin, shipFacing, shipAlpha, defaultMatBrightness, normalFlatness);
        }

        int wpnMask = shipEntry.frameWpnMask;
        ShipGlibCache.WeaponCacheEntry<TextureEntry>[] weaponEntries = shipEntry.weaponEntries;
        if (weaponEntries == null) {
            return true;
        }
        for (int w = 0; w < weaponCount; w++) {
            WeaponAPI weapon = visibleWeapons[w];
            ShipGlibCache.WeaponCacheEntry<TextureEntry> we = weaponEntries[w];
            ssoGlib$packWeaponSprites(frame, weapon, we, barrelCapture, scratchPos,
                    baseX, baseY, offsetX, offsetY, shipCos, shipSin, shipAlpha, normalFlatness);

            if (!we.canHaveMissiles) {
                continue;
            }
            if (we.missileUniformReady && we.missilePreparedMask == wpnMask) {
                if (we.usesAmmo && weapon.getAmmo() <= 0) {
                    continue;
                }
                List<MissileRenderDataAPI> mslList = weapon.getMissileRenderData();
                if (mslList == null || mslList.isEmpty()) {
                    continue;
                }
                String expectedSpec = we.cachedMissileSpecId;
                int mn = mslList.size();
                for (int m = 0; m < mn; m++) {
                    String id = mslList.get(m).getMissileSpecId();
                    if (id != expectedSpec && (expectedSpec == null || !expectedSpec.equals(id))) {
                        we.missileUniformReady = false;
                        we.missileNeedsMainPrepare = true;
                        shipEntry.allWeaponsReadyMask = -1;
                        return false;
                    }
                }
                ssoGlib$packUniformWeaponMissiles(frame, mslList, we.cachedMissileMeta, we.cachedMissileTex,
                        offsetX, offsetY, shipAlpha, normalFlatness);
            } else if (we.missileCheckedEmpty) {
                if (!we.missileStaticEmpty && (!we.usesAmmo || weapon.getAmmo() > 0)) {
                    List<MissileRenderDataAPI> mslList = weapon.getMissileRenderData();
                    if (mslList != null && !mslList.isEmpty()) {
                        we.missileCheckedEmpty = false;
                        we.missileNeedsMainPrepare = true;
                        shipEntry.allWeaponsReadyMask = -1;
                        return false;
                    }
                }
            } else if (we.frameMissileData != null) {
                ssoGlib$packMultiWeaponMissiles(frame, we, we.frameMissileData, offsetX, offsetY, shipAlpha, normalFlatness);
            }
        }
        return true;
    }

    @Unique
    private void ssoGlib$packShipDirectMain(MrtFrameData frame,
                                            ShipAPI ship,
                                            ShipGlibCache.ShipCacheEntry<TextureEntry> shipEntry,
                                            BarrelCaptureSprite barrelCapture,
                                            Vector2f scratchPos,
                                            float defaultMatBrightness,
                                            float normalFlatness,
                                            @Nullable PolygonTriangulator triangulator,
                                            boolean loadMaterial,
                                            boolean loadNormal,
                                            boolean loadSurface,
                                            boolean autoGenNormals) {
        boolean isHulk = shipEntry.frameIsHulk;
        frame.setWriteNormSurf(!shipEntry.frameSkipNormSurf);

        float shipFacing = ship.getFacing();
        float shipAlpha = ship.getCombinedAlphaMult();
        Vector2f shipLoc = ship.getLocation();

        if (shipEntry.frameRenderSprite) {
            ShipGlibCache.SpriteMeta shipMeta = shipEntry.shipSpriteMeta;
            SpriteAPI origShip = shipEntry.frameShipSprite != null ? shipEntry.frameShipSprite : ship.getSpriteAPI();
            if (origShip != null) {
                if (shipEntry.frameShipSprite == null
                        && (shipEntry.shipSpriteRecheck
                                || (shipMeta.baseTexId > 0
                                        ? !shipMeta.matchesInstanceAndGeometry(origShip)
                                        : shipMeta.sprite != origShip))) {
                    int shipTexId = origShip.getTextureId();
                    if (shipMeta.baseTexId > 0 && shipTexId > 0 && shipTexId != shipMeta.baseTexId) {
                        shipEntry.dynamicShipSprite = true;
                    }
                    shipMeta.captureWithTexId(origShip, shipTexId);
                    shipEntry.shipSpriteEmptyConfirmed = false;
                    shipEntry.shipSpriteRecheck = false;
                }
                if (shipMeta.baseTexId > 0) {
                    int surfTexId = isHulk ? 0 : shipEntry.shipSurfTexId;
                    float alphaMult = Math.min(shipAlpha, origShip.getAlphaMult());
                    BoundsAPI bounds = shipEntry.frameBounds;
                    if (bounds != null) {
                        float[] stencilTris = ShipGlibCache.resolveStencilTriangles(shipEntry, bounds, triangulator);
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

        if (coverSlots != null && coverCount > 0) {
            ssoGlib$packCoverSlots(frame, shipEntry, coverSlots, coverCount,
                    baseX, baseY, shipCos, shipSin, shipFacing, shipAlpha, defaultMatBrightness, normalFlatness);
        }

        int wpnMask = shipEntry.frameWpnMask;
        boolean wLoadNorm = !shipEntry.frameSkipNormSurf && loadNormal;
        boolean wLoadSurf = !shipEntry.frameSkipNormSurf && loadSurface;
        ShipGlibCache.WeaponCacheEntry<TextureEntry>[] weaponEntries = shipEntry.weaponEntries;
        if (weaponEntries == null) {
            return;
        }
        for (int w = 0; w < weaponCount; w++) {
            WeaponAPI weapon = visibleWeapons[w];
            ShipGlibCache.WeaponCacheEntry<TextureEntry> we = weaponEntries[w];
            ssoGlib$packWeaponSprites(frame, weapon, we, barrelCapture, scratchPos,
                    baseX, baseY, offsetX, offsetY, shipCos, shipSin, shipAlpha, normalFlatness);

            if (!we.canHaveMissiles) {
                continue;
            }
            if (we.missileNeedsMainPrepare) {
                List<MissileRenderDataAPI> prepared = ssoGlib$prepareWeaponMissiles(
                        weapon, we, wpnMask, loadMaterial, wLoadNorm, wLoadSurf, autoGenNormals);
                if (!we.missileUniformReady && !we.missileCheckedEmpty) {
                    shipEntry.allWeaponsReadyMask = -1;
                }
                if (prepared != null) {
                    if (we.missileUniformReady) {
                        ssoGlib$packUniformWeaponMissiles(frame, prepared, we.cachedMissileMeta, we.cachedMissileTex,
                                offsetX, offsetY, shipAlpha, normalFlatness);
                    } else {
                        ssoGlib$packMultiWeaponMissiles(frame, we, prepared, offsetX, offsetY, shipAlpha, normalFlatness);
                    }
                }
            } else if (we.missileUniformReady && we.missilePreparedMask == wpnMask) {
                if (we.usesAmmo && weapon.getAmmo() <= 0) {
                    continue;
                }
                List<MissileRenderDataAPI> mslList = weapon.getMissileRenderData();
                if (mslList == null || mslList.isEmpty()) {
                    continue;
                }
                String expectedSpec = we.cachedMissileSpecId;
                boolean uniform = true;
                for (int m = 0, mn = mslList.size(); m < mn; m++) {
                    String id = mslList.get(m).getMissileSpecId();
                    if (id != expectedSpec && (expectedSpec == null || !expectedSpec.equals(id))) {
                        uniform = false;
                        break;
                    }
                }
                if (uniform) {
                    ssoGlib$packUniformWeaponMissiles(frame, mslList, we.cachedMissileMeta, we.cachedMissileTex,
                            offsetX, offsetY, shipAlpha, normalFlatness);
                } else {
                    List<MissileRenderDataAPI> prepared = ssoGlib$prepareWeaponMissiles(
                            weapon, we, wpnMask, loadMaterial, wLoadNorm, wLoadSurf, autoGenNormals);
                    if (!we.missileUniformReady && !we.missileCheckedEmpty) {
                        shipEntry.allWeaponsReadyMask = -1;
                    }
                    if (prepared != null) {
                        if (we.missileUniformReady) {
                            ssoGlib$packUniformWeaponMissiles(frame, prepared, we.cachedMissileMeta, we.cachedMissileTex,
                                    offsetX, offsetY, shipAlpha, normalFlatness);
                        } else {
                            ssoGlib$packMultiWeaponMissiles(frame, we, prepared, offsetX, offsetY, shipAlpha, normalFlatness);
                        }
                    }
                }
            } else if (we.missileCheckedEmpty) {
                if (!we.missileStaticEmpty && (!we.usesAmmo || weapon.getAmmo() > 0)) {
                    List<MissileRenderDataAPI> mslList = weapon.getMissileRenderData();
                    if (mslList != null && !mslList.isEmpty()) {
                        List<MissileRenderDataAPI> prepared = ssoGlib$prepareWeaponMissiles(
                                weapon, we, wpnMask, loadMaterial, wLoadNorm, wLoadSurf, autoGenNormals);
                        if (!we.missileUniformReady && !we.missileCheckedEmpty) {
                            shipEntry.allWeaponsReadyMask = -1;
                        }
                        if (prepared != null) {
                            if (we.missileUniformReady) {
                                ssoGlib$packUniformWeaponMissiles(frame, prepared, we.cachedMissileMeta, we.cachedMissileTex,
                                        offsetX, offsetY, shipAlpha, normalFlatness);
                            } else {
                                ssoGlib$packMultiWeaponMissiles(frame, we, prepared, offsetX, offsetY, shipAlpha, normalFlatness);
                            }
                        }
                    }
                }
            } else if (we.frameMissileData != null) {
                ssoGlib$packMultiWeaponMissiles(frame, we, we.frameMissileData, offsetX, offsetY, shipAlpha, normalFlatness);
            }
        }
    }

    @Unique
    private static void ssoGlib$packCoverSlots(MrtFrameData frame,
                                               ShipGlibCache.ShipCacheEntry<TextureEntry> shipEntry,
                                               EmptySlotCache.CoverSlots coverSlots,
                                               int coverCount,
                                               float baseX, float baseY,
                                               float shipCos, float shipSin,
                                               float shipFacing, float shipAlpha,
                                               float defaultMatBrightness, float normalFlatness) {
        float[] localX = coverSlots.localX;
        float[] localY = coverSlots.localY;
        float[] slotAngles = coverSlots.slotAngle;
        int[] coverIndices = coverSlots.coverSlotIndex;
        @Nullable SpriteAPI[] coverSprites = shipEntry.coverTypeSprites;
        ShipGlibCache.@Nullable SpriteMeta[] coverMetas = shipEntry.coverTypeMetas;
        ShipGlibCache.@Nullable ChannelTexEntry<TextureEntry>[] coverTexEntries = shipEntry.coverTypeTexEntries;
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

    @Unique
    private static void ssoGlib$packWeaponSprites(MrtFrameData frame,
                                                  WeaponAPI weapon,
                                                  ShipGlibCache.WeaponCacheEntry<TextureEntry> we,
                                                  BarrelCaptureSprite barrelCapture,
                                                  Vector2f scratchPos,
                                                  float baseX, float baseY,
                                                  float offsetX, float offsetY,
                                                  float shipCos, float shipSin,
                                                  float shipAlpha, float normalFlatness) {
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

        SpriteAPI underSprite = we.underSprite;
        if (we.hasUnder && underSprite != null && we.underMeta.baseTexId > 0) {
            ssoGlib$recordSpriteDirectCached(frame, underSprite, we.underMeta,
                    we.underMatTexId, we.underNormTexId, we.underSurfTexId, we.underNormMagnitude,
                    we.underMeta.blendSrc, we.underMeta.blendDst,
                    wx, wy, underSprite.getAngle(), Math.min(shipAlpha, underSprite.getAlphaMult()),
                    1.0f, false, true, normalFlatness);
        }

        SpriteAPI barrelSprite = we.barrelSprite;
        boolean hasBarrel = we.hasBarrel && barrelSprite != null && we.barrelMeta.baseTexId > 0;
        boolean barrelBelow = hasBarrel && we.renderBarrelBelow;
        if (barrelBelow && barrelSprite != null) {
            ssoGlib$captureWeaponBarrelCached(frame, barrelCapture, scratchPos, weapon, barrelSprite, we.barrelMeta,
                    we.barrelMatTexId, we.barrelNormTexId, we.barrelSurfTexId, we.barrelNormMagnitude,
                    wx, wy, Math.min(shipAlpha, barrelSprite.getAlphaMult()), normalFlatness);
        }

        ShipGlibCache.SpriteMeta mainMeta = we.frameMainMeta;
        if (mainMeta != null && mainMeta.baseTexId > 0) {
            SpriteAPI mainSprite = we.frameMainSprite != null
                    ? we.frameMainSprite
                    : (we.hasAnimation ? weapon.getSprite() : we.mainSprite);
            if (mainSprite != null) {
                ssoGlib$recordSpriteDirectCached(frame, mainSprite, mainMeta,
                        we.mainMatTexId, we.mainNormTexId, we.mainSurfTexId, we.mainNormMagnitude,
                        mainMeta.blendSrc, mainMeta.blendDst,
                        wx, wy, mainSprite.getAngle(), Math.min(shipAlpha, mainSprite.getAlphaMult()),
                        1.0f, false, true, normalFlatness);
            }
        }

        if (hasBarrel && !barrelBelow && barrelSprite != null) {
            ssoGlib$captureWeaponBarrelCached(frame, barrelCapture, scratchPos, weapon, barrelSprite, we.barrelMeta,
                    we.barrelMatTexId, we.barrelNormTexId, we.barrelSurfTexId, we.barrelNormMagnitude,
                    wx, wy, Math.min(shipAlpha, barrelSprite.getAlphaMult()), normalFlatness);
        }
    }

    @Unique
    private static void ssoGlib$packUniformWeaponMissiles(MrtFrameData frame,
                                                          List<MissileRenderDataAPI> missileRenderData,
                                                          ShipGlibCache.@Nullable SpriteMeta mMeta,
                                                          ShipGlibCache.@Nullable ChannelTexEntry<TextureEntry> mTex,
                                                          float offsetX, float offsetY,
                                                          float shipAlpha, float normalFlatness) {
        if (mMeta == null || mMeta.baseTexId <= 0) {
            return;
        }
        int matTexId = mTex != null ? mTex.matTexId : 0;
        int normTexId = mTex != null ? mTex.normTexId : 0;
        int surfTexId = mTex != null ? mTex.surfTexId : 0;
        float normMag = mTex != null ? mTex.normMagnitude : 1.0f;
        int blendSrc = mMeta.blendSrc;
        int blendDst = mMeta.blendDst;
        for (int m = 0, mn = missileRenderData.size(); m < mn; m++) {
            MissileRenderDataAPI msl = missileRenderData.get(m);
            SpriteAPI origMsl = msl.getSprite();
            if (origMsl == null) {
                continue;
            }
            Vector2f mLoc = msl.getMissileCenterLocation();
            float mslAlpha = Math.min(shipAlpha, origMsl.getAlphaMult()) * msl.getBrightness();
            ssoGlib$recordSpriteDirectCached(frame, origMsl, mMeta,
                    matTexId, normTexId, surfTexId, normMag,
                    blendSrc, blendDst,
                    mLoc.x + offsetX, mLoc.y + offsetY, msl.getMissileFacing() - 90f, mslAlpha,
                    1.0f, false, true, normalFlatness);
        }
    }

    @Unique
    private static void ssoGlib$packMultiWeaponMissiles(MrtFrameData frame,
                                                        ShipGlibCache.WeaponCacheEntry<TextureEntry> we,
                                                        List<MissileRenderDataAPI> missileRenderData,
                                                        float offsetX, float offsetY,
                                                        float shipAlpha, float normalFlatness) {
        ShipGlibCache.@Nullable ChannelTexEntry<TextureEntry>[] multiTex = we.frameMissileMultiTex;
        ShipGlibCache.@Nullable SpriteMeta[] multiMeta = we.frameMissileMultiMeta;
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
        int packedMatRgba;
        float normSurfAlpha;
        if (c == null || c.getRGB() == -1) {
            normSurfAlpha = alphaMult;
            if (matTexId > 0 || !darkenMissingMat) {
                packedMatRgba = alphaMult >= 1.0f
                        ? 0xFFFFFFFF
                        : MrtFrameData.packRgbaUnorm8(1.0f, 1.0f, 1.0f, alphaMult);
            } else {
                packedMatRgba = MrtFrameData.packRgbaUnorm8(
                        defaultMatBrightness, defaultMatBrightness, defaultMatBrightness, alphaMult);
            }
        } else {
            int argb = c.getRGB();
            float cr = ((argb >>> 16) & 0xFF) * INV_255;
            float cg = ((argb >>> 8) & 0xFF) * INV_255;
            float cb = (argb & 0xFF) * INV_255;
            float ca = ((argb >>> 24) & 0xFF) * INV_255;
            normSurfAlpha = ca * alphaMult;
            if (matTexId > 0) {
                if (tintPresentMatWithOrigColor) {
                    packedMatRgba = MrtFrameData.packRgbaUnorm8(cr, cg, cb, normSurfAlpha);
                } else {
                    packedMatRgba = MrtFrameData.packRgbaUnorm8(1.0f, 1.0f, 1.0f, alphaMult);
                }
            } else if (darkenMissingMat) {
                packedMatRgba = MrtFrameData.packRgbaUnorm8(
                        cr * defaultMatBrightness, cg * defaultMatBrightness, cb * defaultMatBrightness, normSurfAlpha);
            } else {
                packedMatRgba = MrtFrameData.packRgbaUnorm8(cr, cg, cb, normSurfAlpha);
            }
        }

        float oneMinusFlat = normTexId > 0 ? (1.0f - normalFlatness) * normMagnitude : -1.0f;

        frame.addInstanceWithStencil(
                stencilIndex,
                baseTex, matTexId, normTexId, surfTexId,
                blendSrc, blendDst,
                pivotX, pivotY,
                meta.width, meta.height,
                meta.resolvedCenterX, meta.resolvedCenterY,
                angleDeg,
                meta.texX, meta.texY, meta.texWidth, meta.texHeight,
                packedMatRgba,
                angleDeg, oneMinusFlat, normSurfAlpha
        );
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
        ssoGlib$recordSpriteDirectWithTexIdAndDims(
                frame, stencilIndex, orig, baseTex, orig.getWidth(), orig.getHeight(),
                matTexId, normTexId, surfTexId, normMagnitude,
                blendSrc, blendDst,
                pivotX, pivotY, angleDeg, alphaMult,
                defaultMatBrightness, darkenMissingMat, tintPresentMatWithOrigColor, normalFlatness);
    }

    @Unique
    private static void ssoGlib$recordSpriteDirectWithTexIdAndDims(MrtFrameData frame, int stencilIndex,
                                                                   SpriteAPI orig, int baseTex, float w, float h,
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
        LightShaderState<LightAPI, TextureEntry> state = ssoGlib$state;
        LightBatchPacker packer = state.lightPacker;
        List<LightAPI> lights = state.currentLights;
        DirectLightAndBloomRenderer directLight = state.directLightAndBloom;
        LightFrameData.Pool lightFramePool = state.lightFramePool;
        if (packer == null || lights == null || directLight == null || lightFramePool == null) {
            return;
        }
        packer.reset();

        float sizeScale = GraphicsLibSettings.sizeScale();
        float intensityScale = GraphicsLibSettings.intensityScale();
        float lightDepth = GraphicsLibSettings.lightDepth();
        int maxLineLights = GraphicsLibSettings.maximumLineLights();
        int maxLights = Math.min(GraphicsLibSettings.maximumLights(), LightBatchPacker.MAX_LIGHTS);
        float scaleFactor = GlibRuntimeBridge.displayPixelScaleFactor();
        float safePixelScale = (Float.isFinite(scaleFactor) && scaleFactor > 1.0f) ? scaleFactor : 1.0f;
        float screenScaleMult = Global.getSettings().getScreenScaleMult();
        float scaleToUvX = (screenScaleMult * safePixelScale) / ShaderLib.getInternalWidth();
        float scaleToUvY = (screenScaleMult * safePixelScale) / ShaderLib.getInternalHeight();
        float unitsToUvScale = safePixelScale / (ShaderLib.getInternalHeight() * viewport.getViewMult());
        int lineCount = 0;

        Vector2f scratchUv = state.scratchUv;
        Vector2f scratchUv2 = state.scratchUv2;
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
                ssoGlib$worldToUv(loc, viewport, scaleToUvX, scaleToUvY, scratchUv);
                ssoGlib$worldToUv(loc2, viewport, scaleToUvX, scaleToUvY, scratchUv2);
                Vector3f col = light.getColor();
                packer.addLine(
                        scratchUv.x, scratchUv.y,
                        scratchUv2.x, scratchUv2.y,
                        sizeWorld * unitsToUvScale,
                        col.x, col.y, col.z,
                        intensity,
                        heightWorld * unitsToUvScale);
                lineCount++;
            } else if (type == 2) {
                if (!ShaderLib.isOnScreen(loc, sizeWorld)) {
                    continue;
                }
                ssoGlib$worldToUv(loc, viewport, scaleToUvX, scaleToUvY, scratchUv);
                Vector3f col = light.getColor();
                packer.addCone(
                        scratchUv.x, scratchUv.y,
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
                ssoGlib$worldToUv(loc, viewport, scaleToUvX, scaleToUvY, scratchUv);
                Vector3f col = light.getColor();
                packer.addPoint(
                        scratchUv.x, scratchUv.y,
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
        LightFrameData lightFrame = lightFramePool.acquire();
        lightFrame.packLightsFrom(packer);
        lightFrame.configureScreenAndTextures(
                screenTex, fgTex, normalTex, auxTex,
                firstScreenCopy, rttW, rttH,
                visibleU, visibleV, physW, physH,
                GraphicsLibSettings.extraScreenClear());
        lightFrame.configureBloom(
                bloomEnabled, bloomViewportW, bloomViewportH,
                hdrBufferId, hdrBuffer2Id, hdrBuffer3Id,
                hdrTex, hdrTex2, hdrTex3);
        GlibRuntimeBridge.renderThreadExecutor().submit(() -> directLight.renderFrameAndRecycle(lightFrame));
    }

    @Unique
    private static void ssoGlib$worldToUv(Vector2f worldPos, ViewportAPI viewport,
                                          float scaleToUvX, float scaleToUvY, Vector2f outUv) {
        outUv.x = viewport.convertWorldXtoScreenX(worldPos.x) * scaleToUvX;
        outUv.y = viewport.convertWorldYtoScreenY(worldPos.y) * scaleToUvY;
    }

    @Unique
    private static int ssoGlib$channelMask(boolean loadMat, boolean loadNorm, boolean loadSurf, boolean autoGenNormals) {
        return (loadMat ? 1 : 0) | (loadNorm ? 2 : 0) | (loadSurf ? 4 : 0) | (autoGenNormals ? 8 : 0);
    }

    @Unique
    private static int ssoGlib$extractTexId(@Nullable TextureEntry entry) {
        return (entry != null && entry.sprite != null) ? entry.sprite.getTextureId() : 0;
    }

    @Unique
    private static float ssoGlib$extractNormMagnitude(@Nullable TextureEntry entry, int normTexId) {
        return (normTexId > 0 && entry != null) ? entry.magnitude : 1.0f;
    }

    @Unique
    private static boolean ssoGlib$entryReady(@Nullable TextureEntry entry, int texId, boolean autoGenNormals) {
        if (entry == null || !entry.validToLoad) {
            return true;
        }
        if (entry.autoGen && !autoGenNormals) {
            return true;
        }
        if (entry.spriteName == null || entry.spriteName.isEmpty()) {
            return true;
        }
        return entry.loaded && entry.sprite != null && texId > 0;
    }

    @Unique
    private static void ssoGlib$fillChannelEntry(ShipGlibCache.ChannelTexEntry<TextureEntry> dst, int mask,
                                                 @Nullable TextureEntry mat, @Nullable TextureEntry norm, @Nullable TextureEntry surf,
                                                 boolean autoGenNormals) {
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
        dst.allLoaded = ssoGlib$entryReady(mat, matTexId, autoGenNormals)
                && ssoGlib$entryReady(norm, normTexId, autoGenNormals)
                && ssoGlib$entryReady(surf, surfTexId, autoGenNormals);
    }

    @Unique
    private ShipGlibCache.ChannelTexEntry<TextureEntry> ssoGlib$resolveAsteroidTextures(
            CombatAsteroidAPI asteroid, int key, int mask,
            boolean loadMat, boolean loadNorm, boolean loadSurf,
            boolean autoGenNormals) {
        ShipGlibCache.ChannelTexEntry<TextureEntry> cached = ssoGlib$state.asteroidTexCache.get(key);
        if (cached != null && cached.mask == mask && cached.allLoaded) {
            return cached;
        }
        String asteroidType = ShaderModPlugin.ASTEROID_MAP.getOrDefault(key, "nil");
        TextureEntry mat = loadMat ? TextureData.getTextureData(asteroidType, TextureDataType.MATERIAL_MAP, ObjectType.ASTEROID, 0) : null;
        TextureEntry norm = loadNorm
                ? TextureData.getTextureDataWithAutoGen(asteroidType, TextureDataType.NORMAL_MAP, ObjectType.ASTEROID, 0, asteroid, false)
                : null;
        TextureEntry surf = loadSurf ? TextureData.getTextureData(asteroidType, TextureDataType.SURFACE_MAP, ObjectType.ASTEROID, 0) : null;
        if (cached == null) {
            cached = new ShipGlibCache.ChannelTexEntry<>();
            ssoGlib$state.asteroidTexCache.put(key, cached);
        }
        ssoGlib$fillChannelEntry(cached, mask, mat, norm, surf, autoGenNormals);
        return cached;
    }

    @Unique
    private void ssoGlib$resolveShipTexturesCached(ShipAPI ship,
                                                   ShipGlibCache.ShipCacheEntry<TextureEntry> entry,
                                                   @Nullable String currentOvd,
                                                   int mask,
                                                   boolean loadMat, boolean loadNorm, boolean loadSurf,
                                                   boolean autoGenNormals) {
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
        entry.shipAllLoaded = ssoGlib$entryReady(mat, matTexId, autoGenNormals)
                && ssoGlib$entryReady(norm, normTexId, autoGenNormals)
                && ssoGlib$entryReady(surf, surfTexId, autoGenNormals);
    }

    @Unique
    @SuppressWarnings("unchecked")
    private ShipGlibCache.ChannelTexEntry<TextureEntry> ssoGlib$resolveCoverTextures(
            String hullStyleId, int coverSlotIndex, int mask, ShipAPI ship,
            boolean loadMat, boolean loadNorm, boolean loadSurf,
            boolean autoGenNormals) {
        ShipGlibCache.@Nullable ChannelTexEntry<TextureEntry>[] bucket = ssoGlib$state.coverTexCache.get(hullStyleId);
        ShipGlibCache.ChannelTexEntry<TextureEntry> cached = bucket != null ? bucket[coverSlotIndex] : null;
        if (cached != null && cached.mask == mask && cached.allLoaded) {
            return cached;
        }
        ObjectType coverType = ssoGlib$coverObjectTypeByIndex(coverSlotIndex);
        TextureEntry mat = loadMat ? TextureData.getTextureData(hullStyleId, TextureDataType.MATERIAL_MAP, coverType, 0) : null;
        TextureEntry norm = loadNorm
                ? TextureData.getTextureDataWithAutoGen(hullStyleId, TextureDataType.NORMAL_MAP, coverType, 0, ship, false)
                : null;
        TextureEntry surf = loadSurf ? TextureData.getTextureData(hullStyleId, TextureDataType.SURFACE_MAP, coverType, 0) : null;
        if (bucket == null) {
            bucket = (ShipGlibCache.@Nullable ChannelTexEntry<TextureEntry>[]) new ShipGlibCache.ChannelTexEntry<?>[6];
            ssoGlib$state.coverTexCache.put(hullStyleId, bucket);
        }
        if (cached == null) {
            cached = new ShipGlibCache.ChannelTexEntry<>();
            bucket[coverSlotIndex] = cached;
        }
        ssoGlib$fillChannelEntry(cached, mask, mat, norm, surf, autoGenNormals);
        return cached;
    }

    @Unique
    private void ssoGlib$resolveWeaponTexturesCached(WeaponAPI weapon,
                                                     ShipGlibCache.WeaponCacheEntry<TextureEntry> we,
                                                     @Nullable Map<WeaponAPI, String> ovdMap,
                                                     int frame, int mask,
                                                     boolean loadMat, boolean loadNorm, boolean loadSurf,
                                                     boolean autoGenNormals,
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
                    boolean loaded = ssoGlib$entryReady(mat, matTexId, autoGenNormals)
                            && ssoGlib$entryReady(norm, normTexId, autoGenNormals)
                            && ssoGlib$entryReady(surf, surfTexId, autoGenNormals);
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
                we.mainAllLoaded = ssoGlib$entryReady(we.mainMat, we.mainMatTexId, autoGenNormals)
                        && ssoGlib$entryReady(we.mainNorm, we.mainNormTexId, autoGenNormals)
                        && ssoGlib$entryReady(we.mainSurf, we.mainSurfTexId, autoGenNormals);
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
        we.staticAllLoaded = ssoGlib$entryReady(we.underMat, we.underMatTexId, autoGenNormals)
                && ssoGlib$entryReady(we.underNorm, we.underNormTexId, autoGenNormals)
                && ssoGlib$entryReady(we.underSurf, we.underSurfTexId, autoGenNormals)
                && ssoGlib$entryReady(we.barrelMat, we.barrelMatTexId, autoGenNormals)
                && ssoGlib$entryReady(we.barrelNorm, we.barrelNormTexId, autoGenNormals)
                && ssoGlib$entryReady(we.barrelSurf, we.barrelSurfTexId, autoGenNormals);
        we.mainAllLoaded = ssoGlib$entryReady(we.mainMat, we.mainMatTexId, autoGenNormals)
                && ssoGlib$entryReady(we.mainNorm, we.mainNormTexId, autoGenNormals)
                && ssoGlib$entryReady(we.mainSurf, we.mainSurfTexId, autoGenNormals);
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
            String specId, int mask, Object object,
            boolean loadMat, boolean loadNorm, boolean loadSurf,
            boolean autoGenNormals) {
        ShipGlibCache.ChannelTexEntry<TextureEntry> cached = ssoGlib$state.missileTexCache.get(specId);
        if (cached != null && cached.mask == mask && cached.allLoaded) {
            return cached;
        }
        TextureEntry mat = loadMat ? TextureData.getTextureData(specId, TextureDataType.MATERIAL_MAP, ObjectType.MISSILE, 0) : null;
        TextureEntry norm = loadNorm
                ? TextureData.getTextureDataWithAutoGen(specId, TextureDataType.NORMAL_MAP, ObjectType.MISSILE, 0, object, false)
                : null;
        TextureEntry surf = loadSurf ? TextureData.getTextureData(specId, TextureDataType.SURFACE_MAP, ObjectType.MISSILE, 0) : null;
        if (cached == null) {
            cached = new ShipGlibCache.ChannelTexEntry<>();
            ssoGlib$state.missileTexCache.put(specId, cached);
        }
        ssoGlib$fillChannelEntry(cached, mask, mat, norm, surf, autoGenNormals);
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
