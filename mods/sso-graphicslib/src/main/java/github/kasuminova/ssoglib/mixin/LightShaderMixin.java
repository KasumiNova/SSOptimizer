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
import github.kasuminova.ssoglib.pipeline.EmptySlotCache;
import github.kasuminova.ssoglib.pipeline.LightBatchPacker;
import github.kasuminova.ssoglib.pipeline.ShipSortBuffer;
import github.kasuminova.ssoglib.render.BloomQuadPipeline;
import github.kasuminova.ssoglib.render.GlibRuntimeBridge;
import github.kasuminova.ssoglib.render.LightUboProgram;
import github.kasuminova.ssoglib.render.MrtFramebuffer;
import github.kasuminova.ssoglib.render.MrtQuadBatch;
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
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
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
    private List<LightAPI> ssoGlib$currentLights;

    @Unique
    private final IdentityHashMap<ShipAPI, Object[]> ssoGlib$shipTexCache = new IdentityHashMap<>(256);

    @Unique
    private final IdentityHashMap<WeaponAPI, Object[]> ssoGlib$weaponTexCache = new IdentityHashMap<>(1024);

    @Unique
    private final HashMap<String, Object[]> ssoGlib$missileTexCache = new HashMap<>(256);

    @Unique
    private final HashMap<Integer, Object[]> ssoGlib$asteroidTexCache = new HashMap<>(64);

    @Unique
    private final HashMap<String, Object[]> ssoGlib$coverTexCache = new HashMap<>(128);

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
        ssoGlib$lightPacker = new LightBatchPacker();

        boolean mrtOk = false;
        if (normalEnabled && normalTex != 0 && GLContext.getCapabilities().OpenGL30 && GlibRuntimeBridge.isBridgeReady()) {
            int internalW = ShaderLib.getInternalWidth();
            int internalH = ShaderLib.getInternalHeight();
            // 升级 normalTex 为标准 FBO 必选格式 GL_RGBA8 并锁定单级 mip，防止旧 RGB8 mipmap 造成纹理不完整。
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, normalTex);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, internalW, internalH,
                    0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);

            ssoGlib$mrtFbo = new MrtFramebuffer();
            ssoGlib$mrtBatch = new MrtQuadBatch();
            int matTex = GlibRuntimeBridge.getForegroundTextureId();
            int surfTex = GlibRuntimeBridge.getAuxiliaryTextureId();
            if (ssoGlib$mrtFbo.initialize(matTex, normalTex, surfTex, internalW, internalH)
                    && ssoGlib$mrtBatch.initialize()) {
                mrtOk = true;
            } else {
                ssoGlib$mrtFbo.destroy();
                ssoGlib$mrtBatch.destroy();
                ssoGlib$mrtFbo = null;
                ssoGlib$mrtBatch = null;
            }
        }

        boolean uboOk = false;
        if (GLContext.getCapabilities().OpenGL31) {
            ssoGlib$lightUbo = new LightUboProgram();
            float hdrScale = bloomEnabled ? (1.0f / 16.0f) : 1.0f;
            float specMult = GraphicsLibSettings.specularIntensity();
            float specHard = GraphicsLibSettings.specularHardness();
            if (ssoGlib$lightUbo.initialize(normalEnabled, ShaderLib.getSquareTransform(), hdrScale,
                    specMult, specHard, ShaderLib.getVisibleU(), ShaderLib.getVisibleV())) {
                uboOk = true;
            } else {
                ssoGlib$lightUbo.destroy();
                ssoGlib$lightUbo = null;
            }
        }

        boolean bloomModernOk = false;
        if (uboOk && bloomEnabled && GLContext.getCapabilities().OpenGL30) {
            int bloomMips = Math.max(1, GraphicsLibSettings.bloomMips());
            int bloomDiv = 1 << (bloomMips - 1);
            float bloomW = Math.max(1, ShaderLib.getInternalWidth() / bloomDiv);
            float bloomH = Math.max(1, ShaderLib.getInternalHeight() / bloomDiv);
            ssoGlib$bloomPipeline = new BloomQuadPipeline();
            if (ssoGlib$bloomPipeline.initialize(
                    GraphicsLibSettings.bloomQuality(),
                    bloomW, bloomH,
                    ShaderLib.getVisibleU(), ShaderLib.getVisibleV(),
                    GraphicsLibSettings.bloomScale(),
                    GraphicsLibSettings.bloomIntensity(),
                    16.0f)) {
                bloomModernOk = true;
            } else {
                ssoGlib$bloomPipeline.destroy();
                ssoGlib$bloomPipeline = null;
            }
        }

        String uboInfo = !uboOk ? "false"
                : (ssoGlib$lightUbo.uboBinding() >= 0
                ? "true(slot=" + ssoGlib$lightUbo.uboBinding() + ")"
                : "true(tex1D)");
        Global.getLogger(LightShader.class).log(Level.INFO,
                "[SSO-GraphicsLib] LightShader 加速通道已初始化: MRT单Pass=" + mrtOk
                        + ", UBO光照=" + uboInfo + ", 现代Bloom=" + bloomModernOk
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
        boolean canUbo = ssoGlib$lightUbo != null && ssoGlib$lightUbo.isReady()
                && ssoGlib$currentLights != null;
        if (!canUbo) {
            return;
        }
        boolean canMrt = normalEnabled
                && ssoGlib$mrtFbo != null && ssoGlib$mrtFbo.isReady()
                && ssoGlib$mrtBatch != null && ssoGlib$mrtBatch.isReady()
                && GlibRuntimeBridge.isBridgeReady();
        ci.cancel();

        if (ShaderLib.DEBUG_CALLBACK_NO_VANILLA) {
            GL11.glEnable(GL43.GL_DEBUG_OUTPUT);
        }

        // 1. 前景 / 法线 / 表面三通道渲染（优先 MRT 单 Pass，已由外部预先渲染前景时回退补绘 Normal+Surface）
        if (canMrt && !GlibRuntimeBridge.isForegroundRendered()) {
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

        // 2. 光源打包与全屏光照 + Bloom 合成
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
        ssoGlib$shipTexCache.clear();
        ssoGlib$weaponTexCache.clear();
        ssoGlib$missileTexCache.clear();
        ssoGlib$asteroidTexCache.clear();
        ssoGlib$coverTexCache.clear();
        ssoGlib$currentLights = null;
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

        // 1. 小行星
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
            TextureEntry[] entries = ssoGlib$resolveAsteroidTextures(asteroid, orig, loadMaterial, loadNormal, loadSurface);
            ssoGlib$emitSpriteQuad(batch, orig, entries[0], entries[1], entries[2],
                    loc.x, loc.y, orig.getAngle(), orig.getAlphaMult(),
                    defaultMatBrightness, true, false, normalFlatness);
            objectCount++;
        }

        // 2. 舰船 / 战机 / 模块（单遍可见性收集 + 预提取键排序）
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

            // 2.1 舰体
            if (!ship.isDoNotRenderSprite()) {
                SpriteAPI origShip = ship.getSpriteAPI();
                if (origShip != null) {
                    TextureEntry[] entries = ssoGlib$resolveShipTextures(
                            ship, shipOvdMap, loadMaterial, !skipNormSurf && loadNormal, !skipNormSurf && !isHulk && loadSurface);
                    TextureEntry surfEntry = isHulk ? null : entries[2];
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

                        ssoGlib$emitSpriteQuadWithBlend(batch, origShip, entries[0], entries[1], surfEntry,
                                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                                shipLoc.x, shipLoc.y, origShip.getAngle(), alphaMult,
                                defaultMatBrightness, true, true, normalFlatness);
                        batch.flush();
                        GL11.glStencilMask(0xFF);
                        GL11.glDisable(GL11.GL_STENCIL_TEST);
                        GL11.glStencilFunc(GL11.GL_ALWAYS, 0, 0xFF);
                    } else {
                        ssoGlib$emitSpriteQuad(batch, origShip, entries[0], entries[1], surfEntry,
                                shipLoc.x, shipLoc.y, origShip.getAngle(), alphaMult,
                                defaultMatBrightness, true, true, normalFlatness);
                    }
                }
            }

            if (!ship.isDoNotRenderWeapons()) {
                Vector2f rawOffset = ship.getRenderOffset();
                float offsetX = 0f;
                float offsetY = 0f;
                if (rawOffset != null && (rawOffset.x != 0f || rawOffset.y != 0f)) {
                    float rad = shipFacing * DEG_TO_RAD;
                    float cos = (float) Math.cos(rad);
                    float sin = (float) Math.sin(rad);
                    offsetX = rawOffset.x * cos - rawOffset.y * sin;
                    offsetY = rawOffset.x * sin + rawOffset.y * cos;
                }

                List<WeaponAPI> weapons = ship.getAllWeapons();

                // 2.2 空武器槽位盖板
                if (bounds == null) {
                    WeaponSlotAPI[] emptySlots = ssoGlib$emptySlotCache.getEmptyCoverSlots(ship, weapons, offsetX, offsetY);
                    if (emptySlots.length > 0) {
                        String hullStyleId = ship.getHullStyleId();
                        for (int s = 0; s < emptySlots.length; s++) {
                            WeaponSlotAPI slot = emptySlots[s];
                            SpriteAPI origCover = ssoGlib$resolveCoverSprite(ship, slot);
                            if (origCover == null || origCover.getTextureId() == 0) {
                                continue;
                            }
                            ObjectType coverType = ssoGlib$resolveCoverObjectType(slot);
                            TextureEntry[] entries = ssoGlib$resolveCoverTextures(
                                    hullStyleId, coverType, ship, loadMaterial, !skipNormSurf && loadNormal, !skipNormSurf && loadSurface);
                            Vector2f slotPos = slot.computePosition(ship);
                            float angle = slot.getAngle() + shipFacing - 90f;
                            float alphaMult = Math.min(shipAlpha, origCover.getAlphaMult());
                            ssoGlib$emitSpriteQuad(batch, origCover, entries[0], entries[1], entries[2],
                                    slotPos.x + offsetX, slotPos.y + offsetY, angle, alphaMult,
                                    defaultMatBrightness, true, false, normalFlatness);
                        }
                    }
                }

                // 2.3 已安装武器 5 层部件 + 待发导弹
                for (int w = 0, wn = weapons.size(); w < wn; w++) {
                    WeaponAPI weapon = weapons.get(w);
                    WeaponSlotAPI slot = weapon.getSlot();
                    if (slot.isHidden()) {
                        continue;
                    }
                    Vector2f wLoc = weapon.getLocation();
                    float wx = wLoc.x + offsetX;
                    float wy = wLoc.y + offsetY;
                    if (weapon.isDecorative() && weapon.isBeam()) {
                        Vector2f decoOffset = weapon.getRenderOffsetForDecorativeBeamWeaponsOnly();
                        if (decoOffset != null && (decoOffset.x != 0f || decoOffset.y != 0f)) {
                            float rad = shipFacing * DEG_TO_RAD;
                            float cos = (float) Math.cos(rad);
                            float sin = (float) Math.sin(rad);
                            wx += decoOffset.x * cos - decoOffset.y * sin;
                            wy += decoOffset.x * sin + decoOffset.y * cos;
                        }
                    }

                    boolean isHardpoint = slot.isHardpoint();
                    int frame = weapon.getAnimation() != null ? weapon.getAnimation().getFrame() : 0;
                    Object[] cachedWeapon = ssoGlib$resolveWeaponTextures(
                            weapon, wpnOvdMap, isHardpoint, frame,
                            loadMaterial, !skipNormSurf && loadNormal, !skipNormSurf && loadSurface);

                    SpriteAPI underSprite = weapon.getUnderSpriteAPI();
                    if (underSprite != null) {
                        ssoGlib$emitSpriteQuad(batch, underSprite,
                                (TextureEntry) cachedWeapon[2], (TextureEntry) cachedWeapon[3], (TextureEntry) cachedWeapon[4],
                                wx, wy, underSprite.getAngle(), Math.min(shipAlpha, underSprite.getAlphaMult()),
                                1.0f, false, true, normalFlatness);
                    }

                    SpriteAPI barrelSprite = weapon.getBarrelSpriteAPI();
                    boolean barrelBelow = barrelSprite != null && weapon.isRenderBarrelBelow();
                    if (barrelBelow) {
                        ssoGlib$drawWeaponBarrelMrt(batch, weapon, barrelSprite,
                                (TextureEntry) cachedWeapon[5], (TextureEntry) cachedWeapon[6], (TextureEntry) cachedWeapon[7],
                                wx, wy, Math.min(shipAlpha, barrelSprite.getAlphaMult()), normalFlatness);
                    }

                    SpriteAPI mainSprite = weapon.getSprite();
                    if (mainSprite != null) {
                        ssoGlib$emitSpriteQuad(batch, mainSprite,
                                (TextureEntry) cachedWeapon[8], (TextureEntry) cachedWeapon[9], (TextureEntry) cachedWeapon[10],
                                wx, wy, mainSprite.getAngle(), Math.min(shipAlpha, mainSprite.getAlphaMult()),
                                1.0f, false, true, normalFlatness);
                    }

                    if (barrelSprite != null && !barrelBelow) {
                        ssoGlib$drawWeaponBarrelMrt(batch, weapon, barrelSprite,
                                (TextureEntry) cachedWeapon[5], (TextureEntry) cachedWeapon[6], (TextureEntry) cachedWeapon[7],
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
                            TextureEntry[] mEntries = ssoGlib$resolveMissileTextures(
                                    mslSpecId, weapon, loadMaterial, !skipNormSurf && loadNormal, !skipNormSurf && loadSurface);
                            Vector2f mLoc = msl.getMissileCenterLocation();
                            float mslAlpha = Math.min(shipAlpha, origMsl.getAlphaMult()) * msl.getBrightness();
                            ssoGlib$emitSpriteQuad(batch, origMsl, mEntries[0], mEntries[1], mEntries[2],
                                    mLoc.x + offsetX, mLoc.y + offsetY, msl.getMissileFacing() - 90f, mslAlpha,
                                    1.0f, false, true, normalFlatness);
                        }
                    }
                }
            }

            objectCount++;
        }

        batch.setWriteNormSurf(true);

        // 3. MapObjectAPI（切单附件兼容回调，沿用原版三 Pass 绘制语义）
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

        // 4. 飞行中导弹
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
            TextureEntry[] entries = ssoGlib$resolveMissileTextures(
                    specId, missile, loadMaterial, loadNormal, loadSurface);
            ssoGlib$emitSpriteQuad(batch, origMsl, entries[0], entries[1], entries[2],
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
        // Attachment 0: Material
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

        // Attachment 1: Normal（使用原版 programAux）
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

        // Attachment 2: Surface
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
    private static boolean ssoGlib$entryLoadedOrNull(TextureEntry entry) {
        return entry == null || (entry.loaded && entry.sprite != null);
    }

    @Unique
    private TextureEntry[] ssoGlib$resolveAsteroidTextures(CombatAsteroidAPI asteroid, SpriteAPI orig,
                                                           boolean loadMat, boolean loadNorm, boolean loadSurf) {
        int key = orig.getTextureId();
        int mask = ssoGlib$channelMask(loadMat, loadNorm, loadSurf);
        Object[] slot = ssoGlib$asteroidTexCache.get(key);
        if (slot != null && ((Integer) slot[0]) == mask) {
            TextureEntry[] cached = (TextureEntry[]) slot[1];
            if (ssoGlib$entryLoadedOrNull(cached[0])
                    && ssoGlib$entryLoadedOrNull(cached[1])
                    && ssoGlib$entryLoadedOrNull(cached[2])) {
                return cached;
            }
        }
        String asteroidType = ShaderModPlugin.ASTEROID_MAP.getOrDefault(key, "nil");
        TextureEntry mat = loadMat ? TextureData.getTextureData(asteroidType, TextureDataType.MATERIAL_MAP, ObjectType.ASTEROID, 0) : null;
        TextureEntry norm = loadNorm ? TextureData.getTextureDataWithAutoGen(asteroidType, TextureDataType.NORMAL_MAP, ObjectType.ASTEROID, 0, asteroid, false) : null;
        TextureEntry surf = loadSurf ? TextureData.getTextureData(asteroidType, TextureDataType.SURFACE_MAP, ObjectType.ASTEROID, 0) : null;
        TextureEntry[] result = new TextureEntry[]{mat, norm, surf};
        if (slot == null) {
            ssoGlib$asteroidTexCache.put(key, new Object[]{mask, result});
        } else {
            slot[0] = mask;
            slot[1] = result;
        }
        return result;
    }

    @Unique
    private TextureEntry[] ssoGlib$resolveShipTextures(ShipAPI ship, Map<ShipAPI, String> ovdMap,
                                                       boolean loadMat, boolean loadNorm, boolean loadSurf) {
        if (ssoGlib$shipTexCache.size() > 2048) {
            ssoGlib$shipTexCache.clear();
        }
        int mask = ssoGlib$channelMask(loadMat, loadNorm, loadSurf);
        String currentOvd = ovdMap != null ? ovdMap.get(ship) : null;
        Object[] slot = ssoGlib$shipTexCache.get(ship);
        if (slot != null && ((Integer) slot[2]) == mask && Objects.equals(slot[0], currentOvd)) {
            TextureEntry[] entries = (TextureEntry[]) slot[1];
            if (ssoGlib$entryLoadedOrNull(entries[0])
                    && ssoGlib$entryLoadedOrNull(entries[1])
                    && ssoGlib$entryLoadedOrNull(entries[2])) {
                return entries;
            }
        }
        TextureEntry mat = loadMat ? ShaderLib.getShipTexture(ship, TextureDataType.MATERIAL_MAP) : null;
        TextureEntry norm = loadNorm ? ShaderLib.getShipTexture(ship, TextureDataType.NORMAL_MAP) : null;
        TextureEntry surf = loadSurf ? ShaderLib.getShipTexture(ship, TextureDataType.SURFACE_MAP) : null;
        TextureEntry[] entries = new TextureEntry[]{mat, norm, surf};
        String afterOvd = ovdMap != null ? ovdMap.get(ship) : null;
        if (slot == null) {
            ssoGlib$shipTexCache.put(ship, new Object[]{afterOvd, entries, mask});
        } else {
            slot[0] = afterOvd;
            slot[1] = entries;
            slot[2] = mask;
        }
        return entries;
    }

    @Unique
    private TextureEntry[] ssoGlib$resolveCoverTextures(String hullStyleId, ObjectType coverType, ShipAPI ship,
                                                        boolean loadMat, boolean loadNorm, boolean loadSurf) {
        String cacheKey = hullStyleId + '#' + coverType.ordinal();
        int mask = ssoGlib$channelMask(loadMat, loadNorm, loadSurf);
        Object[] slot = ssoGlib$coverTexCache.get(cacheKey);
        if (slot != null && ((Integer) slot[0]) == mask) {
            TextureEntry[] cached = (TextureEntry[]) slot[1];
            if (ssoGlib$entryLoadedOrNull(cached[0])
                    && ssoGlib$entryLoadedOrNull(cached[1])
                    && ssoGlib$entryLoadedOrNull(cached[2])) {
                return cached;
            }
        }
        TextureEntry mat = loadMat ? TextureData.getTextureData(hullStyleId, TextureDataType.MATERIAL_MAP, coverType, 0) : null;
        TextureEntry norm = loadNorm ? TextureData.getTextureDataWithAutoGen(hullStyleId, TextureDataType.NORMAL_MAP, coverType, 0, ship, false) : null;
        TextureEntry surf = loadSurf ? TextureData.getTextureData(hullStyleId, TextureDataType.SURFACE_MAP, coverType, 0) : null;
        TextureEntry[] entries = new TextureEntry[]{mat, norm, surf};
        if (slot == null) {
            ssoGlib$coverTexCache.put(cacheKey, new Object[]{mask, entries});
        } else {
            slot[0] = mask;
            slot[1] = entries;
        }
        return entries;
    }

    @Unique
    private Object[] ssoGlib$resolveWeaponTextures(WeaponAPI weapon, Map<WeaponAPI, String> ovdMap,
                                                   boolean isHardpoint, int frame,
                                                   boolean loadMat, boolean loadNorm, boolean loadSurf) {
        if (ssoGlib$weaponTexCache.size() > 8192) {
            ssoGlib$weaponTexCache.clear();
        }
        // 布局：[0]=ovdId, [1]=lastFrame, [2..4]=under(M,N,S), [5..7]=barrel(M,N,S), [8..10]=main(M,N,S), [11]=mask
        int mask = ssoGlib$channelMask(loadMat, loadNorm, loadSurf);
        String currentOvd = ovdMap != null ? ovdMap.get(weapon) : null;
        Object[] slot = ssoGlib$weaponTexCache.get(weapon);
        if (slot != null && ((Integer) slot[11]) == mask && Objects.equals(slot[0], currentOvd)) {
            boolean staticLoaded = ssoGlib$entryLoadedOrNull((TextureEntry) slot[2])
                    && ssoGlib$entryLoadedOrNull((TextureEntry) slot[3])
                    && ssoGlib$entryLoadedOrNull((TextureEntry) slot[4])
                    && ssoGlib$entryLoadedOrNull((TextureEntry) slot[5])
                    && ssoGlib$entryLoadedOrNull((TextureEntry) slot[6])
                    && ssoGlib$entryLoadedOrNull((TextureEntry) slot[7]);
            boolean mainLoaded = ((Integer) slot[1]) == frame
                    && ssoGlib$entryLoadedOrNull((TextureEntry) slot[8])
                    && ssoGlib$entryLoadedOrNull((TextureEntry) slot[9])
                    && ssoGlib$entryLoadedOrNull((TextureEntry) slot[10]);
            if (staticLoaded && mainLoaded) {
                return slot;
            }
            if (staticLoaded && weapon.getSprite() != null) {
                ObjectType mainType = isHardpoint ? ObjectType.HARDPOINT : ObjectType.TURRET;
                slot[1] = frame;
                slot[8] = loadMat ? ShaderLib.getWeaponTexture(weapon, TextureDataType.MATERIAL_MAP, mainType, frame) : null;
                slot[9] = loadNorm ? ShaderLib.getWeaponTexture(weapon, TextureDataType.NORMAL_MAP, mainType, frame) : null;
                slot[10] = loadSurf ? ShaderLib.getWeaponTexture(weapon, TextureDataType.SURFACE_MAP, mainType, frame) : null;
                return slot;
            }
        }

        Object[] fresh = slot != null ? slot : new Object[12];
        fresh[1] = frame;
        fresh[11] = mask;

        if (weapon.getUnderSpriteAPI() != null) {
            ObjectType underType = isHardpoint ? ObjectType.HARDPOINT_UNDER : ObjectType.TURRET_UNDER;
            fresh[2] = loadMat ? ShaderLib.getWeaponTexture(weapon, TextureDataType.MATERIAL_MAP, underType, 0) : null;
            fresh[3] = loadNorm ? ShaderLib.getWeaponTexture(weapon, TextureDataType.NORMAL_MAP, underType, 0) : null;
            fresh[4] = loadSurf ? ShaderLib.getWeaponTexture(weapon, TextureDataType.SURFACE_MAP, underType, 0) : null;
        } else {
            fresh[2] = null;
            fresh[3] = null;
            fresh[4] = null;
        }

        if (weapon.getBarrelSpriteAPI() != null) {
            ObjectType barrelType = isHardpoint ? ObjectType.HARDPOINT_BARREL : ObjectType.TURRET_BARREL;
            fresh[5] = loadMat ? ShaderLib.getWeaponTexture(weapon, TextureDataType.MATERIAL_MAP, barrelType, 0) : null;
            fresh[6] = loadNorm ? ShaderLib.getWeaponTexture(weapon, TextureDataType.NORMAL_MAP, barrelType, 0) : null;
            fresh[7] = loadSurf ? ShaderLib.getWeaponTexture(weapon, TextureDataType.SURFACE_MAP, barrelType, 0) : null;
        } else {
            fresh[5] = null;
            fresh[6] = null;
            fresh[7] = null;
        }

        if (weapon.getSprite() != null) {
            ObjectType mainType = isHardpoint ? ObjectType.HARDPOINT : ObjectType.TURRET;
            fresh[8] = loadMat ? ShaderLib.getWeaponTexture(weapon, TextureDataType.MATERIAL_MAP, mainType, frame) : null;
            fresh[9] = loadNorm ? ShaderLib.getWeaponTexture(weapon, TextureDataType.NORMAL_MAP, mainType, frame) : null;
            fresh[10] = loadSurf ? ShaderLib.getWeaponTexture(weapon, TextureDataType.SURFACE_MAP, mainType, frame) : null;
        } else {
            fresh[8] = null;
            fresh[9] = null;
            fresh[10] = null;
        }

        fresh[0] = ovdMap != null ? ovdMap.get(weapon) : null;
        if (slot == null) {
            ssoGlib$weaponTexCache.put(weapon, fresh);
        }
        return fresh;
    }

    @Unique
    private TextureEntry[] ssoGlib$resolveMissileTextures(String specId, Object object,
                                                          boolean loadMat, boolean loadNorm, boolean loadSurf) {
        int mask = ssoGlib$channelMask(loadMat, loadNorm, loadSurf);
        Object[] slot = ssoGlib$missileTexCache.get(specId);
        if (slot != null && ((Integer) slot[0]) == mask) {
            TextureEntry[] cached = (TextureEntry[]) slot[1];
            if (ssoGlib$entryLoadedOrNull(cached[0])
                    && ssoGlib$entryLoadedOrNull(cached[1])
                    && ssoGlib$entryLoadedOrNull(cached[2])) {
                return cached;
            }
        }
        TextureEntry mat = loadMat ? TextureData.getTextureData(specId, TextureDataType.MATERIAL_MAP, ObjectType.MISSILE, 0) : null;
        TextureEntry norm = loadNorm ? TextureData.getTextureDataWithAutoGen(specId, TextureDataType.NORMAL_MAP, ObjectType.MISSILE, 0, object, false) : null;
        TextureEntry surf = loadSurf ? TextureData.getTextureData(specId, TextureDataType.SURFACE_MAP, ObjectType.MISSILE, 0) : null;
        TextureEntry[] entries = new TextureEntry[]{mat, norm, surf};
        if (slot == null) {
            ssoGlib$missileTexCache.put(specId, new Object[]{mask, entries});
        } else {
            slot[0] = mask;
            slot[1] = entries;
        }
        return entries;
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
    private static ObjectType ssoGlib$resolveCoverObjectType(WeaponSlotAPI slot) {
        if (slot.isHardpoint()) {
            return switch (slot.getSlotSize()) {
                case SMALL -> ObjectType.HARDPOINT_COVER_SMALL;
                case MEDIUM -> ObjectType.HARDPOINT_COVER_MEDIUM;
                default -> ObjectType.HARDPOINT_COVER_LARGE;
            };
        }
        return switch (slot.getSlotSize()) {
            case SMALL -> ObjectType.TURRET_COVER_SMALL;
            case MEDIUM -> ObjectType.TURRET_COVER_MEDIUM;
            default -> ObjectType.TURRET_COVER_LARGE;
        };
    }
}
