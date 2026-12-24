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
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import github.kasuminova.ssoglib.pipeline.BarrelCaptureSprite;
import github.kasuminova.ssoglib.pipeline.EmptySlotCache;
import github.kasuminova.ssoglib.pipeline.LightBatchPacker;
import github.kasuminova.ssoglib.pipeline.LightFrameData;
import github.kasuminova.ssoglib.pipeline.MrtFrameData;
import github.kasuminova.ssoglib.pipeline.ShipGlibCache;
import github.kasuminova.ssoglib.pipeline.ShipSortBuffer;
import github.kasuminova.ssoglib.render.BloomQuadPipeline;
import github.kasuminova.ssoglib.render.GlibRuntimeBridge;
import github.kasuminova.ssoglib.render.LightUboProgram;
import github.kasuminova.ssoglib.render.MrtFramebuffer;
import github.kasuminova.ssoglib.render.MrtQuadBatch;
import github.kasuminova.ssoglib.render.direct.DirectLightAndBloomRenderer;
import github.kasuminova.ssoglib.render.direct.DirectMrtRenderer;
import github.kasuminova.ssoptimizer.api.render.RenderThreadExecutor;
import org.apache.log4j.Level;
import org.dark.graphics.util.Tessellate;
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
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GLContext;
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
import java.nio.ByteBuffer;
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
    private int programBloom1;

    @Shadow
    private int programBloom2;

    @Shadow
    private int programBloom3;

    @Shadow
    private int[] indexAux;

    @Shadow
    private boolean validatedBloom1;

    @Shadow
    private boolean validatedBloom2;

    @Shadow
    private boolean validatedBloom3;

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
    private MrtFramebuffer ssoGlib$mrtFbo;

    @Unique
    private MrtQuadBatch ssoGlib$mrtBatch;

    @Unique
    private LightUboProgram ssoGlib$lightUbo;

    @Unique
    private BloomQuadPipeline ssoGlib$bloomPipeline;

    @Unique
    private LightBatchPacker ssoGlib$lightPacker;

    @Unique
    private ShipSortBuffer ssoGlib$shipSortBuffer;

    @Unique
    private EmptySlotCache ssoGlib$emptySlotCache;

    @Unique
    private ShipGlibCache<TextureEntry> ssoGlib$shipGlibCache;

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
        ssoGlib$shipSortBuffer = new ShipSortBuffer();
        ssoGlib$emptySlotCache = new EmptySlotCache();
        ssoGlib$shipGlibCache = new ShipGlibCache<>();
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
        String mrtMode = "disabled";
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
            } else {
                executor.runAndWait(direct::destroy);
                if (GLContext.getCapabilities().OpenGL30) {
                    GL13.glActiveTexture(GL13.GL_TEXTURE0);
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, normalTex);
                    GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, internalW, internalH,
                            0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);

                    ssoGlib$mrtFbo = new MrtFramebuffer();
                    ssoGlib$mrtBatch = new MrtQuadBatch();
                    if (ssoGlib$mrtFbo.initialize(matTex, normalTex, surfTex, internalW, internalH)
                            && ssoGlib$mrtBatch.initialize()) {
                        mrtMode = "legacy-quad-batch";
                    } else {
                        ssoGlib$mrtFbo.destroy();
                        ssoGlib$mrtBatch.destroy();
                        ssoGlib$mrtFbo = null;
                        ssoGlib$mrtBatch = null;
                    }
                }
            }
        }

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

        String lightBloomMode;
        DirectLightAndBloomRenderer directLight = new DirectLightAndBloomRenderer(ssoGlib$lightFramePool);
        boolean directLightOk = Boolean.TRUE.equals(executor.invokeAndWait(
                () -> directLight.initialize(
                        normalEnabled, squareTrans, initialHdrScale,
                        specMult, specHard, visibleU, visibleV,
                        bloomEnabled, bloomQuality, bloomW, bloomH,
                        bloomScale, bloomIntensity, 16.0f)));
        if (directLightOk) {
            ssoGlib$directLightAndBloom = directLight;
            lightBloomMode = directLight.modeSummary();
        } else {
            executor.runAndWait(directLight::destroy);
            Global.getLogger(LightShader.class).log(Level.WARN,
                    "[SSO-GraphicsLib] 直接原子光照与 Bloom 初始化失败，退回既有 LightUboProgram 与 BloomQuadPipeline 路径");

            boolean uboOk = false;
            if (GLContext.getCapabilities().OpenGL31) {
                ssoGlib$lightUbo = new LightUboProgram();
                if (ssoGlib$lightUbo.initialize(normalEnabled, squareTrans, initialHdrScale,
                        specMult, specHard, visibleU, visibleV)) {
                    uboOk = true;
                } else {
                    ssoGlib$lightUbo.destroy();
                    ssoGlib$lightUbo = null;
                }
            }

            boolean bloomModernOk = false;
            if (uboOk && bloomEnabled && GLContext.getCapabilities().OpenGL30) {
                ssoGlib$bloomPipeline = new BloomQuadPipeline();
                if (ssoGlib$bloomPipeline.initialize(
                        bloomQuality, bloomW, bloomH,
                        visibleU, visibleV, bloomScale, bloomIntensity, 16.0f)) {
                    bloomModernOk = true;
                } else {
                    ssoGlib$bloomPipeline.destroy();
                    ssoGlib$bloomPipeline = null;
                }
            }

            if (!uboOk) {
                lightBloomMode = "disabled";
            } else {
                String slotDesc = ssoGlib$lightUbo.uboBinding() >= 0
                        ? ("uboSlot=" + ssoGlib$lightUbo.uboBinding())
                        : "tex1D";
                lightBloomMode = "legacy-bridge(" + slotDesc + ", modernBloom=" + bloomModernOk + ")";
            }
        }

        Global.getLogger(LightShader.class).log(Level.INFO,
                "[SSO-GraphicsLib] LightShader 加速通道已初始化: MRT管线=" + mrtMode
                        + ", 光照Bloom=" + lightBloomMode
                        + ", bloom=" + bloomEnabled + ", normal=" + normalEnabled);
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
        if (ssoGlib$mrtFbo != null) {
            ssoGlib$mrtFbo.destroy();
            ssoGlib$mrtFbo = null;
        }
        if (ssoGlib$mrtBatch != null) {
            ssoGlib$mrtBatch.destroy();
            ssoGlib$mrtBatch = null;
        }
        if (ssoGlib$lightUbo != null) {
            ssoGlib$lightUbo.destroy();
            ssoGlib$lightUbo = null;
        }
        if (ssoGlib$bloomPipeline != null) {
            ssoGlib$bloomPipeline.destroy();
            ssoGlib$bloomPipeline = null;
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
        boolean canDirectLight = ssoGlib$directLightAndBloom != null && ssoGlib$directLightAndBloom.isReady()
                && (!bloomEnabled || ssoGlib$directLightAndBloom.isBloomReady());
        boolean canUbo = (canDirectLight || (ssoGlib$lightUbo != null && ssoGlib$lightUbo.isReady()))
                && ssoGlib$currentLights != null;
        if (!canUbo) {
            return;
        }
        boolean canDirectMrt = normalEnabled
                && ssoGlib$directMrt != null && ssoGlib$directMrt.isReady()
                && GlibRuntimeBridge.isBridgeReady();
        boolean canLegacyMrt = !canDirectMrt
                && normalEnabled
                && ssoGlib$mrtFbo != null && ssoGlib$mrtFbo.isReady()
                && ssoGlib$mrtBatch != null && ssoGlib$mrtBatch.isReady()
                && GlibRuntimeBridge.isBridgeReady();
        ci.cancel();

        if (ShaderLib.DEBUG_CALLBACK_NO_VANILLA) {
            GL11.glEnable(GL43.GL_DEBUG_OUTPUT);
        }

        if ((canDirectMrt || canLegacyMrt) && !GlibRuntimeBridge.isForegroundRendered()) {
            int objectCount = canDirectMrt
                    ? ssoGlib$renderMrtScene(viewport)
                    : ssoGlib$renderMrtSceneLegacy(viewport);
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

        ssoGlib$renderLightsWithUbo(viewport);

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
                if (asteroid.getCustomData().containsKey(LightShader.DO_NOT_RENDER)) {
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
                ShipGlibCache.ChannelTexEntry<TextureEntry> tex = ssoGlib$resolveAsteroidTextures(
                        asteroid, orig, loadMaterial, loadNormal, loadSurface);
                ssoGlib$recordSpriteDirect(frame, orig,
                        tex.matTexId, tex.normTexId, tex.surfTexId, tex.normMagnitude,
                        orig.getBlendSrc(), orig.getBlendDest(),
                        loc.x, loc.y, orig.getAngle(), orig.getAlphaMult(),
                        defaultMatBrightness, true, false, normalFlatness);
                objectCount++;
            }

            ShipSortBuffer sortBuf = ssoGlib$shipSortBuffer;
            sortBuf.reset();
            List<ShipAPI> allShips = engine.getShips();
            for (int i = 0, n = allShips.size(); i < n; i++) {
                ShipAPI ship = allShips.get(i);
                if (ship.getCustomData().containsKey(LightShader.DO_NOT_RENDER) || ship.isDoNotRender()) {
                    continue;
                }
                if (!ShaderLib.isOnScreen(ship.getLocation(), 1.25f * ship.getCollisionRadius())) {
                    continue;
                }
                sortBuf.add(ship);
            }
            sortBuf.sort();

            Map<ShipAPI, String> shipOvdMap = (Map<ShipAPI, String>) engine.getCustomData().get("SL_shipTexOvd");
            Map<WeaponAPI, String> wpnOvdMap = (Map<WeaponAPI, String>) engine.getCustomData().get("SL_wpnTexOvd");

            for (int i = 0, n = sortBuf.size(); i < n; i++) {
                ShipAPI ship = sortBuf.get(i);
                boolean isHulk = ship.isHulk();
                boolean skipNormSurf = optimizeNormals && isHulk;
                frame.setWriteNormSurf(!skipNormSurf);

                float shipFacing = ship.getFacing();
                float shipAlpha = ship.getCombinedAlphaMult();
                Vector2f shipLoc = ship.getLocation();
                BoundsAPI bounds = ship.getVisualBounds();
                ShipGlibCache.ShipCacheEntry<TextureEntry> shipEntry = shipCache.getOrCreate(ship);

                if (!ship.isDoNotRenderSprite()) {
                    SpriteAPI origShip = ship.getSpriteAPI();
                    if (origShip != null) {
                        ssoGlib$resolveShipTexturesCached(
                                ship, shipEntry, shipOvdMap,
                                loadMaterial, !skipNormSurf && loadNormal, !skipNormSurf && !isHulk && loadSurface);
                        int surfTexId = isHulk ? 0 : shipEntry.shipSurfTexId;
                        float alphaMult = Math.min(shipAlpha, origShip.getAlphaMult());

                        if (bounds != null) {
                            float[] stencilTris = ShipGlibCache.resolveStencilTriangles(
                                    shipEntry, bounds, GlibRuntimeBridge.polygonTriangulator());
                            if (stencilTris.length >= 6) {
                                int stencilIdx = frame.addStencilMask(
                                        stencilTris, shipLoc.x, shipLoc.y, shipFacing * DEG_TO_RAD);
                                ssoGlib$recordSpriteDirectWithStencil(frame, stencilIdx, origShip,
                                        shipEntry.shipMatTexId, shipEntry.shipNormTexId, surfTexId, shipEntry.shipNormMagnitude,
                                        GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                                        shipLoc.x, shipLoc.y, origShip.getAngle(), alphaMult,
                                        defaultMatBrightness, true, true, normalFlatness);
                            }
                        } else {
                            ssoGlib$recordSpriteDirect(frame, origShip,
                                    shipEntry.shipMatTexId, shipEntry.shipNormTexId, surfTexId, shipEntry.shipNormMagnitude,
                                    origShip.getBlendSrc(), origShip.getBlendDest(),
                                    shipLoc.x, shipLoc.y, origShip.getAngle(), alphaMult,
                                    defaultMatBrightness, true, true, normalFlatness);
                        }
                    }
                }

                if (!ship.isDoNotRenderWeapons()) {
                    Vector2f rawOffset = ship.getRenderOffset();
                    float offsetX = 0f;
                    float offsetY = 0f;
                    float shipCos = 0f;
                    float shipSin = 0f;
                    boolean shipTrigReady = false;
                    if (rawOffset != null && (rawOffset.x != 0f || rawOffset.y != 0f)) {
                        float rad = shipFacing * DEG_TO_RAD;
                        shipCos = (float) Math.cos(rad);
                        shipSin = (float) Math.sin(rad);
                        shipTrigReady = true;
                        offsetX = rawOffset.x * shipCos - rawOffset.y * shipSin;
                        offsetY = rawOffset.x * shipSin + rawOffset.y * shipCos;
                    }

                    List<WeaponAPI> weapons = ship.getAllWeapons();
                    shipCache.syncVisibleWeapons(shipEntry, weapons);

                    if (bounds == null) {
                        EmptySlotCache.CoverSlots coverSlots = ssoGlib$emptySlotCache.getEmptyCoverSlots(
                                ship, weapons, shipLoc.x, shipLoc.y, shipFacing);
                        if (coverSlots.count > 0) {
                            if (!shipTrigReady) {
                                float rad = shipFacing * DEG_TO_RAD;
                                shipCos = (float) Math.cos(rad);
                                shipSin = (float) Math.sin(rad);
                                shipTrigReady = true;
                            }
                            String hullStyleId = ship.getHullStyleId();
                            WeaponSlotAPI[] slots = coverSlots.slots;
                            float[] localX = coverSlots.localX;
                            float[] localY = coverSlots.localY;
                            float baseCoverX = shipLoc.x + offsetX;
                            float baseCoverY = shipLoc.y + offsetY;
                            for (int s = 0, sn = coverSlots.count; s < sn; s++) {
                                WeaponSlotAPI slot = slots[s];
                                SpriteAPI origCover = ssoGlib$resolveCoverSprite(ship, slot);
                                if (origCover == null || origCover.getTextureId() == 0) {
                                    continue;
                                }
                                int coverIdx = ssoGlib$resolveCoverSlotIndex(slot);
                                ShipGlibCache.ChannelTexEntry<TextureEntry> tex = ssoGlib$resolveCoverTextures(
                                        hullStyleId, coverIdx, ship,
                                        loadMaterial, !skipNormSurf && loadNormal, !skipNormSurf && loadSurface);
                                float lx = localX[s];
                                float ly = localY[s];
                                float sx = baseCoverX + lx * shipCos - ly * shipSin;
                                float sy = baseCoverY + lx * shipSin + ly * shipCos;
                                float angle = slot.getAngle() + shipFacing - 90f;
                                float alphaMult = Math.min(shipAlpha, origCover.getAlphaMult());
                                ssoGlib$recordSpriteDirect(frame, origCover,
                                        tex.matTexId, tex.normTexId, tex.surfTexId, tex.normMagnitude,
                                        origCover.getBlendSrc(), origCover.getBlendDest(),
                                        sx, sy, angle, alphaMult,
                                        defaultMatBrightness, true, false, normalFlatness);
                            }
                        }
                    }

                    WeaponAPI[] visibleWeapons = shipEntry.visibleWeapons;
                    ShipGlibCache.WeaponCacheEntry<TextureEntry>[] weaponEntries = shipEntry.weaponEntries;
                    boolean wLoadNorm = !skipNormSurf && loadNormal;
                    boolean wLoadSurf = !skipNormSurf && loadSurface;
                    int wpnMask = ssoGlib$channelMask(loadMaterial, wLoadNorm, wLoadSurf);

                    for (int w = 0, wn = visibleWeapons.length; w < wn; w++) {
                        WeaponAPI weapon = visibleWeapons[w];
                        ShipGlibCache.WeaponCacheEntry<TextureEntry> we = weaponEntries[w];
                        Vector2f wLoc = weapon.getLocation();
                        float wx = wLoc.x + offsetX;
                        float wy = wLoc.y + offsetY;
                        if (we.isDecoBeam) {
                            Vector2f decoOffset = weapon.getRenderOffsetForDecorativeBeamWeaponsOnly();
                            if (decoOffset != null && (decoOffset.x != 0f || decoOffset.y != 0f)) {
                                if (!shipTrigReady) {
                                    float rad = shipFacing * DEG_TO_RAD;
                                    shipCos = (float) Math.cos(rad);
                                    shipSin = (float) Math.sin(rad);
                                    shipTrigReady = true;
                                }
                                wx += decoOffset.x * shipCos - decoOffset.y * shipSin;
                                wy += decoOffset.x * shipSin + decoOffset.y * shipCos;
                            }
                        }

                        SpriteAPI underSprite = weapon.getUnderSpriteAPI();
                        SpriteAPI barrelSprite = weapon.getBarrelSpriteAPI();
                        SpriteAPI mainSprite = weapon.getSprite();
                        int animFrame = weapon.getAnimation() != null ? weapon.getAnimation().getFrame() : 0;

                        ssoGlib$resolveWeaponTexturesCached(
                                weapon, we, wpnOvdMap, animFrame, wpnMask,
                                loadMaterial, wLoadNorm, wLoadSurf,
                                underSprite != null, barrelSprite != null, mainSprite != null);

                        if (underSprite != null) {
                            ssoGlib$recordSpriteDirect(frame, underSprite,
                                    we.underMatTexId, we.underNormTexId, we.underSurfTexId, we.underNormMagnitude,
                                    underSprite.getBlendSrc(), underSprite.getBlendDest(),
                                    wx, wy, underSprite.getAngle(), Math.min(shipAlpha, underSprite.getAlphaMult()),
                                    1.0f, false, true, normalFlatness);
                        }

                        boolean barrelBelow = barrelSprite != null && weapon.isRenderBarrelBelow();
                        if (barrelBelow) {
                            ssoGlib$captureWeaponBarrelDirect(frame, weapon, barrelSprite,
                                    we.barrelMatTexId, we.barrelNormTexId, we.barrelSurfTexId, we.barrelNormMagnitude,
                                    wx, wy, Math.min(shipAlpha, barrelSprite.getAlphaMult()), normalFlatness);
                        }

                        if (mainSprite != null) {
                            ssoGlib$recordSpriteDirect(frame, mainSprite,
                                    we.mainMatTexId, we.mainNormTexId, we.mainSurfTexId, we.mainNormMagnitude,
                                    mainSprite.getBlendSrc(), mainSprite.getBlendDest(),
                                    wx, wy, mainSprite.getAngle(), Math.min(shipAlpha, mainSprite.getAlphaMult()),
                                    1.0f, false, true, normalFlatness);
                        }

                        if (barrelSprite != null && !barrelBelow) {
                            ssoGlib$captureWeaponBarrelDirect(frame, weapon, barrelSprite,
                                    we.barrelMatTexId, we.barrelNormTexId, we.barrelSurfTexId, we.barrelNormMagnitude,
                                    wx, wy, Math.min(shipAlpha, barrelSprite.getAlphaMult()), normalFlatness);
                        }

                        List<MissileRenderDataAPI> missileRenderData = weapon.getMissileRenderData();
                        if (missileRenderData != null && !missileRenderData.isEmpty()
                                && (!weapon.usesAmmo() || weapon.getAmmo() > 0)) {
                            for (int m = 0, mn = missileRenderData.size(); m < mn; m++) {
                                MissileRenderDataAPI msl = missileRenderData.get(m);
                                String mslSpecId = msl.getMissileSpecId();
                                if (mslSpecId == null) {
                                    continue;
                                }
                                SpriteAPI origMsl = msl.getSprite();
                                if (origMsl == null) {
                                    continue;
                                }
                                ShipGlibCache.ChannelTexEntry<TextureEntry> mTex = ssoGlib$resolveMissileTextures(
                                        mslSpecId, weapon, loadMaterial, wLoadNorm, wLoadSurf);
                                Vector2f mLoc = msl.getMissileCenterLocation();
                                float mslAlpha = Math.min(shipAlpha, origMsl.getAlphaMult()) * msl.getBrightness();
                                ssoGlib$recordSpriteDirect(frame, origMsl,
                                        mTex.matTexId, mTex.normTexId, mTex.surfTexId, mTex.normMagnitude,
                                        origMsl.getBlendSrc(), origMsl.getBlendDest(),
                                        mLoc.x + offsetX, mLoc.y + offsetY, msl.getMissileFacing() - 90f, mslAlpha,
                                        1.0f, false, true, normalFlatness);
                            }
                        }
                    }
                }

                objectCount++;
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
            for (int i = 0, n = missiles.size(); i < n; i++) {
                MissileAPI missile = missiles.get(i);
                if (missile.getCustomData().containsKey(LightShader.DO_NOT_RENDER)) {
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
                ShipGlibCache.ChannelTexEntry<TextureEntry> tex = ssoGlib$resolveMissileTextures(
                        specId, missile, loadMaterial, loadNormal, loadSurface);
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
    private void ssoGlib$captureWeaponBarrelDirect(MrtFrameData frame, WeaponAPI weapon, SpriteAPI origBarrel,
                                                   int matTexId, int normTexId, int surfTexId, float normMagnitude,
                                                   float wx, float wy, float alphaMult, float normalFlatness) {
        float oneMinusFlat = normTexId > 0 ? (1.0f - normalFlatness) * normMagnitude : -1.0f;

        BarrelCaptureSprite capture = ssoGlib$barrelCapture;
        capture.beginCapture(frame, origBarrel, matTexId, normTexId, surfTexId, oneMinusFlat);
        try {
            ssoGlib$scratchPos.set(wx, wy);
            weapon.renderBarrel(capture, ssoGlib$scratchPos, alphaMult);
        } finally {
            capture.endCapture();
        }
    }

    @Unique
    private static void ssoGlib$recordSpriteDirect(MrtFrameData frame, SpriteAPI orig,
                                                   int matTexId, int normTexId, int surfTexId, float normMagnitude,
                                                   int blendSrc, int blendDst,
                                                   float pivotX, float pivotY, float angleDeg, float alphaMult,
                                                   float defaultMatBrightness, boolean darkenMissingMat,
                                                   boolean tintPresentMatWithOrigColor, float normalFlatness) {
        ssoGlib$recordSpriteDirectWithStencil(frame, MrtFrameData.NO_STENCIL, orig,
                matTexId, normTexId, surfTexId, normMagnitude,
                blendSrc, blendDst,
                pivotX, pivotY, angleDeg, alphaMult,
                defaultMatBrightness, darkenMissingMat, tintPresentMatWithOrigColor, normalFlatness);
    }

    @Unique
    private static void ssoGlib$recordSpriteDirectWithStencil(MrtFrameData frame, int stencilIndex, SpriteAPI orig,
                                                              int matTexId, int normTexId, int surfTexId, float normMagnitude,
                                                              int blendSrc, int blendDst,
                                                              float pivotX, float pivotY, float angleDeg, float alphaMult,
                                                              float defaultMatBrightness, boolean darkenMissingMat,
                                                              boolean tintPresentMatWithOrigColor, float normalFlatness) {
        int baseTex = orig.getTextureId();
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
    @SuppressWarnings("unchecked")
    private int ssoGlib$renderMrtSceneLegacy(ViewportAPI viewport) {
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

        ShipGlibCache<TextureEntry> shipCache = ssoGlib$shipGlibCache;
        int textureEpoch = GlibRuntimeBridge.textureEpoch();
        shipCache.syncEpoch(textureEpoch);
        ssoGlib$syncAuxTexCachesEpoch(textureEpoch);

        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        ssoGlib$mrtFbo.bindAllAttachments();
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

        GL11.glColorMask(true, true, true, true);
        GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);

        MrtQuadBatch batch = ssoGlib$mrtBatch;
        batch.beginFrame(llx, lly, visibleW, visibleH);

        int objectCount = 0;

        List<CombatEntityAPI> asteroids = engine.getAsteroids();
        for (int i = 0, n = asteroids.size(); i < n; i++) {
            CombatEntityAPI entity = asteroids.get(i);
            if (!(entity instanceof CombatAsteroidAPI asteroid)) {
                continue;
            }
            if (asteroid.getCustomData().containsKey(LightShader.DO_NOT_RENDER)) {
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
            ShipGlibCache.ChannelTexEntry<TextureEntry> tex = ssoGlib$resolveAsteroidTextures(
                    asteroid, orig, loadMaterial, loadNormal, loadSurface);
            ssoGlib$emitSpriteQuad(batch, orig, tex.matEntry, tex.normEntry, tex.surfEntry,
                    loc.x, loc.y, orig.getAngle(), orig.getAlphaMult(),
                    defaultMatBrightness, true, false, normalFlatness);
            objectCount++;
        }

        ShipSortBuffer sortBuf = ssoGlib$shipSortBuffer;
        sortBuf.reset();
        List<ShipAPI> allShips = engine.getShips();
        for (int i = 0, n = allShips.size(); i < n; i++) {
            ShipAPI ship = allShips.get(i);
            if (ship.getCustomData().containsKey(LightShader.DO_NOT_RENDER) || ship.isDoNotRender()) {
                continue;
            }
            if (!ShaderLib.isOnScreen(ship.getLocation(), 1.25f * ship.getCollisionRadius())) {
                continue;
            }
            sortBuf.add(ship);
        }
        sortBuf.sort();

        Map<ShipAPI, String> shipOvdMap = (Map<ShipAPI, String>) engine.getCustomData().get("SL_shipTexOvd");
        Map<WeaponAPI, String> wpnOvdMap = (Map<WeaponAPI, String>) engine.getCustomData().get("SL_wpnTexOvd");

        for (int i = 0, n = sortBuf.size(); i < n; i++) {
            ShipAPI ship = sortBuf.get(i);
            boolean isHulk = ship.isHulk();
            boolean skipNormSurf = optimizeNormals && isHulk;
            batch.setWriteNormSurf(!skipNormSurf);

            float shipFacing = ship.getFacing();
            float shipAlpha = ship.getCombinedAlphaMult();
            Vector2f shipLoc = ship.getLocation();
            BoundsAPI bounds = ship.getVisualBounds();
            ShipGlibCache.ShipCacheEntry<TextureEntry> shipEntry = shipCache.getOrCreate(ship);

            if (!ship.isDoNotRenderSprite()) {
                SpriteAPI origShip = ship.getSpriteAPI();
                if (origShip != null) {
                    ssoGlib$resolveShipTexturesCached(
                            ship, shipEntry, shipOvdMap,
                            loadMaterial, !skipNormSurf && loadNormal, !skipNormSurf && !isHulk && loadSurface);
                    TextureEntry surfEntry = isHulk ? null : shipEntry.shipSurf;
                    float alphaMult = Math.min(shipAlpha, origShip.getAlphaMult());

                    if (bounds != null) {
                        batch.suspendForExternalDraw();
                        GL11.glEnable(GL11.GL_STENCIL_TEST);
                        GL11.glDisable(GL11.GL_DEPTH_TEST);
                        GL11.glDisable(GL11.GL_TEXTURE_2D);
                        GL11.glColorMask(false, false, false, false);
                        GL11.glStencilMask(0xFF);
                        GL11.glClearStencil(0);
                        GL11.glStencilFunc(GL11.GL_ALWAYS, 16, 0xFF);
                        GL11.glStencilOp(GL11.GL_REPLACE, GL11.GL_REPLACE, GL11.GL_REPLACE);
                        GL11.glClear(GL11.GL_STENCIL_BUFFER_BIT);
                        Tessellate.render(bounds, 1f, 1f, 1f, ship);
                        GL11.glStencilMask(0);
                        GL11.glStencilFunc(GL11.GL_EQUAL, 16, 0xFF);
                        GL11.glStencilOp(GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_KEEP);
                        GL30.glColorMaski(0, true, true, true, true);
                        GL30.glColorMaski(1, !skipNormSurf, !skipNormSurf, !skipNormSurf, !skipNormSurf);
                        GL30.glColorMaski(2, !skipNormSurf, !skipNormSurf, !skipNormSurf, !skipNormSurf);
                        GL11.glEnable(GL11.GL_TEXTURE_2D);

                        ssoGlib$emitSpriteQuadWithBlend(batch, origShip, shipEntry.shipMat, shipEntry.shipNorm, surfEntry,
                                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                                shipLoc.x, shipLoc.y, origShip.getAngle(), alphaMult,
                                defaultMatBrightness, true, true, normalFlatness);
                        batch.flush();
                        GL11.glStencilMask(0xFF);
                        GL11.glDisable(GL11.GL_STENCIL_TEST);
                        GL11.glStencilFunc(GL11.GL_ALWAYS, 0, 0xFF);
                    } else {
                        ssoGlib$emitSpriteQuad(batch, origShip, shipEntry.shipMat, shipEntry.shipNorm, surfEntry,
                                shipLoc.x, shipLoc.y, origShip.getAngle(), alphaMult,
                                defaultMatBrightness, true, true, normalFlatness);
                    }
                }
            }

            if (!ship.isDoNotRenderWeapons()) {
                Vector2f rawOffset = ship.getRenderOffset();
                float offsetX = 0f;
                float offsetY = 0f;
                float shipCos = 0f;
                float shipSin = 0f;
                boolean shipTrigReady = false;
                if (rawOffset != null && (rawOffset.x != 0f || rawOffset.y != 0f)) {
                    float rad = shipFacing * DEG_TO_RAD;
                    shipCos = (float) Math.cos(rad);
                    shipSin = (float) Math.sin(rad);
                    shipTrigReady = true;
                    offsetX = rawOffset.x * shipCos - rawOffset.y * shipSin;
                    offsetY = rawOffset.x * shipSin + rawOffset.y * shipCos;
                }

                List<WeaponAPI> weapons = ship.getAllWeapons();
                shipCache.syncVisibleWeapons(shipEntry, weapons);

                if (bounds == null) {
                    EmptySlotCache.CoverSlots coverSlots = ssoGlib$emptySlotCache.getEmptyCoverSlots(
                            ship, weapons, shipLoc.x, shipLoc.y, shipFacing);
                    if (coverSlots.count > 0) {
                        if (!shipTrigReady) {
                            float rad = shipFacing * DEG_TO_RAD;
                            shipCos = (float) Math.cos(rad);
                            shipSin = (float) Math.sin(rad);
                            shipTrigReady = true;
                        }
                        String hullStyleId = ship.getHullStyleId();
                        WeaponSlotAPI[] slots = coverSlots.slots;
                        float[] localX = coverSlots.localX;
                        float[] localY = coverSlots.localY;
                        float baseCoverX = shipLoc.x + offsetX;
                        float baseCoverY = shipLoc.y + offsetY;
                        for (int s = 0, sn = coverSlots.count; s < sn; s++) {
                            WeaponSlotAPI slot = slots[s];
                            SpriteAPI origCover = ssoGlib$resolveCoverSprite(ship, slot);
                            if (origCover == null || origCover.getTextureId() == 0) {
                                continue;
                            }
                            int coverIdx = ssoGlib$resolveCoverSlotIndex(slot);
                            ShipGlibCache.ChannelTexEntry<TextureEntry> tex = ssoGlib$resolveCoverTextures(
                                    hullStyleId, coverIdx, ship,
                                    loadMaterial, !skipNormSurf && loadNormal, !skipNormSurf && loadSurface);
                            float lx = localX[s];
                            float ly = localY[s];
                            float sx = baseCoverX + lx * shipCos - ly * shipSin;
                            float sy = baseCoverY + lx * shipSin + ly * shipCos;
                            float angle = slot.getAngle() + shipFacing - 90f;
                            float alphaMult = Math.min(shipAlpha, origCover.getAlphaMult());
                            ssoGlib$emitSpriteQuad(batch, origCover, tex.matEntry, tex.normEntry, tex.surfEntry,
                                    sx, sy, angle, alphaMult,
                                    defaultMatBrightness, true, false, normalFlatness);
                        }
                    }
                }

                WeaponAPI[] visibleWeapons = shipEntry.visibleWeapons;
                ShipGlibCache.WeaponCacheEntry<TextureEntry>[] weaponEntries = shipEntry.weaponEntries;
                boolean wLoadNorm = !skipNormSurf && loadNormal;
                boolean wLoadSurf = !skipNormSurf && loadSurface;
                int wpnMask = ssoGlib$channelMask(loadMaterial, wLoadNorm, wLoadSurf);

                for (int w = 0, wn = visibleWeapons.length; w < wn; w++) {
                    WeaponAPI weapon = visibleWeapons[w];
                    ShipGlibCache.WeaponCacheEntry<TextureEntry> we = weaponEntries[w];
                    Vector2f wLoc = weapon.getLocation();
                    float wx = wLoc.x + offsetX;
                    float wy = wLoc.y + offsetY;
                    if (we.isDecoBeam) {
                        Vector2f decoOffset = weapon.getRenderOffsetForDecorativeBeamWeaponsOnly();
                        if (decoOffset != null && (decoOffset.x != 0f || decoOffset.y != 0f)) {
                            float rad = shipFacing * DEG_TO_RAD;
                            float cos = (float) Math.cos(rad);
                            float sin = (float) Math.sin(rad);
                            wx += decoOffset.x * cos - decoOffset.y * sin;
                            wy += decoOffset.x * sin + decoOffset.y * cos;
                        }
                    }

                    SpriteAPI underSprite = weapon.getUnderSpriteAPI();
                    SpriteAPI barrelSprite = weapon.getBarrelSpriteAPI();
                    SpriteAPI mainSprite = weapon.getSprite();
                    int frame = weapon.getAnimation() != null ? weapon.getAnimation().getFrame() : 0;

                    ssoGlib$resolveWeaponTexturesCached(
                            weapon, we, wpnOvdMap, frame, wpnMask,
                            loadMaterial, wLoadNorm, wLoadSurf,
                            underSprite != null, barrelSprite != null, mainSprite != null);

                    if (underSprite != null) {
                        ssoGlib$emitSpriteQuad(batch, underSprite,
                                we.underMat, we.underNorm, we.underSurf,
                                wx, wy, underSprite.getAngle(), Math.min(shipAlpha, underSprite.getAlphaMult()),
                                1.0f, false, true, normalFlatness);
                    }

                    boolean barrelBelow = barrelSprite != null && weapon.isRenderBarrelBelow();
                    if (barrelBelow) {
                        ssoGlib$drawWeaponBarrelMrt(batch, weapon, barrelSprite,
                                we.barrelMat, we.barrelNorm, we.barrelSurf,
                                wx, wy, Math.min(shipAlpha, barrelSprite.getAlphaMult()), normalFlatness);
                    }

                    if (mainSprite != null) {
                        ssoGlib$emitSpriteQuad(batch, mainSprite,
                                we.mainMat, we.mainNorm, we.mainSurf,
                                wx, wy, mainSprite.getAngle(), Math.min(shipAlpha, mainSprite.getAlphaMult()),
                                1.0f, false, true, normalFlatness);
                    }

                    if (barrelSprite != null && !barrelBelow) {
                        ssoGlib$drawWeaponBarrelMrt(batch, weapon, barrelSprite,
                                we.barrelMat, we.barrelNorm, we.barrelSurf,
                                wx, wy, Math.min(shipAlpha, barrelSprite.getAlphaMult()), normalFlatness);
                    }

                    List<MissileRenderDataAPI> missileRenderData = weapon.getMissileRenderData();
                    if (missileRenderData != null && !missileRenderData.isEmpty()
                            && (!weapon.usesAmmo() || weapon.getAmmo() > 0)) {
                        for (int m = 0, mn = missileRenderData.size(); m < mn; m++) {
                            MissileRenderDataAPI msl = missileRenderData.get(m);
                            String mslSpecId = msl.getMissileSpecId();
                            if (mslSpecId == null) {
                                continue;
                            }
                            SpriteAPI origMsl = msl.getSprite();
                            if (origMsl == null) {
                                continue;
                            }
                            ShipGlibCache.ChannelTexEntry<TextureEntry> mTex = ssoGlib$resolveMissileTextures(
                                    mslSpecId, weapon, loadMaterial, wLoadNorm, wLoadSurf);
                            Vector2f mLoc = msl.getMissileCenterLocation();
                            float mslAlpha = Math.min(shipAlpha, origMsl.getAlphaMult()) * msl.getBrightness();
                            ssoGlib$emitSpriteQuad(batch, origMsl, mTex.matEntry, mTex.normEntry, mTex.surfEntry,
                                    mLoc.x + offsetX, mLoc.y + offsetY, msl.getMissileFacing() - 90f, mslAlpha,
                                    1.0f, false, true, normalFlatness);
                        }
                    }
                }
            }

            objectCount++;
        }

        batch.setWriteNormSurf(true);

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
                batch.suspendForExternalDraw();
                ssoGlib$renderMapObjectsCompat(mapObjects, viewport, normalFlatness);
                objectCount++;
            }
        }

        List<MissileAPI> missiles = engine.getMissiles();
        for (int i = 0, n = missiles.size(); i < n; i++) {
            MissileAPI missile = missiles.get(i);
            if (missile.getCustomData().containsKey(LightShader.DO_NOT_RENDER)) {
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
            ShipGlibCache.ChannelTexEntry<TextureEntry> tex = ssoGlib$resolveMissileTextures(
                    specId, missile, loadMaterial, loadNormal, loadSurface);
            ssoGlib$emitSpriteQuad(batch, origMsl, tex.matEntry, tex.normEntry, tex.surfEntry,
                    mLoc.x, mLoc.y, origMsl.getAngle(), origMsl.getAlphaMult(),
                    1.0f, false, true, normalFlatness);
            objectCount++;
        }

        batch.endFrame();

        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_TEXTURE);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();

        ssoGlib$mrtFbo.unbind();
        GL11.glPopAttrib();

        return objectCount;
    }

    @Unique
    private void ssoGlib$renderMapObjectsCompat(List<MapObjectAPI> mapObjects, ViewportAPI viewport, float normalFlatness) {
        ssoGlib$mrtFbo.selectSingleAttachment(GL30.GL_COLOR_ATTACHMENT0);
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

        ssoGlib$mrtFbo.selectSingleAttachment(GL30.GL_COLOR_ATTACHMENT1);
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

        ssoGlib$mrtFbo.selectSingleAttachment(GL30.GL_COLOR_ATTACHMENT2);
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

        ssoGlib$mrtFbo.restoreAllAttachments();
    }

    @Unique
    private void ssoGlib$drawWeaponBarrelMrt(MrtQuadBatch batch, WeaponAPI weapon, SpriteAPI origBarrel,
                                             TextureEntry matEntry, TextureEntry normEntry, TextureEntry surfEntry,
                                             float wx, float wy, float alphaMult, float normalFlatness) {
        int matTex = (matEntry != null && matEntry.sprite != null) ? matEntry.sprite.getTextureId() : 0;
        int normTexId = (normEntry != null && normEntry.sprite != null) ? normEntry.sprite.getTextureId() : 0;
        int surfTex = (surfEntry != null && surfEntry.sprite != null) ? surfEntry.sprite.getTextureId() : 0;
        float oneMinusFlat = normTexId > 0 ? (1.0f - normalFlatness) * normEntry.magnitude : -1.0f;
        float flipH = origBarrel.getWidth() < 0f ? -1f : 1f;
        float flipV = origBarrel.getHeight() < 0f ? -1f : 1f;

        batch.beginBarrelRender(matTex, normTexId, surfTex, origBarrel.getAngle(), flipH, flipV, oneMinusFlat);
        ssoGlib$scratchPos.set(wx, wy);
        weapon.renderBarrel(origBarrel, ssoGlib$scratchPos, alphaMult);
    }

    @Unique
    private void ssoGlib$emitSpriteQuad(MrtQuadBatch batch, SpriteAPI orig,
                                        TextureEntry matEntry, TextureEntry normEntry, TextureEntry surfEntry,
                                        float pivotX, float pivotY, float angleDeg, float alphaMult,
                                        float defaultMatBrightness, boolean darkenMissingMat,
                                        boolean tintPresentMatWithOrigColor, float normalFlatness) {
        ssoGlib$emitSpriteQuadWithBlend(batch, orig, matEntry, normEntry, surfEntry,
                orig.getBlendSrc(), orig.getBlendDest(),
                pivotX, pivotY, angleDeg, alphaMult,
                defaultMatBrightness, darkenMissingMat, tintPresentMatWithOrigColor, normalFlatness);
    }

    @Unique
    private void ssoGlib$emitSpriteQuadWithBlend(MrtQuadBatch batch, SpriteAPI orig,
                                                 TextureEntry matEntry, TextureEntry normEntry, TextureEntry surfEntry,
                                                 int blendSrc, int blendDst,
                                                 float pivotX, float pivotY, float angleDeg, float alphaMult,
                                                 float defaultMatBrightness, boolean darkenMissingMat,
                                                 boolean tintPresentMatWithOrigColor, float normalFlatness) {
        int baseTex = orig.getTextureId();
        if (baseTex <= 0) {
            return;
        }
        int matTex = (matEntry != null && matEntry.sprite != null) ? matEntry.sprite.getTextureId() : 0;
        int normTexId = (normEntry != null && normEntry.sprite != null) ? normEntry.sprite.getTextureId() : 0;
        int surfTex = (surfEntry != null && surfEntry.sprite != null) ? surfEntry.sprite.getTextureId() : 0;

        Color c = orig.getColor();
        float cr = c != null ? c.getRed() * INV_255 : 1.0f;
        float cg = c != null ? c.getGreen() * INV_255 : 1.0f;
        float cb = c != null ? c.getBlue() * INV_255 : 1.0f;
        float ca = c != null ? c.getAlpha() * INV_255 : 1.0f;

        float matR;
        float matG;
        float matB;
        float matA;
        if (matTex > 0) {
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

        float oneMinusFlat = normTexId > 0 ? (1.0f - normalFlatness) * normEntry.magnitude : -1.0f;
        float normSurfAlpha = ca * alphaMult;

        batch.drawQuad(
                baseTex, matTex, normTexId, surfTex,
                blendSrc, blendDst,
                pivotX, pivotY,
                orig.getWidth(), orig.getHeight(),
                orig.getCenterX(), orig.getCenterY(),
                angleDeg,
                orig.getTexX(), orig.getTexY(), orig.getTexWidth(), orig.getTexHeight(),
                matR, matG, matB, matA,
                angleDeg, oneMinusFlat, normSurfAlpha
        );
    }

    @Unique
    private void ssoGlib$renderLightsWithUbo(ViewportAPI viewport) {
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
        if (directLight != null && directLight.isReady() && (!bloomEnabled || directLight.isBloomReady())) {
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
            return;
        }

        ShaderLib.copyScreen(screenTex, GL13.GL_TEXTURE0);

        if (bloomEnabled && ssoGlib$bloomPipeline != null && ssoGlib$bloomPipeline.isReady()) {
            int bloomMips = Math.max(1, GraphicsLibSettings.bloomMips());
            float bloomScale = 1.0f / (float) (1 << (bloomMips - 1));
            int bloomViewportW = Math.max(1, Math.round(physW * bloomScale));
            int bloomViewportH = Math.max(1, Math.round(physH * bloomScale));

            GL11.glPushAttrib(GL11.GL_VIEWPORT_BIT | GL11.GL_COLOR_BUFFER_BIT
                    | GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT);
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glDisable(GL11.GL_DEPTH_TEST);

            BloomQuadPipeline.bindFramebuffer(fboApiMode, hdrBufferId);
            GL11.glViewport(0, 0, physW, physH);
            GL11.glColorMask(true, true, true, false);
            GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
            ssoGlib$lightUbo.renderFullscreen(
                    packer, screenTex, fgTex, normalTex, auxTex, visibleU, visibleV, 1.0f / 16.0f);

            ssoGlib$bloomPipeline.renderBloom(
                    hdrBuffer2Id, hdrBuffer3Id,
                    hdrTex, hdrTex2, hdrTex3,
                    physW, physH, bloomViewportW, bloomViewportH,
                    visibleU, visibleV, fboApiMode);

            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glPopAttrib();
            return;
        }

        if (bloomEnabled) {
            boolean legacyOk = ssoGlib$renderLegacyBloomFallback(
                    packer, screenTex, fgTex, auxTex, visibleU, visibleV,
                    displayW, displayH, physW, physH, fboApiMode);
            if (legacyOk) {
                return;
            }
        }

        GL11.glPushAttrib(GL11.GL_VIEWPORT_BIT | GL11.GL_COLOR_BUFFER_BIT
                | GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT);
        BloomQuadPipeline.bindFramebuffer(fboApiMode, 0);
        GL11.glViewport(0, 0, physW, physH);
        GL11.glColorMask(true, true, true, true);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        if (GraphicsLibSettings.extraScreenClear()) {
            GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        }
        ssoGlib$lightUbo.renderFullscreen(packer, screenTex, fgTex, normalTex, auxTex, visibleU, visibleV, 1.0f);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glPopAttrib();
    }

    @Unique
    private boolean ssoGlib$renderLegacyBloomFallback(LightBatchPacker packer,
                                                      int screenTex, int fgTex, int auxTex,
                                                      float visibleU, float visibleV,
                                                      int displayW, int displayH, int physW, int physH,
                                                      int fboApiMode) {
        int bloomMips = Math.max(1, GraphicsLibSettings.bloomMips());
        float bloomScale = 1.0f / (float) (1 << (bloomMips - 1));

        // Pass 1 与后续固定管线 Bloom 分开保存属性，避免现代 VAO/UBO 与旧版 #version 110 混在同一组 glPushAttrib 内。
        GL11.glPushAttrib(GL11.GL_VIEWPORT_BIT | GL11.GL_COLOR_BUFFER_BIT
                | GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT);
        BloomQuadPipeline.bindFramebuffer(fboApiMode, hdrBufferId);
        GL11.glViewport(0, 0, physW, physH);
        GL11.glColorMask(true, true, true, false);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        ssoGlib$lightUbo.renderFullscreen(
                packer, screenTex, fgTex, normalTex, auxTex, visibleU, visibleV, 1.0f / 16.0f);
        BloomQuadPipeline.bindFramebuffer(fboApiMode, 0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glPopAttrib();

        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glViewport(0, 0, physW, physH);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0, displayW, 0, displayH, -1, 1);
        GL11.glMatrixMode(GL11.GL_TEXTURE);
        GL11.glPushMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_BLEND);

        boolean ok = true;
        BloomQuadPipeline.bindFramebuffer(fboApiMode, hdrBuffer2Id);
        GL20.glUseProgram(programBloom1);
        GL11.glColorMask(true, true, true, false);
        GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, hdrTex);
        if (!validatedBloom1) {
            validatedBloom1 = !ShaderLib.VALIDATE_EVERY_FRAME;
            GL20.glValidateProgram(programBloom1);
            if (GL20.glGetProgrami(programBloom1, GL20.GL_VALIDATE_STATUS) == GL11.GL_FALSE) {
                Global.getLogger(ShaderLib.class).log(Level.ERROR, ShaderLib.getProgramLogInfo(programBloom1));
                bloomEnabled = false;
                ok = false;
            }
        }
        if (ok) {
            ShaderLib.drawScreenQuad(bloomScale);

            BloomQuadPipeline.bindFramebuffer(fboApiMode, hdrBuffer3Id);
            GL20.glUseProgram(programBloom2);
            GL11.glColorMask(true, true, true, false);
            GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, hdrTex2);
            if (!validatedBloom2) {
                validatedBloom2 = !ShaderLib.VALIDATE_EVERY_FRAME;
                GL20.glValidateProgram(programBloom2);
                if (GL20.glGetProgrami(programBloom2, GL20.GL_VALIDATE_STATUS) == GL11.GL_FALSE) {
                    Global.getLogger(ShaderLib.class).log(Level.ERROR, ShaderLib.getProgramLogInfo(programBloom2));
                    bloomEnabled = false;
                    ok = false;
                }
            }
        }
        if (ok) {
            ShaderLib.drawScreenQuad(bloomScale);

            BloomQuadPipeline.bindFramebuffer(fboApiMode, 0);
            GL20.glUseProgram(programBloom3);
            GL11.glColorMask(true, true, true, true);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, hdrTex);
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, hdrTex3);
            if (!validatedBloom3) {
                validatedBloom3 = !ShaderLib.VALIDATE_EVERY_FRAME;
                GL20.glValidateProgram(programBloom3);
                if (GL20.glGetProgrami(programBloom3, GL20.GL_VALIDATE_STATUS) == GL11.GL_FALSE) {
                    Global.getLogger(ShaderLib.class).log(Level.ERROR, ShaderLib.getProgramLogInfo(programBloom3));
                    bloomEnabled = false;
                    ok = false;
                }
            }
            if (ok) {
                ShaderLib.drawScreenQuad(1.0f);
            }
        }

        BloomQuadPipeline.bindFramebuffer(fboApiMode, 0);
        GL20.glUseProgram(0);
        GL11.glColorMask(true, true, true, true);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_TEXTURE);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL11.glPopAttrib();
        return ok;
    }

    @Unique
    private static int ssoGlib$fboApiMode() {
        if (ShaderLib.useBufferCore()) {
            return BloomQuadPipeline.FBO_API_CORE;
        }
        if (ShaderLib.useBufferARB()) {
            return BloomQuadPipeline.FBO_API_ARB;
        }
        return BloomQuadPipeline.FBO_API_EXT;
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
            CombatAsteroidAPI asteroid, SpriteAPI orig,
            boolean loadMat, boolean loadNorm, boolean loadSurf) {
        int key = orig.getTextureId();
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
        boolean structureMatch = we.lastWpnMask == mask
                && we.hasUnder == hasUnderNow
                && we.hasBarrel == hasBarrelNow
                && we.hasMain == hasMainNow
                && Objects.equals(we.lastWpnOvd, currentOvd);
        if (structureMatch && we.staticAllLoaded) {
            if (we.lastAnimFrame == frame && we.mainAllLoaded) {
                return;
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
    private static SpriteAPI ssoGlib$resolveCoverSprite(ShipAPI ship, WeaponSlotAPI slot) {
        if (slot.isHardpoint()) {
            return switch (slot.getSlotSize()) {
                case SMALL -> ship.getSmallHardpointCover();
                case MEDIUM -> ship.getMediumHardpointCover();
                default -> ship.getLargeHardpointCover();
            };
        }
        return switch (slot.getSlotSize()) {
            case SMALL -> ship.getSmallTurretCover();
            case MEDIUM -> ship.getMediumTurretCover();
            default -> ship.getLargeTurretCover();
        };
    }

    @Unique
    private static int ssoGlib$resolveCoverSlotIndex(WeaponSlotAPI slot) {
        int base = slot.isHardpoint() ? 0 : 3;
        return switch (slot.getSlotSize()) {
            case SMALL -> base;
            case MEDIUM -> base + 1;
            default -> base + 2;
        };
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
