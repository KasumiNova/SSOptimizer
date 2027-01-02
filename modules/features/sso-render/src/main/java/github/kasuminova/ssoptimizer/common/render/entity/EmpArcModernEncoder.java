package github.kasuminova.ssoptimizer.common.render.entity;

import com.fs.graphics.Sprite;
import com.fs.graphics.TextureObject;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.api.combat.EmpArcEntityAPI;
import com.fs.starfarer.api.combat.ShipSystemSpecAPI;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.systems.EmpSystem;
import com.fs.starfarer.loading.specs.WeaponSlot;
import com.fs.starfarer.renderers.BeamRenderer;
import com.fs.starfarer.renderers.damage.Flicker;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.common.render.atlas.AtlasUvState;
import github.kasuminova.ssoptimizer.mixin.render.accessor.EmpArcGraphicAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.EmpSystemAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.SpriteUvAccessor;
import github.kasuminova.ssoptimizer.util.buffer.LittleEndianBytes;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.nio.ByteBuffer;
import java.util.List;

/**
 * {@code EmpSystem$EmpArcGraphic} 与 {@link EmpSystem} 的无副作用世界空间 Flare2D 编码器。
 * 支持单条编码以及同一槽位内连续多条电弧按 {@code fringe -> core -> glow} 三阶段合批编码。
 */
public final class EmpArcModernEncoder {

    private static final int   VERTEX_BYTES       = Standard2DPipelines.POS_UV_COLOR_SLOT_VERTEX_BYTES;
    private static final int   QUAD_BYTES         = VERTEX_BYTES * 4;
    private static final float DEFAULT_CORE_WIDTH = 15.0f;
    private static final float GLOW_BASE_SIZE     = 100.0f;
    private static final float INV_UV_TILE        = 1.0f / 128.0f;

    private EmpArcModernEncoder() {
    }

    public static void prepareMainThread(final EmpSystem.@Nullable EmpArcGraphic graphic) {
        if (graphic == null) {
            return;
        }
        final EmpArcGraphicAccessor acc = (EmpArcGraphicAccessor) graphic;
        ModernSpriteGeometry.prepareAtlasRemap(acc.ssoptimizer$getSprite());
    }

    public static void prepareEmpSystemMainThread(final @Nullable EmpSystem system) {
        if (system == null) {
            return;
        }
        final EmpSystemAccessor acc = (EmpSystemAccessor) system;
        ModernSpriteGeometry.prepareAtlasRemap(acc.ssoptimizer$getGlowSprite());
        prepareMainThread(acc.ssoptimizer$getGraphic());
    }

    public static boolean areTexturesReady(final EmpSystem.@Nullable EmpArcGraphic graphic, final long readyTexGen) {
        return textureFallbackReason(graphic, readyTexGen) == null;
    }

    public static @Nullable String textureFallbackReason(final EmpSystem.@Nullable EmpArcGraphic graphic, final long readyTexGen) {
        if (graphic == null) {
            return null;
        }
        final EmpArcGraphicAccessor acc = (EmpArcGraphicAccessor) graphic;
        final BeamRenderer.BeamVisual visual = acc.ssoptimizer$getBeamVisual();
        if (visual == null) {
            return "emparc:nullVisual";
        }
        final TextureObject fringeTex = visual.getFringeTexture();
        if (fringeTex != null && ModernSpriteGeometry.peekRawTextureId(fringeTex, readyTexGen) < 0) {
            return "emparc:fringeTexUnready";
        }
        final TextureObject coreTex = visual.getCoreTexture();
        if (coreTex != null && ModernSpriteGeometry.peekRawTextureId(coreTex, readyTexGen) < 0) {
            return "emparc:coreTexUnready";
        }
        if (acc.ssoptimizer$isRenderGlowAtStart() || acc.ssoptimizer$isRenderGlowAtEnd()) {
            final Sprite glow = acc.ssoptimizer$getSprite();
            if (glow != null) {
                if (((SpriteUvAccessor) glow).ssoptimizer$isTexClamp()) {
                    return "emparc:glowClamp";
                }
                if (ModernSpriteGeometry.peekSpriteTextureId(glow, readyTexGen) < 0) {
                    return "emparc:glowTexUnready";
                }
            }
        }
        return null;
    }

    public static boolean areEmpSystemTexturesReady(final @Nullable EmpSystem system, final long readyTexGen) {
        return empSystemTextureFallbackReason(system, readyTexGen) == null;
    }

    public static @Nullable String empSystemTextureFallbackReason(final @Nullable EmpSystem system, final long readyTexGen) {
        if (system == null || !system.isActive() || system.getEffectLevel() <= 0.0f) {
            return null;
        }
        final EmpSystemAccessor acc = (EmpSystemAccessor) system;
        final Sprite glowSprite = acc.ssoptimizer$getGlowSprite();
        if (glowSprite != null) {
            if (((SpriteUvAccessor) glowSprite).ssoptimizer$isTexClamp()) {
                return "ship:empSystem:glowClamp";
            }
            if (ModernSpriteGeometry.peekSpriteTextureId(glowSprite, readyTexGen) < 0) {
                return "ship:empSystem:glowTexUnready";
            }
        }
        final EmpSystem.EmpArcGraphic graphic = acc.ssoptimizer$getGraphic();
        if (acc.ssoptimizer$getTarget() != null && graphic != null) {
            final String reason = textureFallbackReason(graphic, readyTexGen);
            if (reason != null) {
                return "ship:empSystem:" + reason;
            }
        }
        return null;
    }

    public static int estimateWeight(final EmpSystem.@Nullable EmpArcGraphic graphic) {
        if (graphic == null) {
            return 4;
        }
        final List<Vector2f> points = ((EmpArcGraphicAccessor) graphic).ssoptimizer$getPoints();
        if (points == null) {
            return 4;
        }
        return Math.max(4, points.size() >>> 4);
    }

    /**
     * 对同一并行槽位内连续多条加法混合电弧执行三阶段合批编码（先全部 fringe、再全部 core、最后全部端点辉光），
     * 利用共享的 {@code BeamTextureType.SMOOTH} 与 {@code hit_glow.png} 贴图最大化合批收益。
     */
    public static ModernRenderOutcome encodeBatch(final ModernEntityPlan plan,
                                                  final int startIndex,
                                                  final int endIndex,
                                                  final long readyTexGen,
                                                  final CommandEncoder encoder) {
        if (endIndex <= startIndex) {
            return ModernRenderOutcome.SKIPPED;
        }
        // 前置校验所有电弧贴图，保证任一电弧未就绪时在写入任何顶点前直接返回回退。
        for (int i = startIndex; i < endIndex; i++) {
            final EmpArcModernEntity arc = (EmpArcModernEntity) plan.itemAt(i);
            final EmpSystem.EmpArcGraphic g = arc.ssoptimizer$empArcGraphic();
            if (g != null && !areTexturesReady(g, readyTexGen)) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
        }
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();
        final int maxQuadsPerDraw = Math.max(1, Standard2DPipelines.maxDrawBytes() / QUAD_BYTES);
        boolean encodedAny = false;

        // Pass 1: 全部电弧的 fringe 条带
        for (int i = startIndex; i < endIndex; i++) {
            final EmpArcModernEntity arc = (EmpArcModernEntity) plan.itemAt(i);
            final EmpSystem.EmpArcGraphic g = arc.ssoptimizer$empArcGraphic();
            if (g == null) {
                continue;
            }
            encodedAny |= encodeStripPass(g, arc.ssoptimizer$empArcFromX(), arc.ssoptimizer$empArcFromY(),
                    arc.ssoptimizer$empArcToX(), arc.ssoptimizer$empArcToY(), arc.ssoptimizer$empArcAlphaMult(),
                    true, readyTexGen, pipeline, maxQuadsPerDraw, encoder);
        }

        // Pass 2: 全部电弧的 core 条带
        for (int i = startIndex; i < endIndex; i++) {
            final EmpArcModernEntity arc = (EmpArcModernEntity) plan.itemAt(i);
            final EmpSystem.EmpArcGraphic g = arc.ssoptimizer$empArcGraphic();
            if (g == null) {
                continue;
            }
            encodedAny |= encodeStripPass(g, arc.ssoptimizer$empArcFromX(), arc.ssoptimizer$empArcFromY(),
                    arc.ssoptimizer$empArcToX(), arc.ssoptimizer$empArcToY(), arc.ssoptimizer$empArcAlphaMult(),
                    false, readyTexGen, pipeline, maxQuadsPerDraw, encoder);
        }

        // Pass 3: 全部电弧的两端辉光
        for (int i = startIndex; i < endIndex; i++) {
            final EmpArcModernEntity arc = (EmpArcModernEntity) plan.itemAt(i);
            final EmpSystem.EmpArcGraphic g = arc.ssoptimizer$empArcGraphic();
            if (g == null) {
                continue;
            }
            encodedAny |= encodeGlows(g, arc.ssoptimizer$empArcFromX(), arc.ssoptimizer$empArcFromY(),
                    arc.ssoptimizer$empArcToX(), arc.ssoptimizer$empArcToY(), arc.ssoptimizer$empArcAlphaMult(),
                    readyTexGen, pipeline, encoder);
        }

        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    public static ModernRenderOutcome encodeSingle(final EmpSystem.@Nullable EmpArcGraphic graphic,
                                                   final float fromX,
                                                   final float fromY,
                                                   final float toX,
                                                   final float toY,
                                                   final float alphaMult,
                                                   final long readyTexGen,
                                                   final CommandEncoder encoder) {
        if (graphic == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        if (!areTexturesReady(graphic, readyTexGen)) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();
        final int maxQuadsPerDraw = Math.max(1, Standard2DPipelines.maxDrawBytes() / QUAD_BYTES);
        boolean encodedAny = false;
        encodedAny |= encodeStripPass(graphic, fromX, fromY, toX, toY, alphaMult,
                true, readyTexGen, pipeline, maxQuadsPerDraw, encoder);
        encodedAny |= encodeStripPass(graphic, fromX, fromY, toX, toY, alphaMult,
                false, readyTexGen, pipeline, maxQuadsPerDraw, encoder);
        encodedAny |= encodeGlows(graphic, fromX, fromY, toX, toY, alphaMult,
                readyTexGen, pipeline, encoder);
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    public static ModernRenderOutcome encodeEmpSystem(final Ship ship,
                                                      final @Nullable EmpSystem system,
                                                      final CombatEngineLayers layer,
                                                      final float combinedAlpha,
                                                      final long readyTexGen,
                                                      final CommandEncoder encoder) {
        if (system == null || !system.isActive() || layer != CombatEngineLayers.ABOVE_SHIPS_AND_MISSILES_LAYER) {
            return ModernRenderOutcome.SKIPPED;
        }
        final float effectLevel = system.getEffectLevel();
        if (effectLevel <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final EmpSystemAccessor acc = (EmpSystemAccessor) system;
        final List<WeaponSlot> slots = acc.ssoptimizer$getSystemSlots();
        if (slots == null || slots.isEmpty()) {
            return ModernRenderOutcome.SKIPPED;
        }
        final WeaponSlot slot = slots.get(0);
        final Vector2f shipLoc = ship.getLocation();
        final Vector2f slotRel = slot.computeRelativePosition(ship);
        final float worldSlotX = shipLoc.x + slotRel.x;
        final float worldSlotY = shipLoc.y + slotRel.y;

        final Flicker flicker = acc.ssoptimizer$getFlicker();
        final float flickerAlpha = (flicker != null ? flicker.getAlpha() : 1.0f) * combinedAlpha;
        final float glowSize = 32.0f + 96.0f * effectLevel;
        final float pulse = flickerAlpha * (0.5f * effectLevel + (1.0f - 0.5f * effectLevel));

        final Sprite glowSprite = acc.ssoptimizer$getGlowSprite();
        final ShipSystemSpecAPI spec = system.getSpecAPI();
        final Color effectColor1 = spec != null ? spec.getEffectColor1() : Color.WHITE;

        boolean encodedAny = false;
        if (glowSprite != null) {
            final int outerAbgr = ModernSpriteGeometry.packColor(effectColor1,
                    0.75f * combinedAlpha * effectLevel * pulse);
            final ModernRenderOutcome out1 = ModernSpriteGeometry.emitSpriteAtCenter(
                    encoder, Standard2DPipelines.texturedWorldTriangles(), glowSprite, readyTexGen,
                    worldSlotX, worldSlotY, glowSize, glowSize, glowSize * 0.5f, glowSize * 0.5f,
                    0.0f, outerAbgr, BlendMode.ADDITIVE);
            if (out1 == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= out1 == ModernRenderOutcome.ENCODED;

            final float innerSize = glowSize * 0.25f;
            final int innerAbgr = ModernSpriteGeometry.packColor(Color.WHITE,
                    combinedAlpha * effectLevel * pulse);
            final ModernRenderOutcome out2 = ModernSpriteGeometry.emitSpriteAtCenter(
                    encoder, Standard2DPipelines.texturedWorldTriangles(), glowSprite, readyTexGen,
                    worldSlotX, worldSlotY, innerSize, innerSize, innerSize * 0.5f, innerSize * 0.5f,
                    0.0f, innerAbgr, BlendMode.ADDITIVE);
            if (out2 == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= out2 == ModernRenderOutcome.ENCODED;
        }

        final EmpSystem.EmpArcTarget target = acc.ssoptimizer$getTarget();
        final EmpSystem.EmpArcGraphic graphic = acc.ssoptimizer$getGraphic();
        if (target != null && graphic != null) {
            final Vector2f targetOffset = target.computeOffset(ship);
            if (targetOffset != null) {
                final float arcAlpha = Math.min(1.0f, flickerAlpha * 1.5f);
                final ModernRenderOutcome arcOut = encodeSingle(
                        graphic,
                        worldSlotX, worldSlotY,
                        shipLoc.x + targetOffset.x, shipLoc.y + targetOffset.y,
                        arcAlpha, readyTexGen, encoder);
                if (arcOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= arcOut == ModernRenderOutcome.ENCODED;
            }
        }
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    private static boolean encodeStripPass(final EmpSystem.EmpArcGraphic graphic,
                                           final float fromX,
                                           final float fromY,
                                           final float toX,
                                           final float toY,
                                           final float alphaMult,
                                           final boolean fringePass,
                                           final long readyTexGen,
                                           final RenderPipeline pipeline,
                                           final int maxQuadsPerDraw,
                                           final CommandEncoder encoder) {
        final EmpArcGraphicAccessor acc = (EmpArcGraphicAccessor) graphic;
        final List<Vector2f> points = acc.ssoptimizer$getPoints();
        if (points == null || points.size() < 2) {
            return false;
        }
        final float stripWidth;
        final Color color;
        final TextureObject tex;
        final BeamRenderer.BeamVisual visual = acc.ssoptimizer$getBeamVisual();
        if (visual == null) {
            return false;
        }
        if (fringePass) {
            stripWidth = acc.ssoptimizer$getWidth();
            // 原版 EmpArcGraphic.render 在 fringe 通道使用 coreColor、core 通道使用 fringeColor。
            color = acc.ssoptimizer$getCoreColor();
            tex = visual.getFringeTexture();
        } else {
            final float override = acc.ssoptimizer$getCoreWidthOverride();
            stripWidth = override >= 0.0f ? override : DEFAULT_CORE_WIDTH;
            if (stripWidth <= 0.0f) {
                return false;
            }
            color = acc.ssoptimizer$getFringeColor();
            tex = visual.getCoreTexture();
        }
        if (tex == null) {
            return false;
        }
        final int texId = ModernSpriteGeometry.peekRawTextureId(tex, readyTexGen);
        if (texId <= 0) {
            return false;
        }

        final float length = acc.ssoptimizer$getLength();
        final EmpArcEntityAPI.EmpArcParams params = acc.ssoptimizer$getParams();
        final int pointCount = points.size();
        final float brightSpotCenter = computeBrightSpotCenter(length, graphic.getFader());
        final float halfFull = length * params.brightSpotFullFraction * 0.5f;
        final float halfFade = length * params.brightSpotFadeFraction * 0.5f;
        final float minBright = params.nonBrightSpotMinBrightness;

        final long range = computeVisiblePointRange(pointCount, length, brightSpotCenter, halfFull, halfFade, minBright);
        final int startIdx = (int) (range >>> 32);
        final int endIdx = (int) range;
        final int totalSegments = endIdx - startIdx - 1;
        if (totalSegments <= 0) {
            return false;
        }

        final float dx = toX - fromX;
        final float dy = toY - fromY;
        final float dist = (float) Math.hypot(dx, dy);
        final float xScale = dist / Math.max(1.0f, length);
        final float cos = dist > 1e-6f ? dx / dist : 1.0f;
        final float sin = dist > 1e-6f ? dy / dist : 0.0f;
        final float axX = cos * xScale;
        final float axY = sin * xScale;
        final float halfW = stripWidth * 0.5f;
        final float offX = -sin * halfW;
        final float offY = cos * halfW;

        final float fadeScale = Math.max(params.minFadeOutMult, length / Math.max(1.0f, params.fadeOutDist));
        final boolean fadedOutAtStart = acc.ssoptimizer$isFadedOutAtStart();
        final Fader interpFader = acc.ssoptimizer$getInterpolateFader();
        final List<Vector2f> interpPoints = acc.ssoptimizer$getInterpolatedPoints();
        final boolean useInterp = interpFader != null && interpPoints != null && interpPoints.size() == pointCount;
        final float interpT = useInterp ? (float) Math.sqrt(interpFader.getBrightness()) : 0.0f;

        final int r = color != null ? color.getRed() : 255;
        final int g = color != null ? color.getGreen() : 255;
        final int b = color != null ? color.getBlue() : 255;
        final int baseColorAlpha = color != null ? color.getAlpha() : 255;
        final int rgbMask = (r & 0xFF) | ((g & 0xFF) << 8) | ((b & 0xFF) << 16);
        final int initialAlpha = ModernSpriteGeometry.clampByte((int) (baseColorAlpha * alphaMult));

        // 复刻原版 U 偏移：Pass 1 首点前无前驱，Pass 2 首点前残留 Pass 1 尾点。
        final float initialUOffset;
        if (fringePass) {
            initialUOffset = 0.0f;
        } else {
            final float prevEndX = samplePointX(points, interpPoints, useInterp, interpT, endIdx - 1);
            initialUOffset = -prevEndX * INV_UV_TILE;
        }

        int segStart = 0;
        while (segStart < totalSegments) {
            final int batchQuads = Math.min(totalSegments - segStart, maxQuadsPerDraw);
            final int basePointIdx = startIdx + segStart;
            encoder.drawQuads(pipeline, BlendMode.ADDITIVE, texId, batchQuads,
                    (dst, off) -> writeStripQuads(dst, off, points, interpPoints, useInterp, interpT,
                            basePointIdx, batchQuads, pointCount,
                            fromX, fromY, axX, axY, sin, cos, offX, offY,
                            initialUOffset, rgbMask, baseColorAlpha, initialAlpha, alphaMult,
                            fadedOutAtStart, fadeScale, brightSpotCenter, halfFull, halfFade, minBright));
            segStart += batchQuads;
        }
        return true;
    }

    private static void writeStripQuads(final ByteBuffer dst,
                                        final int off,
                                        final List<Vector2f> points,
                                        final @Nullable List<Vector2f> interpPoints,
                                        final boolean useInterp,
                                        final float interpT,
                                        final int firstPointIdx,
                                        final int quadCount,
                                        final int pointCount,
                                        final float fromX,
                                        final float fromY,
                                        final float axX,
                                        final float axY,
                                        final float sin,
                                        final float cos,
                                        final float offX,
                                        final float offY,
                                        final float initialUOffset,
                                        final int rgbMask,
                                        final int baseColorAlpha,
                                        final int initialAlpha,
                                        final float alphaMult,
                                        final boolean fadedOutAtStart,
                                        final float fadeScale,
                                        final float brightSpotCenter,
                                        final float halfFull,
                                        final float halfFade,
                                        final float minBright) {
        final byte @Nullable [] arr = LittleEndianBytes.isLittleEndianHeap(dst) ? dst.array() : null;
        int cursor = arr != null
                ? LittleEndianBytes.checkHeapSliceBounds(dst, off, quadCount * QUAD_BYTES)
                : off;

        float p0x = samplePointX(points, interpPoints, useInterp, interpT, firstPointIdx);
        float p0y = samplePointY(points, interpPoints, useInterp, interpT, firstPointIdx);
        float u0 = initialUOffset + p0x * INV_UV_TILE;
        int curAlpha = computePointAlpha(firstPointIdx + 1, pointCount, p0x, baseColorAlpha, alphaMult,
                fadedOutAtStart, fadeScale, brightSpotCenter, halfFull, halfFade, minBright, initialAlpha);
        int abgr0 = rgbMask | (curAlpha << 24);
        float cx0 = fromX + axX * p0x - sin * p0y;
        float cy0 = fromY + axY * p0x + cos * p0y;
        float bx0 = cx0 - offX;
        float by0 = cy0 - offY;
        float tx0 = cx0 + offX;
        float ty0 = cy0 + offY;

        for (int q = 0; q < quadCount; q++) {
            final int nextIdx = firstPointIdx + q + 1;
            final float p1x = samplePointX(points, interpPoints, useInterp, interpT, nextIdx);
            final float p1y = samplePointY(points, interpPoints, useInterp, interpT, nextIdx);
            final float u1 = initialUOffset + p1x * INV_UV_TILE;
            curAlpha = computePointAlpha(nextIdx + 1, pointCount, p1x, baseColorAlpha, alphaMult,
                    fadedOutAtStart, fadeScale, brightSpotCenter, halfFull, halfFade, minBright, curAlpha);
            final int abgr1 = rgbMask | (curAlpha << 24);
            final float cx1 = fromX + axX * p1x - sin * p1y;
            final float cy1 = fromY + axY * p1x + cos * p1y;
            final float bx1 = cx1 - offX;
            final float by1 = cy1 - offY;
            final float tx1 = cx1 + offX;
            final float ty1 = cy1 + offY;

            if (arr != null) {
                Standard2DPipelines.putPosUvColorSlot0(arr, cursor, bx0, by0, u0, 0.0f, abgr0);
                Standard2DPipelines.putPosUvColorSlot0(arr, cursor + VERTEX_BYTES, tx0, ty0, u0, 1.0f, abgr0);
                Standard2DPipelines.putPosUvColorSlot0(arr, cursor + VERTEX_BYTES * 2, tx1, ty1, u1, 1.0f, abgr1);
                Standard2DPipelines.putPosUvColorSlot0(arr, cursor + VERTEX_BYTES * 3, bx1, by1, u1, 0.0f, abgr1);
            } else {
                writeTexVertex(dst, cursor, bx0, by0, u0, 0.0f, abgr0);
                writeTexVertex(dst, cursor + VERTEX_BYTES, tx0, ty0, u0, 1.0f, abgr0);
                writeTexVertex(dst, cursor + VERTEX_BYTES * 2, tx1, ty1, u1, 1.0f, abgr1);
                writeTexVertex(dst, cursor + VERTEX_BYTES * 3, bx1, by1, u1, 0.0f, abgr1);
            }
            cursor += QUAD_BYTES;

            u0 = u1;
            abgr0 = abgr1;
            bx0 = bx1;
            by0 = by1;
            tx0 = tx1;
            ty0 = ty1;
        }
    }

    private static boolean encodeGlows(final EmpSystem.EmpArcGraphic graphic,
                                       final float fromX,
                                       final float fromY,
                                       final float toX,
                                       final float toY,
                                       final float alphaMult,
                                       final long readyTexGen,
                                       final RenderPipeline pipeline,
                                       final CommandEncoder encoder) {
        final EmpArcGraphicAccessor acc = (EmpArcGraphicAccessor) graphic;
        final boolean atEnd = acc.ssoptimizer$isRenderGlowAtEnd();
        final boolean atStart = acc.ssoptimizer$isRenderGlowAtStart();
        if (!atEnd && !atStart) {
            return false;
        }
        final List<Vector2f> points = acc.ssoptimizer$getPoints();
        if (points == null || points.isEmpty()) {
            return false;
        }
        final Sprite glowSprite = acc.ssoptimizer$getSprite();
        if (glowSprite == null) {
            return false;
        }
        final int texId = ModernSpriteGeometry.peekSpriteTextureId(glowSprite, readyTexGen);
        if (texId <= 0) {
            return false;
        }
        final AtlasUvState uv = (AtlasUvState) glowSprite;
        final float u0 = uv.ssoptimizer$rawTexX();
        final float v0 = uv.ssoptimizer$rawTexY();
        final float u1 = u0 + uv.ssoptimizer$rawTexWidth();
        final float v1 = v0 + uv.ssoptimizer$rawTexHeight();

        final float length = acc.ssoptimizer$getLength();
        final EmpArcEntityAPI.EmpArcParams params = acc.ssoptimizer$getParams();
        final float brightSpotCenter = computeBrightSpotCenter(length, graphic.getFader());
        final float halfFull = length * params.brightSpotFullFraction * 0.5f;
        final float halfFade = length * params.brightSpotFadeFraction * 0.5f;
        final float minBright = params.nonBrightSpotMinBrightness;

        final float startBright = brightSpotCenter >= 0.0f
                ? computeBrightSpotMult(Math.abs(brightSpotCenter), halfFull, halfFade, minBright)
                : 1.0f;
        final float endBright = brightSpotCenter >= 0.0f
                ? computeBrightSpotMult(Math.abs(brightSpotCenter - length), halfFull, halfFade, minBright)
                : 1.0f;

        final float dx = toX - fromX;
        final float dy = toY - fromY;
        final float dist = (float) Math.hypot(dx, dy);
        final float xScale = dist / Math.max(1.0f, length);
        final float cos = dist > 1e-6f ? dx / dist : 1.0f;
        final float sin = dist > 1e-6f ? dy / dist : 0.0f;

        final Color glowColor = params.glowColorOverride != null
                ? params.glowColorOverride
                : acc.ssoptimizer$getCoreColor();
        final float sizeScale = GLOW_BASE_SIZE * params.glowSizeMult;
        final int quadCount = (atEnd ? 2 : 0) + (atStart ? 2 : 0);

        final Vector2f endPt = atEnd ? points.get(points.size() - 1) : null;
        final Vector2f startPt = atStart ? points.get(0) : null;
        final float endWorldX = endPt != null ? fromX + cos * (endPt.x * xScale) - sin * endPt.y : 0.0f;
        final float endWorldY = endPt != null ? fromY + sin * (endPt.x * xScale) + cos * endPt.y : 0.0f;
        final float startWorldX = startPt != null ? fromX + cos * (startPt.x * xScale) - sin * startPt.y : 0.0f;
        final float startWorldY = startPt != null ? fromY + sin * (startPt.x * xScale) + cos * startPt.y : 0.0f;
        final float endAlpha = alphaMult * params.glowAlphaMult * endBright;
        final float startAlpha = alphaMult * params.glowAlphaMult * startBright;

        final int endOuterAbgr = atEnd ? ModernSpriteGeometry.packColor(glowColor, endAlpha) : 0;
        final int endInnerAbgr = atEnd ? ModernSpriteGeometry.packColor(Color.WHITE, endAlpha) : 0;
        final int startOuterAbgr = atStart ? ModernSpriteGeometry.packColor(glowColor, startAlpha) : 0;
        final int startInnerAbgr = atStart ? ModernSpriteGeometry.packColor(Color.WHITE, startAlpha) : 0;

        encoder.drawQuads(pipeline, BlendMode.ADDITIVE, texId, quadCount, (dst, off) -> {
            final byte @Nullable [] arr = LittleEndianBytes.isLittleEndianHeap(dst) ? dst.array() : null;
            int cursor = arr != null
                    ? LittleEndianBytes.checkHeapSliceBounds(dst, off, quadCount * QUAD_BYTES)
                    : off;
            if (atEnd) {
                cursor = writeSquareGlow(dst, arr, cursor, endWorldX, endWorldY,
                        sizeScale * 0.5f, cos, sin, u0, v0, u1, v1, endOuterAbgr);
                cursor = writeSquareGlow(dst, arr, cursor, endWorldX, endWorldY,
                        sizeScale * 0.125f, cos, sin, u0, v0, u1, v1, endInnerAbgr);
            }
            if (atStart) {
                cursor = writeSquareGlow(dst, arr, cursor, startWorldX, startWorldY,
                        sizeScale * 0.25f, cos, sin, u0, v0, u1, v1, startOuterAbgr);
                writeSquareGlow(dst, arr, cursor, startWorldX, startWorldY,
                        sizeScale * 0.0625f, cos, sin, u0, v0, u1, v1, startInnerAbgr);
            }
        });
        return true;
    }

    private static int writeSquareGlow(final ByteBuffer dst,
                                       final byte @Nullable [] arr,
                                       final int cursor,
                                       final float cx,
                                       final float cy,
                                       final float halfSize,
                                       final float cos,
                                       final float sin,
                                       final float u0,
                                       final float v0,
                                       final float u1,
                                       final float v1,
                                       final int abgr) {
        final float rx = cos * halfSize;
        final float ry = sin * halfSize;
        final float ux = -sin * halfSize;
        final float uy = cos * halfSize;
        final float x0 = cx - rx - ux;
        final float y0 = cy - ry - uy;
        final float x1 = cx - rx + ux;
        final float y1 = cy - ry + uy;
        final float x2 = cx + rx + ux;
        final float y2 = cy + ry + uy;
        final float x3 = cx + rx - ux;
        final float y3 = cy + ry - uy;
        if (arr != null) {
            Standard2DPipelines.putPosUvColorSlot0(arr, cursor, x0, y0, u0, v0, abgr);
            Standard2DPipelines.putPosUvColorSlot0(arr, cursor + VERTEX_BYTES, x1, y1, u0, v1, abgr);
            Standard2DPipelines.putPosUvColorSlot0(arr, cursor + VERTEX_BYTES * 2, x2, y2, u1, v1, abgr);
            Standard2DPipelines.putPosUvColorSlot0(arr, cursor + VERTEX_BYTES * 3, x3, y3, u1, v0, abgr);
        } else {
            writeTexVertex(dst, cursor, x0, y0, u0, v0, abgr);
            writeTexVertex(dst, cursor + VERTEX_BYTES, x1, y1, u0, v1, abgr);
            writeTexVertex(dst, cursor + VERTEX_BYTES * 2, x2, y2, u1, v1, abgr);
            writeTexVertex(dst, cursor + VERTEX_BYTES * 3, x3, y3, u1, v0, abgr);
        }
        return cursor + QUAD_BYTES;
    }

    private static float samplePointX(final List<Vector2f> points,
                                      final @Nullable List<Vector2f> interpPoints,
                                      final boolean useInterp,
                                      final float interpT,
                                      final int idx) {
        final float x = points.get(idx).x;
        if (!useInterp || interpPoints == null) {
            return x;
        }
        return x + (interpPoints.get(idx).x - x) * interpT;
    }

    private static float samplePointY(final List<Vector2f> points,
                                      final @Nullable List<Vector2f> interpPoints,
                                      final boolean useInterp,
                                      final float interpT,
                                      final int idx) {
        final float y = points.get(idx).y;
        if (!useInterp || interpPoints == null) {
            return y;
        }
        return y + (interpPoints.get(idx).y - y) * interpT;
    }

    private static float computeBrightSpotCenter(final float length, final @Nullable Fader pulseFader) {
        if (pulseFader == null) {
            return -1.0f;
        }
        float b = (float) Math.sqrt(pulseFader.getBrightness() * 1.5f);
        if (b > 1.2f) {
            b = 1.2f;
        }
        return length * b;
    }

    static float computeBrightSpotMult(final float distance,
                                       final float halfFull,
                                       final float halfFade,
                                       final float minBright) {
        if (distance <= halfFull) {
            return 1.0f;
        }
        if (halfFade <= 0.0f) {
            return minBright;
        }
        final float mult = 1.0f - (distance - halfFull) / halfFade;
        return Math.max(minBright, mult);
    }

    /**
     * 计算亮斑窗口裁剪后的点区间 {@code [startIdx, endIdx)}，高 32 位为 {@code startIdx}，低 32 位为 {@code endIdx}。
     */
    static long computeVisiblePointRange(final int pointCount,
                                         final float length,
                                         final float brightSpotCenter,
                                         final float halfFull,
                                         final float halfFade,
                                         final float minBright) {
        int start = 0;
        int end = pointCount;
        if (brightSpotCenter >= 0.0f && minBright <= 0.0f && pointCount > 0 && length > 0.0f) {
            final float startFrac = (brightSpotCenter - halfFull - halfFade) / length;
            final float endFrac = (brightSpotCenter + halfFull + halfFade) / length;
            start = Math.max(0, Math.round(startFrac * pointCount) - 4);
            end = Math.min(pointCount, Math.round(endFrac * pointCount) + 4);
        }
        return (((long) start) << 32) | (end & 0xFFFFFFFFL);
    }

    /**
     * 按原版 {@code EmpArcGraphic.render} 精确规则计算第 {@code oneBasedIndex} 个折点的有效 alpha（0..255）。
     */
    static int computePointAlpha(final int oneBasedIndex,
                                 final int pointCount,
                                 final float pointX,
                                 final int baseColorAlpha,
                                 final float alphaMult,
                                 final boolean fadedOutAtStart,
                                 final float fadeScale,
                                 final float brightSpotCenter,
                                 final float halfFull,
                                 final float halfFade,
                                 final float minBright,
                                 final int previousAlpha) {
        int alpha = -1;
        if (fadedOutAtStart) {
            float f = ((float) (oneBasedIndex - 1) / Math.max(1.0f, pointCount - 1)) * fadeScale;
            if (f > 1.0f) {
                f = 1.0f;
            }
            alpha = ModernSpriteGeometry.clampByte(
                    Math.round(f * (baseColorAlpha / 255.0f) * alphaMult * 255.0f));
        }
        if (oneBasedIndex == pointCount && pointCount > 10) {
            alpha = 0;
        }
        if (fadedOutAtStart && pointCount > 10) {
            if (oneBasedIndex == pointCount - 1) {
                alpha = (int) (64.0f * baseColorAlpha / 255.0f * alphaMult);
            } else if (oneBasedIndex == pointCount - 2) {
                alpha = (int) (128.0f * baseColorAlpha / 255.0f * alphaMult);
            } else if (oneBasedIndex == pointCount - 3) {
                alpha = (int) (192.0f * baseColorAlpha / 255.0f * alphaMult);
            }
        }
        if (brightSpotCenter >= 0.0f) {
            if (alpha < 0) {
                alpha = 255;
            }
            final float mult = computeBrightSpotMult(
                    Math.abs(brightSpotCenter - pointX), halfFull, halfFade, minBright);
            alpha = (int) (alpha * alphaMult * mult);
        }
        return alpha >= 0 ? ModernSpriteGeometry.clampByte(alpha) : previousAlpha;
    }

    private static void writeTexVertex(final ByteBuffer dst,
                                       final int off,
                                       final float x,
                                       final float y,
                                       final float u,
                                       final float v,
                                       final int abgr) {
        dst.putFloat(off, x);
        dst.putFloat(off + 4, y);
        dst.putFloat(off + 8, u);
        dst.putFloat(off + 12, v);
        dst.putInt(off + 16, abgr);
        dst.putFloat(off + 20, 0.0f);
    }

}
