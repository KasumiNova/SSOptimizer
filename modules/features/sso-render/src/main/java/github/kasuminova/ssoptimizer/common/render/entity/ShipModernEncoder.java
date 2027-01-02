package github.kasuminova.ssoptimizer.common.render.entity;

import com.fs.graphics.Sprite;
import com.fs.graphics.TextureObject;
import com.fs.graphics.util.Fader;
import com.fs.graphics.util.RenderStateUtils;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.combat.Bounds;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatUI;
import com.fs.starfarer.combat.entities.Engine;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.ship.FluxTracker;
import com.fs.starfarer.combat.entities.ship.ShipEngineController;
import com.fs.starfarer.combat.entities.ship.ShipSlotEntity;
import com.fs.starfarer.combat.systems.EmpSystem;
import com.fs.starfarer.combat.systems.Shield;
import com.fs.starfarer.combat.systems.ShipSystemBase;
import com.fs.starfarer.loading.specs.HullStyle;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.loading.specs.ShieldSpec;
import com.fs.starfarer.loading.specs.ShipHullSpec;
import com.fs.starfarer.loading.specs.ShipSpriteSpec;
import com.fs.starfarer.loading.specs.WeaponSlot;
import com.fs.starfarer.renderers.FfIndicator;
import com.fs.starfarer.renderers.JitterRenderer;
import com.fs.starfarer.renderers.damage.DecalRenderer;
import com.fs.starfarer.renderers.damage.EmpArcRenderer;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.starfarer.util.ColorShifter;
import com.fs.starfarer.util.Tesselator;
import com.fs.starfarer.util.ValueShifter;
import com.fs.util.VectorMathUtils;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.CompareFunc;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.common.render.decal.DecalModernEncoder;
import github.kasuminova.ssoptimizer.common.render.decal.DecalRendererState;
import github.kasuminova.ssoptimizer.common.render.engine.EngineBatch;
import github.kasuminova.ssoptimizer.common.render.engine.EngineBridge;
import github.kasuminova.ssoptimizer.common.render.engine.ShipEngineRenderToggle;
import github.kasuminova.ssoptimizer.common.render.shield.ShieldModernState;
import github.kasuminova.ssoptimizer.common.render.tessellation.ShipMaskMeshCache;
import github.kasuminova.ssoptimizer.mixin.render.accessor.JitterRendererAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ShipAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ShipAfterimageAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ShipEngineControllerAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.SpriteUvAccessor;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.EnumSet;
import java.util.List;

/**
 * {@link Ship} 全层级无副作用世界空间 Flare2D 编码器。
 * 覆盖敌我标识层、残影、底层抖动、引擎、船体精灵、D-Hull/Extra 覆层、槽位盖、受损贴花、
 * EMP 电弧覆层、全部五类武器与机库、护盾以及顶层抖动。
 */
public final class ShipModernEncoder {

    private ShipModernEncoder() {
    }

    public static ModernRenderOutcome encode(final Ship ship,
                                             final CombatEngineLayers layer,
                                             final long readyTexGen,
                                             final CommandEncoder encoder) {
        final ShipAccessor acc = (ShipAccessor) ship;
        final Vector2f loc = ship.getLocation();
        final float shipX = loc.x;
        final float shipY = loc.y;
        final float facing = ship.getFacing();

        if (layer == CombatEngineLayers.FF_INDICATORS_LAYER) {
            return encodeFfIndicator(ship, acc, shipX, shipY, facing, encoder);
        }

        final EnumSet<CombatEngineLayers> shipLayers = acc.ssoptimizer$getLayers();
        final boolean hasStationWeapons = shipLayers != null
                && shipLayers.contains(CombatEngineLayers.STATION_WEAPONS_LAYER);
        final boolean renderWeapons = (layer == CombatEngineLayers.STATION_WEAPONS_LAYER) || !hasStationWeapons;
        final boolean renderBody = (layer != CombatEngineLayers.STATION_WEAPONS_LAYER) || !hasStationWeapons;

        final HullVariantSpec variantSpec = acc.ssoptimizer$getSpec();
        final ShipHullSpec hullSpec = variantSpec.getHullSpec();
        final ShipSpriteSpec spriteSpec = hullSpec.getSpriteSpec();
        final float hullW = spriteSpec.getWidth();
        final float hullH = spriteSpec.getHeight();
        final float hullAngle = facing - 90.0f;

        boolean encodedAny = false;
        float combinedAlpha = acc.ssoptimizer$getAlphaMult();
        if (acc.ssoptimizer$isAnimatedLaunch()) {
            final float sinceLaunch = acc.ssoptimizer$getSinceLaunch();
            if (sinceLaunch >= 1.0f && sinceLaunch < 4.0f) {
                final float shadowAlpha = sinceLaunch < 3.0f ? 1.0f : (1.0f - (sinceLaunch - 3.0f));
                if (renderBody) {
                    final ModernRenderOutcome shadowOut = encodeLaunchShadow(
                            acc, shipX, shipY, hullW, hullH, hullAngle, sinceLaunch, shadowAlpha, readyTexGen, encoder);
                    if (shadowOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                        return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                    }
                    encodedAny |= shadowOut == ModernRenderOutcome.ENCODED;
                }
                combinedAlpha = 1.0f;
            }
        }
        if (acc.ssoptimizer$isHulk()) {
            final Fader hulkFader = acc.ssoptimizer$getHulkFader();
            if (hulkFader != null) {
                combinedAlpha *= hulkFader.getBrightness();
            }
        }
        float engineAlpha = combinedAlpha;
        final float extraAlpha = acc.ssoptimizer$getExtraAlphaMult();
        final float extraAlpha2 = acc.ssoptimizer$getExtraAlphaMult2();
        combinedAlpha *= extraAlpha * extraAlpha2;
        if (acc.ssoptimizer$isApplyExtraAlphaToEngines()) {
            engineAlpha *= extraAlpha;
        }
        engineAlpha *= extraAlpha2;

        final ShipSystemBase mainSys = acc.ssoptimizer$getSystem();
        if (mainSys != null && mainSys.getClass() == EmpSystem.class) {
            final EnumSet<CombatEngineLayers> sysLayers = mainSys.getActiveLayers();
            if (sysLayers != null && sysLayers.contains(layer)) {
                final ModernRenderOutcome empOut = EmpArcModernEncoder.encodeEmpSystem(
                        ship, (EmpSystem) mainSys, layer, combinedAlpha, readyTexGen, encoder);
                if (empOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= empOut == ModernRenderOutcome.ENCODED;
                return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
            }
        }

        final FluxTracker fluxTracker = acc.ssoptimizer$getFluxTracker();
        final float empDisplayMult = fluxTracker != null ? fluxTracker.getEMPDisplayMult() : 0.0f;
        final Sprite hullSprite = acc.ssoptimizer$getSprite();
        final Bounds visualBounds = acc.ssoptimizer$getVisualBounds();
        final float[] rotatedOffset = new float[2];
        if (visualBounds != null) {
            ModernSpriteGeometry.rotateVec(acc.ssoptimizer$getRenderOffset(), facing, rotatedOffset);
        }
        final float modOriginX = shipX + rotatedOffset[0];
        final float modOriginY = shipY + rotatedOffset[1];
        final List<ShipSlotEntity> modules = acc.ssoptimizer$getModules();

        // 1. 底层残影与底层抖动
        if (renderBody && combinedAlpha > 0.0f) {
            final ModernRenderOutcome afterLow = encodeAfterimages(
                    acc, hullSprite, shipX, shipY, hullW, hullH, hullAngle, combinedAlpha, false, readyTexGen, encoder);
            if (afterLow == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= afterLow == ModernRenderOutcome.ENCODED;

            final ModernRenderOutcome jitterLow = encodeJitterPass(
                    ship, acc, hullSprite, modules, shipX, shipY, facing, hullW, hullH, hullAngle,
                    combinedAlpha, true, readyTexGen, encoder);
            if (jitterLow == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= jitterLow == ModernRenderOutcome.ENCODED;
        }

        // 2. 底层引擎
        if (!acc.ssoptimizer$isHulk() && acc.ssoptimizer$isRenderEngines()
                && acc.ssoptimizer$isRenderEnginesUnder() && renderBody) {
            final ModernRenderOutcome engOut = encodeShipEngine(
                    acc.ssoptimizer$getEngineController(), engineAlpha, shipX, shipY, readyTexGen, encoder);
            if (engOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= engOut == ModernRenderOutcome.ENCODED;
        }

        // 3. 船体主精灵 + D-Hull 覆层 + Extra 覆层
        if (renderBody && combinedAlpha > 0.0f && !acc.ssoptimizer$isDoNotRenderSprite() && hullSprite != null) {
            final ModernRenderOutcome hullOut = encodeHullAndOverlays(
                    ship, acc, hullSprite, visualBounds, shipX, shipY, modOriginX, modOriginY,
                    facing, hullW, hullH, hullAngle, combinedAlpha, readyTexGen, encoder);
            if (hullOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= hullOut == ModernRenderOutcome.ENCODED;
        }

        // 4. 槽位盖与底层武器（renderUnder）
        if (renderBody && combinedAlpha > 0.0f && !acc.ssoptimizer$isDoNotRenderSprite()) {
            final ModernRenderOutcome coverOut = encodeSlotCovers(
                    ship, acc, hullSprite, modOriginX, modOriginY, null, false, combinedAlpha,
                    Standard2DPipelines.texturedWorldTriangles(), readyTexGen, encoder);
            if (coverOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= coverOut == ModernRenderOutcome.ENCODED;
        }
        if (renderWeapons && combinedAlpha > 0.0f && !acc.ssoptimizer$isDoNotRenderWeapons() && modules != null) {
            for (int i = 0, n = modules.size(); i < n; i++) {
                final ModernRenderOutcome uOut = WeaponModernEncoder.encodeUnder(
                        encoder, modules.get(i), modOriginX, modOriginY, combinedAlpha, readyTexGen);
                if (uOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= uOut == ModernRenderOutcome.ENCODED;
            }
        }

        // 5. 受损贴花
        if (renderBody && combinedAlpha > 0.0f && !acc.ssoptimizer$isDoNotRenderSprite()) {
            final DecalRenderer decalRenderer = acc.ssoptimizer$getDecalRenderer();
            if (decalRenderer != null) {
                final float decalAlpha = ship.isFighter() ? combinedAlpha * 0.5f : combinedAlpha;
                final DecalModernEncoder.SlotCoverStencilEmitter coverStencil = (enc, ox, oy) -> encodeSlotCovers(ship, acc, hullSprite,
                        ox + rotatedOffset[0], oy + rotatedOffset[1],
                        Color.WHITE, false, 1.0f,
                        Standard2DPipelines.texturedWorldStencilWriteRefAlphaDiscard(),
                        readyTexGen, enc);
                final ModernRenderOutcome decalOut = DecalModernEncoder.encodeWorldSpace(
                        encoder, (DecalRendererState) decalRenderer, ship, hullSprite,
                        shipX, shipY, facing, hullW, hullH, decalAlpha, readyTexGen, coverStencil);
                if (decalOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= decalOut == ModernRenderOutcome.ENCODED;
            }
        }

        // 6. 上层引擎
        if (!acc.ssoptimizer$isHulk() && acc.ssoptimizer$isRenderEngines()
                && !acc.ssoptimizer$isRenderEnginesUnder() && renderBody) {
            final ModernRenderOutcome engOut = encodeShipEngine(
                    acc.ssoptimizer$getEngineController(), engineAlpha, modOriginX, modOriginY, readyTexGen, encoder);
            if (engOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= engOut == ModernRenderOutcome.ENCODED;
        }

        // 7. EMP 电弧覆层
        if (combinedAlpha > 0.0f && empDisplayMult > 0.0f && fluxTracker != null && !fluxTracker.isVenting()
                && renderBody && !acc.ssoptimizer$isDoNotRenderSprite()) {
            final EmpArcRenderer empDecal = acc.ssoptimizer$getEmpDecal();
            if (empDecal != null) {
                if (visualBounds != null) {
                    // 带断裂轮廓且有 EMP 覆层时坐标原点与裁剪原点分离，直接交回主线程处理。
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                final ModernRenderOutcome empOut = ModernSpriteGeometry.emitEmpArcOverlay(
                        encoder, empDecal, readyTexGen, modOriginX, modOriginY, facing,
                        combinedAlpha * empDisplayMult, null);
                if (empOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= empOut == ModernRenderOutcome.ENCODED;
            }
        }

        // 8. 武器主体与发光分轮编码，减少单船内 ALPHA/ADDITIVE 交替断批
        if (renderWeapons && combinedAlpha > 0.0f && !acc.ssoptimizer$isDoNotRenderWeapons() && modules != null) {
            final ModernRenderOutcome wOut = WeaponModernEncoder.encodeShipModulesBatched(
                    encoder, modules, modOriginX, modOriginY, combinedAlpha, readyTexGen);
            if (wOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= wOut == ModernRenderOutcome.ENCODED;
        }

        // 9. 顶层残影
        if (renderBody && combinedAlpha > 0.0f) {
            final ModernRenderOutcome afterHigh = encodeAfterimages(
                    acc, hullSprite, shipX, shipY, hullW, hullH, hullAngle, combinedAlpha, true, readyTexGen, encoder);
            if (afterHigh == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= afterHigh == ModernRenderOutcome.ENCODED;
        }

        // 10. 护盾
        final Shield shield = ship.getShield();
        if (shield != null && combinedAlpha > 0.0f && renderWeapons && !acc.ssoptimizer$isDoNotRenderShield()) {
            final ModernRenderOutcome shieldOut = ((ShieldModernState) shield).ssoptimizer$encodeWorldSpace(
                    combinedAlpha, shipX, shipY, null, null, false, readyTexGen, encoder);
            if (shieldOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= shieldOut == ModernRenderOutcome.ENCODED;
        }

        // 11. 顶层抖动
        if (renderWeapons && combinedAlpha > 0.0f) {
            final ModernRenderOutcome jitterHigh = encodeJitterPass(
                    ship, acc, hullSprite, modules, shipX, shipY, facing, hullW, hullH, hullAngle,
                    combinedAlpha, false, readyTexGen, encoder);
            if (jitterHigh == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= jitterHigh == ModernRenderOutcome.ENCODED;
        }

        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    private static ModernRenderOutcome encodeFfIndicator(final Ship ship,
                                                         final ShipAccessor acc,
                                                         final float shipX,
                                                         final float shipY,
                                                         final float facing,
                                                         final CommandEncoder encoder) {
        final CombatEngine engine = CombatEngine.getInstance();
        final CombatUI ui = engine != null ? engine.getCombatUI() : null;
        if (ui != null && ui.isHideHud()) {
            return ModernRenderOutcome.SKIPPED;
        }
        final FfIndicator ffInd = acc.ssoptimizer$getFfInd();
        if (ffInd == null || ffInd.isFriendly() || ship.isAlly() || acc.ssoptimizer$isPiece()
                || ship.isForceHideFFOverlay()) {
            return ModernRenderOutcome.SKIPPED;
        }
        final ShipHullSpec hullSpec = acc.ssoptimizer$getSpec().getHullSpec();
        final ShieldSpec shieldSpec = hullSpec.getShieldSpec();
        float radius = Math.max(shieldSpec.getRadius() * 0.9f, 25.0f);
        float cx = shieldSpec.getCenterX();
        float cy = shieldSpec.getCenterY();
        if (ship.isStationModule()) {
            radius = Math.max(hullSpec.getSpriteSpec().getCollisionRadius() * 0.9f, 25.0f);
            cx = 0.0f;
            cy = 0.0f;
        } else if (ship.isStation() && ship.getVisualBounds() == null) {
            if (ship.getShield() == null) {
                radius = Math.max(ship.getCollisionRadius() * 0.9f, 25.0f);
            }
            radius *= 1.25f;
        } else if (ship.getVisualBounds() != null) {
            radius = ship.getCollisionRadius();
            cx = 0.0f;
            cy = 0.0f;
        }
        if (hullSpec.hasTag("center_diamond_on_hull_center")) {
            cx = 0.0f;
            cy = 0.0f;
            radius = Math.max(ship.getCollisionRadius() * 0.9f, 25.0f);
        }
        final double rad = Math.toRadians(facing);
        final float cos = (float) Math.cos(rad);
        final float sin = (float) Math.sin(rad);
        final float rx = cx * cos - cy * sin;
        final float ry = cx * sin + cy * cos;

        final ShipSpriteSpec spriteSpec = hullSpec.getSpriteSpec();
        radius = Math.min(radius, (spriteSpec.getWidth() + spriteSpec.getHeight()) * 0.5f);
        if (radius < 25.0f) {
            radius = 25.0f;
        }
        return ModernSpriteGeometry.emitFfIndicator(encoder, ffInd,
                shipX + rx, shipY + ry, acc.ssoptimizer$getAlphaMult(), radius);
    }

    private static ModernRenderOutcome encodeHullAndOverlays(final Ship ship,
                                                             final ShipAccessor acc,
                                                             final Sprite hullSprite,
                                                             final Bounds visualBounds,
                                                             final float shipX,
                                                             final float shipY,
                                                             final float modOriginX,
                                                             final float modOriginY,
                                                             final float facing,
                                                             final float hullW,
                                                             final float hullH,
                                                             final float hullAngle,
                                                             final float combinedAlpha,
                                                             final long readyTexGen,
                                                             final CommandEncoder encoder) {
        if (combinedAlpha <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final boolean clipped = visualBounds != null;
        final Sprite dHullOverlay = acc.ssoptimizer$getDHullOverlay();
        final Sprite extraOverlay = acc.ssoptimizer$getExtraOverlay();
        final boolean hasActiveOverlay = (dHullOverlay != null && dHullOverlay.getImageWidth() > 0)
                || (extraOverlay != null && extraOverlay.getImageWidth() > 0);
        final SpriteUvAccessor hullAcc = (SpriteUvAccessor) hullSprite;
        final int hullAbgr = ModernSpriteGeometry.packColor(hullAcc.ssoptimizer$getColor(), combinedAlpha);
        final boolean writeStencilWithHull = !clipped && hasActiveOverlay && ((hullAbgr >>> 24) & 0xFF) > 0;
        final RenderPipeline drawPipeline;
        if (clipped) {
            drawPipeline = Standard2DPipelines.texturedWorldStencilEqualRef();
        } else if (writeStencilWithHull) {
            drawPipeline = Standard2DPipelines.texturedWorldStencilAlwaysWriteRefAlphaDiscard();
        } else {
            drawPipeline = Standard2DPipelines.texturedWorldTriangles();
        }

        if (clipped) {
            final float[] triangles = ShipMaskMeshCache.resolveTriangles(visualBounds);
            if (triangles == null) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encoder.nextStencilRef();
            final ModernRenderOutcome coverStencil = encodeSlotCovers(
                    ship, acc, hullSprite, modOriginX, modOriginY,
                    Color.WHITE, false, 1.0f,
                    Standard2DPipelines.texturedWorldStencilWriteRefAlphaDiscard(),
                    readyTexGen, encoder);
            if (coverStencil == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            ShipMaskMeshCache.encodeTrianglesTransformed(
                    encoder, Standard2DPipelines.solidWorldStencilWriteRef(), BlendMode.DISABLED,
                    triangles, shipX, shipY, facing, 0xFFFFFFFF);
        } else if (writeStencilWithHull) {
            final int hullTexId = ModernSpriteGeometry.peekSpriteTextureId(hullSprite, readyTexGen);
            if (hullTexId < 0) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            if (hullTexId > 0) {
                encoder.nextStencilRef();
            }
        }

        final ModernRenderOutcome hullOut = ModernSpriteGeometry.emitSpriteAtCenter(
                encoder, drawPipeline, hullSprite, readyTexGen,
                shipX, shipY, hullW, hullH,
                Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                hullAngle, hullAbgr, null);
        if (hullOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        boolean encodedAny = hullOut == ModernRenderOutcome.ENCODED;

        boolean overlayStencilPrepared = clipped || (writeStencilWithHull && hullOut == ModernRenderOutcome.ENCODED);
        if (!overlayStencilPrepared && hasActiveOverlay) {
            final int hullTexId = ModernSpriteGeometry.peekSpriteTextureId(hullSprite, readyTexGen);
            if (hullTexId < 0) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            if (hullTexId > 0) {
                encoder.nextStencilRef();
                final ModernRenderOutcome stOut = ModernSpriteGeometry.emitSpriteAtCenter(
                        encoder, Standard2DPipelines.texturedWorldStencilWriteRefAlphaDiscard(),
                        hullSprite, readyTexGen, shipX, shipY, hullW, hullH,
                        Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                        hullAngle, 0xFFFFFFFF, BlendMode.DISABLED);
                if (stOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                overlayStencilPrepared = stOut == ModernRenderOutcome.ENCODED;
            }
        }

        if (dHullOverlay != null && overlayStencilPrepared) {
            final ModernRenderOutcome dOut = encodeHullOverlay(
                    ship, hullSprite, dHullOverlay,
                    shipX, shipY, hullW, hullH, hullAngle, combinedAlpha,
                    acc.ssoptimizer$getDHullOverlaySize(),
                    acc.ssoptimizer$getDHullOverlayAngleOffset(),
                    StarfarerSettings.getFloat("dHullOverlayShadowOpacity"),
                    StarfarerSettings.getBoolean("dHullOverlayMatchHullColor"),
                    readyTexGen, encoder);
            if (dOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= dOut == ModernRenderOutcome.ENCODED;
        }

        if (extraOverlay != null && overlayStencilPrepared) {
            final ModernRenderOutcome eOut = encodeHullOverlay(
                    ship, hullSprite, extraOverlay,
                    shipX, shipY, hullW, hullH, hullAngle, combinedAlpha,
                    acc.ssoptimizer$getExtraOverlaySize(),
                    acc.ssoptimizer$getExtraOverlayAngleOffset(),
                    acc.ssoptimizer$getExtraOverlayShadowOpacity(),
                    acc.ssoptimizer$isExtraOverlayMatchHullColor(),
                    readyTexGen, encoder);
            if (eOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= eOut == ModernRenderOutcome.ENCODED;
        }

        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    private static ModernRenderOutcome encodeHullOverlay(final Ship ship,
                                                         final Sprite hullSprite,
                                                         final Sprite overlaySprite,
                                                         final float shipX,
                                                         final float shipY,
                                                         final float hullW,
                                                         final float hullH,
                                                         final float hullAngle,
                                                         final float combinedAlpha,
                                                         final float overlaySize,
                                                         final float angleOffset,
                                                         final float shadowOpacity,
                                                         final boolean matchHullColor,
                                                         final long readyTexGen,
                                                         final CommandEncoder encoder) {
        if (combinedAlpha <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final int imageWidth = overlaySprite.getImageWidth();
        if (imageWidth <= 0) {
            return ModernRenderOutcome.SKIPPED;
        }
        final float regionScale = overlaySize / (float) imageWidth;

        final SpriteUvAccessor hullAcc = (SpriteUvAccessor) hullSprite;
        final float rawCx = hullAcc.ssoptimizer$getCenterX();
        final float rawCy = hullAcc.ssoptimizer$getCenterY();
        final float hullCx = rawCx != -1.0f ? rawCx : hullW * 0.5f;
        final float hullCy = rawCy != -1.0f ? rawCy : hullH * 0.5f;
        final float shiftLocalX = -(hullCx - hullW * 0.5f);
        final float shiftLocalY = -(hullCy - hullH * 0.5f);
        final float ox;
        final float oy;
        if (hullAngle == 0.0f) {
            ox = shipX + shiftLocalX;
            oy = shipY + shiftLocalY;
        } else {
            final double rad = Math.toRadians(hullAngle);
            final float cos = (float) Math.cos(rad);
            final float sin = (float) Math.sin(rad);
            ox = shipX + shiftLocalX * cos - shiftLocalY * sin;
            oy = shipY + shiftLocalX * sin + shiftLocalY * cos;
        }

        final float rx = -regionScale * 0.5f + 0.5f;
        final float ry = rx;
        final float overlayAngle = hullAngle + angleOffset;
        final RenderPipeline eqRef = Standard2DPipelines.texturedWorldStencilEqualRef();
        boolean encodedAny = false;

        if (shadowOpacity > 0.0f) {
            final Color shadowColor = RenderStateUtils.scaleAlpha(Color.BLACK, shadowOpacity);
            final ModernRenderOutcome sOut = ModernSpriteGeometry.emitSpriteRegionAtCenter(
                    encoder, eqRef, overlaySprite, readyTexGen, ox + 1.0f, oy - 1.0f,
                    Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                    overlayAngle, rx, ry, regionScale, regionScale,
                    ModernSpriteGeometry.packColor(shadowColor, combinedAlpha), null);
            if (sOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= sOut == ModernRenderOutcome.ENCODED;
        }

        final Color mainColor;
        if (matchHullColor) {
            mainColor = computeMatchedOverlayColor(ship, hullSprite, overlaySprite);
            if (mainColor == null) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
        } else {
            mainColor = Color.WHITE;
        }
        final ModernRenderOutcome mOut = ModernSpriteGeometry.emitSpriteRegionAtCenter(
                encoder, eqRef, overlaySprite, readyTexGen, ox, oy,
                Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                overlayAngle, rx, ry, regionScale, regionScale,
                ModernSpriteGeometry.packColor(mainColor, combinedAlpha), null);
        if (mOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        encodedAny |= mOut == ModernRenderOutcome.ENCODED;
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    private static ModernRenderOutcome encodeAfterimages(final ShipAccessor acc,
                                                         final @Nullable Sprite hullSprite,
                                                         final float shipX,
                                                         final float shipY,
                                                         final float hullW,
                                                         final float hullH,
                                                         final float hullAngle,
                                                         final float combinedAlpha,
                                                         final boolean renderLayerFlag,
                                                         final long readyTexGen,
                                                         final CommandEncoder encoder) {
        if (combinedAlpha <= 0.0f || acc.ssoptimizer$getVisualBounds() != null || hullSprite == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final List<?> afterimages = acc.ssoptimizer$getAfterimages();
        if (afterimages == null || afterimages.isEmpty()) {
            return ModernRenderOutcome.SKIPPED;
        }
        final JitterRenderer jitterUnder = acc.ssoptimizer$getJitterUnder();
        if (jitterUnder == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final JitterPrng prng = new JitterPrng(((JitterRendererAccessor) jitterUnder).ssoptimizer$getSeed());
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();
        boolean encodedAny = false;

        for (int i = 0, n = afterimages.size(); i < n; i++) {
            final Ship.ShipAfterimage img = (Ship.ShipAfterimage) afterimages.get(i);
            final ShipAfterimageAccessor imgAcc = (ShipAfterimageAccessor) img;
            if (imgAcc.ssoptimizer$isRenderLayer() != renderLayerFlag) {
                continue;
            }
            Color color = imgAcc.ssoptimizer$getColor();
            if (imgAcc.ssoptimizer$isTintWithAverageColor()) {
                final Color avgColor = ModernSpriteGeometry.peekAverageColor(hullSprite.getTexture());
                if (avgColor == null) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                color = computeAverageTintedColor(avgColor, color);
            }
            final float alpha = combinedAlpha * img.getAlphaMult();
            if (alpha <= 0.0f) {
                continue;
            }
            final BlendMode blend = imgAcc.ssoptimizer$isAdditiveBlend() ? BlendMode.ADDITIVE : BlendMode.ALPHA;
            final Vector2f imgLoc = imgAcc.ssoptimizer$getLocation();
            final ModernRenderOutcome out = ModernSpriteGeometry.emitJitteredSprite(
                    encoder, pipeline, jitterUnder, prng, false,
                    hullSprite, readyTexGen,
                    shipX + imgLoc.x, shipY + imgLoc.y,
                    hullW, hullH, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                    hullAngle, ModernSpriteGeometry.packColor(color, alpha), blend,
                    0.0f, imgAcc.ssoptimizer$getJitterAmount(), 1);
            if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= out == ModernRenderOutcome.ENCODED;
        }
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    private static ModernRenderOutcome encodeJitterPass(final Ship ship,
                                                        final ShipAccessor acc,
                                                        final @Nullable Sprite hullSprite,
                                                        final @Nullable List<ShipSlotEntity> modules,
                                                        final float shipX,
                                                        final float shipY,
                                                        final float facing,
                                                        final float hullW,
                                                        final float hullH,
                                                        final float hullAngle,
                                                        final float combinedAlpha,
                                                        final boolean under,
                                                        final long readyTexGen,
                                                        final CommandEncoder encoder) {
        if (combinedAlpha <= 0.0f || acc.ssoptimizer$isPiece()) {
            return ModernRenderOutcome.SKIPPED;
        }
        final ColorShifter colorShifter = under
                ? acc.ssoptimizer$getJitterUnderEffectColorShifter()
                : acc.ssoptimizer$getJitterEffectColorShifter();
        if (colorShifter == null || !colorShifter.isShifted()) {
            return ModernRenderOutcome.SKIPPED;
        }
        final Color jitterColor = colorShifter.getCurr();
        final ValueShifter intensityShifter = under
                ? acc.ssoptimizer$getJitterUnderEffectIntensityShifter()
                : acc.ssoptimizer$getJitterEffectIntensityShifter();
        final float intensity = intensityShifter != null ? intensityShifter.getCurr() : 0.0f;
        if (jitterColor == null || intensity <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final ValueShifter copiesShifter = under
                ? acc.ssoptimizer$getJitterUnderCopiesShifter()
                : acc.ssoptimizer$getJitterCopiesShifter();
        int copies = copiesShifter != null ? (int) copiesShifter.getCurr() : 0;
        if (copies < 1 && copiesShifter != null && copiesShifter.isShifted()) {
            copies = 1;
        }
        final float minRange = under
                ? acc.ssoptimizer$getJitterUnderMinRangeShifter().getCurr()
                : acc.ssoptimizer$getJitterMinRangeShifter().getCurr();
        final float maxRange = (under
                ? acc.ssoptimizer$getJitterUnderRangeShifter().getCurr()
                : acc.ssoptimizer$getJitterRangeShifter().getCurr()) * intensity;
        final JitterRenderer jitter = under ? acc.ssoptimizer$getJitterUnder() : acc.ssoptimizer$getJitter();
        if (jitter == null) {
            return ModernRenderOutcome.SKIPPED;
        }

        final float jitterAlpha = combinedAlpha * intensity;
        final JitterPrng prng = new JitterPrng(((JitterRendererAccessor) jitter).ssoptimizer$getSeed());
        boolean encodedAny = false;

        if (!acc.ssoptimizer$isDoNotRenderSprite() && hullSprite != null) {
            final ModernRenderOutcome hullOut = ModernSpriteGeometry.emitJitteredSprite(
                    encoder, Standard2DPipelines.texturedWorldTriangles(), jitter, prng, true,
                    hullSprite, readyTexGen, shipX, shipY, hullW, hullH,
                    Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                    hullAngle, ModernSpriteGeometry.packColor(jitterColor, jitterAlpha),
                    BlendMode.ADDITIVE, minRange, maxRange, copies);
            if (hullOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= hullOut == ModernRenderOutcome.ENCODED;
        }

        // 原版在船体精灵抖动后通过 jitter.getRandom() 将种子复位，再生成模块与护盾抖动偏移。
        prng.setSeed(((JitterRendererAccessor) jitter).ssoptimizer$getSeed());

        final boolean renderModules = !acc.ssoptimizer$isDoNotRenderWeapons()
                && (!under || acc.ssoptimizer$isShowModuleJitterUnder());
        final float[] off = new float[2];
        if (renderModules) {
            for (int c = 0; c < copies; c++) {
                prng.nextShipJitterOffset(minRange, maxRange, off);
                final float ox = shipX + off[0];
                final float oy = shipY + off[1];
                final ModernRenderOutcome coverOut = encodeSlotCovers(
                        ship, acc, hullSprite, ox, oy, jitterColor, true, jitterAlpha,
                        Standard2DPipelines.texturedWorldTriangles(), readyTexGen, encoder);
                if (coverOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= coverOut == ModernRenderOutcome.ENCODED;

                if (modules != null) {
                    for (int i = 0, n = modules.size(); i < n; i++) {
                        final ModernRenderOutcome mOut = WeaponModernEncoder.encodeMain(
                                encoder, modules.get(i), ox, oy, jitterAlpha, jitterColor, true, readyTexGen);
                        if (mOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                        }
                        encodedAny |= mOut == ModernRenderOutcome.ENCODED;
                    }
                }
            }
        }

        final Shield shield = under ? acc.ssoptimizer$getShield() : ship.getShield();
        final boolean allowShieldJitter = shield != null && acc.ssoptimizer$isJitterShields()
                && !acc.ssoptimizer$isDoNotRenderShield()
                && (!under || Global.getSettings().getBoolean("renderShieldJitterEffect"));
        if (allowShieldJitter) {
            final float shieldAmount = jitterAlpha * intensity * 0.2f;
            for (int s = 0; s < 4; s++) {
                prng.nextShipJitterOffset(minRange, maxRange, off);
                final ModernRenderOutcome sOut = ((ShieldModernState) shield).ssoptimizer$encodeWorldSpace(
                        shieldAmount, shipX + off[0], shipY + off[1],
                        jitterColor, jitterColor, true, readyTexGen, encoder);
                if (sOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= sOut == ModernRenderOutcome.ENCODED;
            }
        }
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    private static ModernRenderOutcome encodeSlotCovers(final Ship ship,
                                                        final ShipAccessor acc,
                                                        final @Nullable Sprite hullSprite,
                                                        final float originX,
                                                        final float originY,
                                                        final @Nullable Color colorArg,
                                                        final boolean additive,
                                                        final float alphaMult,
                                                        final RenderPipeline pipeline,
                                                        final long readyTexGen,
                                                        final CommandEncoder encoder) {
        if (acc.ssoptimizer$isRefitMode() || ship.isFighter() || alphaMult <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final HullVariantSpec variantSpec = acc.ssoptimizer$getSpec();
        final ShipHullSpec hullSpec = variantSpec.getHullSpec();
        final HullStyle hullStyle = hullSpec.getHullStyle();
        if (hullStyle == null || hullStyle.getSlotCoverSmallTurret() == null) {
            return ModernRenderOutcome.SKIPPED;
        }

        final Color baseColor;
        if (colorArg != null) {
            baseColor = colorArg;
        } else {
            if (hullSprite == null) {
                return ModernRenderOutcome.SKIPPED;
            }
            baseColor = computeCoverBaseColor(hullSpec, hullStyle, hullSprite);
            if (baseColor == null) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
        }

        List<Vector2f> polygon = null;
        if (ship.getVisualBounds() != null) {
            polygon = Tesselator.getVertices(ship.getExactBounds());
            final Vector2f renderOff = acc.ssoptimizer$getRenderOffset();
            for (int i = 0, n = polygon.size(); i < n; i++) {
                final Vector2f v = polygon.get(i);
                Vector2f.sub(v, renderOff, v);
            }
        }

        final boolean stencilWriteOnly = pipeline.descriptor().stencilState().overrideParameters()
                && pipeline.descriptor().stencilState().func() == CompareFunc.NEVER;
        final BlendMode blendOverride = stencilWriteOnly
                ? BlendMode.DISABLED
                : (additive ? BlendMode.ADDITIVE : BlendMode.ALPHA);
        final List<WeaponSlot> allSlots = hullSpec.getAllWeaponSlots();
        boolean encodedAny = false;

        for (int i = 0, n = allSlots.size(); i < n; i++) {
            final WeaponSlot slot = allSlots.get(i);
            if (slot.isDecorative() || slot.isHidden() || slot.isBuiltIn()
                    || slot.isSystemSlot() || slot.isLaunchBay() || !slot.isWeaponSlot()) {
                continue;
            }
            if (variantSpec.getWeaponId(slot.getId()) != null) {
                continue;
            }
            final Sprite coverSprite = selectSlotCoverSprite(acc, slot.getSlotSize(), slot.getSlotType());
            if (coverSprite == null) {
                continue;
            }
            if (polygon != null && !VectorMathUtils.isPointInPolygon(slot.computeRelativePosition(0.0f), polygon)) {
                continue;
            }
            final Color drawColor;
            if (stencilWriteOnly) {
                drawColor = Color.WHITE;
            } else if (hullSprite == null) {
                drawColor = baseColor;
            } else {
                drawColor = computeSlotCoverColor(ship, hullSpec, hullStyle, hullSprite, coverSprite, baseColor);
                if (drawColor == null) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
            }
            final Vector2f rel = slot.computeRelativePosition(ship);
            final float angle = slot.computeMidArcAngle(ship) - 90.0f;
            final ModernRenderOutcome out = ModernSpriteGeometry.emitSpriteAtCenter(
                    encoder, pipeline, coverSprite, readyTexGen,
                    originX + rel.x, originY + rel.y,
                    -1.0f, -1.0f, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                    angle, ModernSpriteGeometry.packColor(drawColor, alphaMult), blendOverride);
            if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= out == ModernRenderOutcome.ENCODED;
        }
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    private static @Nullable Sprite selectSlotCoverSprite(final ShipAccessor acc,
                                                          final WeaponAPI.@Nullable WeaponSize size,
                                                          final WeaponSlot.@Nullable WeaponSlotType type) {
        if (size == null || type == null) {
            return null;
        }
        final boolean turret = type == WeaponSlot.WeaponSlotType.TURRET;
        final boolean hardpoint = type == WeaponSlot.WeaponSlotType.HARDPOINT;
        return switch (size) {
            case SMALL -> turret ? acc.ssoptimizer$getSmallT() : (hardpoint ? acc.ssoptimizer$getSmallH() : null);
            case MEDIUM -> turret ? acc.ssoptimizer$getMediumT() : (hardpoint ? acc.ssoptimizer$getMediumH() : null);
            case LARGE -> turret ? acc.ssoptimizer$getLargeT() : (hardpoint ? acc.ssoptimizer$getLargeH() : null);
        };
    }

    private static @Nullable Color computeMatchedOverlayColor(final Ship ship, final Sprite hullSprite, final Sprite overlaySprite) {
        final TextureObject hullTex = hullSprite.getTexture();
        if (hullTex == null) {
            return Color.WHITE;
        }
        final ShipHullSpec hullSpec = ship.getHullSpec();
        final HullStyle hullStyle = ship.getHullStyle();
        final Color base = computeCoverBaseColor(hullSpec, hullStyle, hullSprite);
        if (base == null) {
            return null;
        }
        return computeSlotCoverColor(ship, hullSpec, hullStyle, hullSprite, overlaySprite, base);
    }

    private static @Nullable Color computeCoverBaseColor(final ShipHullSpec hullSpec,
                                                         final HullStyle hullStyle,
                                                         final Sprite hullSprite) {
        final Color explicit = hullSpec.getCoversColor();
        if (explicit != null) {
            return explicit;
        }
        final Color spriteColor = ((SpriteUvAccessor) hullSprite).ssoptimizer$getColor();
        final float shiftAmount = hullStyle.getCoversColorShiftAmount();
        if (shiftAmount > 0.0f && hullSprite.getTexture() != null) {
            final Color avg = ModernSpriteGeometry.peekAverageColor(hullSprite.getTexture());
            if (avg == null) {
                return null;
            }
            final float maxChannel = Math.max(avg.getRed(), Math.max(avg.getGreen(), avg.getBlue()));
            final Color normalized = maxChannel <= 0.0f
                    ? new Color(0, 0, 0, avg.getAlpha())
                    : RenderStateUtils.scaleColorClamped(avg, 255.0f / maxChannel);
            final Color shifted = RenderStateUtils.blendColors(Color.WHITE, normalized, shiftAmount);
            return RenderStateUtils.multiplyColors(spriteColor, shifted);
        }
        return spriteColor;
    }

    private static @Nullable Color computeSlotCoverColor(final Ship ship,
                                                         final ShipHullSpec hullSpec,
                                                         final HullStyle hullStyle,
                                                         final Sprite hullSprite,
                                                         final Sprite coverSprite,
                                                         final Color baseColor) {
        final Color hullColor = ((SpriteUvAccessor) hullSprite).ssoptimizer$getColor();
        if (hullSpec.getCoversColor() == null && hullStyle.isCoversMatchShipBrightness()) {
            final TextureObject hullTex = hullSprite.getTexture();
            final TextureObject coverTex = coverSprite.getTexture();
            if (hullTex != null && coverTex != null) {
                final Color hullUpper = ModernSpriteGeometry.peekUpperHalfColor(hullTex);
                final Color coverUpper = ModernSpriteGeometry.peekUpperHalfColor(coverTex);
                if (hullUpper == null || coverUpper == null) {
                    return null;
                }
                float shipBrightness = RenderStateUtils.maxChannelValue(hullUpper);
                if (ship.isHulk()) {
                    shipBrightness *= RenderStateUtils.maxChannelValue(hullColor);
                }
                final float coverBrightness = RenderStateUtils.maxChannelValue(coverUpper);
                final float scale = computeBrightnessMatchScale(shipBrightness, coverBrightness);
                return scale < 1.0f ? RenderStateUtils.scaleColorRgb(baseColor, scale) : baseColor;
            }
            return baseColor;
        }
        if (ship.isHulk()) {
            return RenderStateUtils.blendColors(baseColor, hullColor, 0.75f);
        }
        return baseColor;
    }

    /**
     * 计算槽位盖与 D-Hull 覆层匹配船体亮度时的缩放系数，返回 1.0f 表示不缩放。
     */
    public static float computeBrightnessMatchScale(final float shipBrightness, final float coverBrightness) {
        if (coverBrightness <= 0.0f) {
            return 1.0f;
        }
        return ((shipBrightness + coverBrightness) * 0.5f / coverBrightness) < 1.0f
                ? (shipBrightness / coverBrightness)
                : 1.0f;
    }

    private static ModernRenderOutcome encodeShipEngine(final ShipEngineController controller,
                                                        final float engineAlpha,
                                                        final float originX,
                                                        final float originY,
                                                        final long readyTexGen,
                                                        final CommandEncoder encoder) {
        if (controller == null || engineAlpha <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final ShipEngineControllerAccessor ecAcc = (ShipEngineControllerAccessor) controller;
        if (ecAcc.ssoptimizer$getState() == ShipEngineController.EngineControllerState.REPAIRING) {
            return ModernRenderOutcome.SKIPPED;
        }
        final Engine engine = ecAcc.ssoptimizer$getEngineGlow();
        if (engine == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        if (!(engine instanceof EngineBridge bridge) || !ShipEngineRenderToggle.isEnabled()) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        return EngineBatch.getInstance().tryEncodeWorldSpace(bridge, engineAlpha, originX, originY, readyTexGen, encoder);
    }

    private static Color computeAverageTintedColor(final Color averageColor, final Color imgColor) {
        final Color mul = RenderStateUtils.multiplyColors(averageColor, imgColor);
        final float maxChannel = Math.max(mul.getRed(), Math.max(mul.getGreen(), mul.getBlue()));
        if (maxChannel <= 0.0f) {
            return new Color(0, 0, 0, imgColor.getAlpha());
        }
        final Color scaled = RenderStateUtils.scaleColorClamped(mul, 255.0f / maxChannel);
        return RenderStateUtils.setAlpha(scaled, imgColor.getAlpha());
    }

    /**
     * 对应 {@code Ship.renderShadow(w, h, alpha)}：使用母舰船体精灵写模板 1，再绘制偏移后的战机阴影精灵。
     */
    private static ModernRenderOutcome encodeLaunchShadow(final ShipAccessor acc,
                                                          final float shipX,
                                                          final float shipY,
                                                          final float hullW,
                                                          final float hullH,
                                                          final float hullAngle,
                                                          final float sinceLaunch,
                                                          final float shadowAlpha,
                                                          final long readyTexGen,
                                                          final CommandEncoder encoder) {
        final Ship launchingShip = acc.ssoptimizer$getLaunchingShip();
        final Sprite shadowSprite = acc.ssoptimizer$getShadow();
        if (launchingShip == null || shadowSprite == null || shadowAlpha <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final Sprite carrierSprite = ((ShipAccessor) launchingShip).ssoptimizer$getSprite();
        if (carrierSprite == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final Vector2f carrierLoc = launchingShip.getLocation();
        final int carrierTexId = ModernSpriteGeometry.peekSpriteTextureId(carrierSprite, readyTexGen);
        if (carrierTexId < 0) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        if (carrierTexId == 0) {
            return ModernRenderOutcome.SKIPPED;
        }
        encoder.nextStencilRef();
        final ModernRenderOutcome maskOut = ModernSpriteGeometry.emitSpriteAtCenter(
                encoder,
                Standard2DPipelines.texturedWorldStencilWriteRefAlphaDiscard(),
                carrierSprite,
                readyTexGen,
                carrierLoc.x,
                carrierLoc.y,
                -1.0f,
                -1.0f,
                Float.NEGATIVE_INFINITY,
                Float.NEGATIVE_INFINITY,
                launchingShip.getFacing() - 90.0f,
                0xFFFFFFFF,
                BlendMode.DISABLED);
        if (maskOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        final float yOffset = Math.min(sinceLaunch * 75.0f, 112.5f);
        final int shadowAbgr = ModernSpriteGeometry.packColor(
                ((SpriteUvAccessor) shadowSprite).ssoptimizer$getColor(), shadowAlpha);
        return ModernSpriteGeometry.emitSpriteAtCenter(
                encoder,
                Standard2DPipelines.texturedWorldStencilEqualRef(),
                shadowSprite,
                readyTexGen,
                shipX,
                shipY - yOffset,
                hullW,
                hullH,
                Float.NEGATIVE_INFINITY,
                Float.NEGATIVE_INFINITY,
                hullAngle,
                shadowAbgr,
                null);
    }

}
