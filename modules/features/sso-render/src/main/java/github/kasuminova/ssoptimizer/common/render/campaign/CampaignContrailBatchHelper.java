package github.kasuminova.ssoptimizer.common.render.campaign;

import com.fs.starfarer.campaign.fleet.ContrailEngineV2;
import com.fs.starfarer.loading.specs.EngineSlot;
import github.kasuminova.ssoptimizer.bridge.draw.CampaignArrayDraw;
import github.kasuminova.ssoptimizer.bridge.state.GlDispatch;
import org.lwjgl.opengl.GL11;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.List;
import java.util.Map;

public final class CampaignContrailBatchHelper {
    private static final int    MAX_VERTICES              = 262_144;
    private static final int    MAX_PAIRS                 = MAX_VERTICES / 2;
    private static final float  V_MIN                     = 0.01f;
    private static final float  V_MAX                     = 0.99f;
    private static final int    GL_SRC_ALPHA              = 770;
    private static final int    GL_ONE                    = 1;
    private static final int    GL_ONE_MINUS_SRC_ALPHA    = 771;
    private static final float  FULL_BRIGHTNESS_LENGTH    = 50.0f;
    private static final float  FULL_BRIGHTNESS_LENGTH_SQ = FULL_BRIGHTNESS_LENGTH * FULL_BRIGHTNESS_LENGTH;
    private static final int    MAX_ESTIMATED_PAIRS       = 4096;
    private static final int    TRAIL_STRIDE              = 6;
    private static final Object UNSET_BLEND               = new Object();

    private static final ThreadLocal<DirectPairs> DIRECT = ThreadLocal.withInitial(DirectPairs::new);
    private static final ThreadLocal<QueuedPairs> QUEUED = ThreadLocal.withInitial(QueuedPairs::new);

    private CampaignContrailBatchHelper() {
    }

    public static void renderContrails(Map<Object, ContrailEngineV2.Contrail> contrails, float alphaMult) {
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        if (contrails.isEmpty()) {
            return;
        }

        final boolean useQueued = GlDispatch.canSubmitOwnedDraw();
        final QueuedPairs queued;
        final DirectPairs direct;
        if (useQueued) {
            queued = QUEUED.get();
            queued.reset(estimatePairCount(contrails));
            direct = null;
        } else {
            queued = null;
            direct = DIRECT.get();
            direct.beginStrip();
        }

        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        try {
            GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
            GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
            GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);

            ContrailEngineV2.ContrailPoint fadeSource = null;
            Object activeBlend = UNSET_BLEND;
            boolean textureBound = false;
            for (ContrailEngineV2.Contrail contrail : contrails.values()) {
                EngineSlot.BlendMode blend = contrail.blendMode;
                if (activeBlend != blend) {
                    if (useQueued) {
                        queued.flush();
                    } else {
                        direct.flush();
                    }
                    applyBlendMode(blend);
                    activeBlend = blend;
                }

                if (contrail.points.size() > 1) {
                    if (!textureBound) {
                        contrail.tex.bind();
                        textureBound = true;
                    }
                    fadeSource = useQueued
                            ? encodeContrailQueued(contrail, alphaMult, fadeSource, queued)
                            : encodeContrail(contrail, alphaMult, fadeSource, direct);
                } else {
                    for (ContrailEngineV2.ContrailPoint point : contrail.points) {
                        point.maxBrightness = 0.0f;
                    }
                }
            }

            if (useQueued) {
                queued.flush();
                queued.restoreCurrentColor();
            } else {
                direct.flush();
                direct.restoreCurrentColor();
            }
        } finally {
            GL11.glPopClientAttrib();
        }
    }

    static ContrailEngineV2.ContrailPoint encodeContrail(ContrailEngineV2.Contrail contrail,
                                                         float alphaMult,
                                                         ContrailEngineV2.ContrailPoint fadeSource) {
        return encodeContrail(contrail, alphaMult, fadeSource, DIRECT.get());
    }

    static ContrailEngineV2.ContrailPoint encodeContrailQueued(final ContrailEngineV2.Contrail contrail,
                                                               final float alphaMult,
                                                               final ContrailEngineV2.ContrailPoint initialFadeSource,
                                                               final QueuedPairs queued) {
        final List<ContrailEngineV2.ContrailPoint> points = contrail.points;
        final int size = points.size();
        if (size == 0) {
            return initialFadeSource;
        }
        final Vector2f lastPoint = contrail.lastPoint;
        final int neededPairs = size + (lastPoint != null ? 1 : 0);
        // 单条尾迹点数超过批次上限时回退逐点写入路径，正常尾迹走预留直写热路径。
        if (neededPairs + 1 > MAX_PAIRS) {
            return encodeContrail(contrail, alphaMult, initialFadeSource, queued);
        }

        final Color color = contrail.color;
        final int rgbMask = (color.getRed() << 24) | (color.getGreen() << 16) | (color.getBlue() << 8);
        final int baseAlpha = color.getAlpha();

        final CampaignTrailPairs batch = queued.prepareBatchForContrail(neededPairs);
        final float[] pts = batch.pointsArray();
        final int[] cols = batch.colorsArray();
        int pairIdx = batch.size();
        int lastColor = 0;

        ContrailEngineV2.ContrailPoint fadeSource = initialFadeSource;
        float fadeSrcX = 0.0f;
        float fadeSrcY = 0.0f;
        boolean fadeSrcFastFull = false;
        float fadeSrcRatio = 1.0f;
        if (fadeSource != null) {
            fadeSrcX = fadeSource.point.x;
            fadeSrcY = fadeSource.point.y;
            fadeSrcFastFull = fadeSource.origMax <= 0.0f || fadeSource.maxBrightness <= fadeSource.origMax;
            fadeSrcRatio = fadeSource.origMax > 0.0f
                    ? (1.0f - fadeSource.maxBrightness / fadeSource.origMax)
                    : 1.0f;
        }

        ContrailEngineV2.ContrailPoint prev = null;
        float prevX = 0.0f;
        float prevY = 0.0f;
        float prevPx = 0.0f;
        float prevPy = 0.0f;
        float prevW = 0.0f;
        boolean prevIntersectValid = false;
        boolean prevIntersectResult = false;

        ContrailEngineV2.ContrailPoint cur = points.get(0);
        float curX = cur.point.x;
        float curY = cur.point.y;
        float curPx = cur.perp.x;
        float curPy = cur.perp.y;
        float curW = cur.width;

        for (int i = 0; i < size; i++) {
            final ContrailEngineV2.ContrailPoint next;
            final float nextX;
            final float nextY;
            final float nextPx;
            final float nextPy;
            final float nextW;
            if (i + 1 < size) {
                next = points.get(i + 1);
                nextX = next.point.x;
                nextY = next.point.y;
                nextPx = next.perp.x;
                nextPy = next.perp.y;
                nextW = next.width;
            } else {
                next = null;
                nextX = 0.0f;
                nextY = 0.0f;
                nextPx = 0.0f;
                nextPy = 0.0f;
                nextW = 0.0f;
            }

            if (cur.fadeOut && cur.maxBrightness == 0.0f) {
                fadeSource = cur;
                fadeSrcX = curX;
                fadeSrcY = curY;
                fadeSrcFastFull = true;
                fadeSrcRatio = 1.0f;
                if (0.0f < cur.lastProximityMult) {
                    cur.lastProximityMult = 0.0f;
                }

                final int p = pairIdx * TRAIL_STRIDE;
                pts[p] = curX;
                pts[p + 1] = curY;
                pts[p + 2] = curPx;
                pts[p + 3] = curPy;
                pts[p + 4] = curW * 0.5f;
                pts[p + 5] = cur.texCoord;
                lastColor = rgbMask;
                cols[pairIdx++] = lastColor;

                prev = cur;
                prevX = curX;
                prevY = curY;
                prevPx = curPx;
                prevPy = curPy;
                prevW = curW;
                prevIntersectValid = false;
                cur = next;
                curX = nextX;
                curY = nextY;
                curPx = nextPx;
                curPy = nextPy;
                curW = nextW;
                continue;
            }

            float fadeWindow = 0.1f;
            float elapsed = cur.elapsed;
            if (elapsed > cur.elapsedWhenFadeOut) {
                elapsed = cur.elapsedWhenFadeOut;
            }
            final float duration = cur.duration;
            final float halfDuration = duration * 0.5f;
            if (fadeWindow > halfDuration) {
                fadeWindow = halfDuration;
            }
            float brightness = elapsed < fadeWindow
                    ? elapsed / fadeWindow
                    : (duration - elapsed) / (duration - fadeWindow);
            if (brightness > 1.0f) {
                brightness = 1.0f;
            }
            brightness *= alphaMult;

            boolean nextIntersectValidForNextIter = false;
            boolean nextIntersectResultForNextIter = false;

            if (!cur.fadeOut && next != null) {
                final float ndx = nextX - curX;
                final float ndy = nextY - curY;
                final float nextRadSum = (curW + nextW) * 0.75f;
                boolean nextIntersects = false;
                boolean curVecReady = false;
                float curUx = 0.0f;
                float curUy = 0.0f;

                if (ndx * ndx + ndy * ndy <= nextRadSum * nextRadSum) {
                    final float curExt = curW * 0.75f;
                    curUx = curPx * curExt;
                    curUy = curPy * curExt;
                    curVecReady = true;
                    final float nextExt = nextW * 0.75f;
                    final float nextUx = nextPx * nextExt;
                    final float nextUy = nextPy * nextExt;
                    final float denom = curUx * nextUy - curUy * nextUx;
                    final float crossV = ndx * nextUy - ndy * nextUx;
                    final float crossU = ndx * curUy - ndy * curUx;
                    if (denom != 0.0f) {
                        final float absDenom = Math.abs(denom);
                        nextIntersects = Math.abs(crossV) <= absDenom && Math.abs(crossU) <= absDenom;
                        nextIntersectValidForNextIter = true;
                        nextIntersectResultForNextIter = nextIntersects;
                    } else if (crossV == 0.0f && crossU == 0.0f) {
                        nextIntersects = collinearCenteredSegmentsOverlap(ndx, ndy, curUx, curUy, nextUx, nextUy);
                    } else {
                        nextIntersectValidForNextIter = true;
                        nextIntersectResultForNextIter = false;
                    }
                } else {
                    nextIntersectValidForNextIter = true;
                    nextIntersectResultForNextIter = false;
                }

                if (nextIntersects) {
                    markFadeOut(cur);
                } else if (prev != null) {
                    boolean prevIntersects;
                    if (prevIntersectValid) {
                        prevIntersects = prevIntersectResult;
                    } else {
                        final float pdx = prevX - curX;
                        final float pdy = prevY - curY;
                        final float prevRadSum = (curW + prevW) * 0.75f;
                        if (pdx * pdx + pdy * pdy <= prevRadSum * prevRadSum) {
                            if (!curVecReady) {
                                final float curExt = curW * 0.75f;
                                curUx = curPx * curExt;
                                curUy = curPy * curExt;
                            }
                            final float prevExt = prevW * 0.75f;
                            prevIntersects = centeredSegmentsIntersect(
                                    pdx, pdy, curUx, curUy, prevPx * prevExt, prevPy * prevExt);
                        } else {
                            prevIntersects = false;
                        }
                    }
                    if (prevIntersects) {
                        markFadeOut(cur);
                    }

                    if (brightness > 0.0f) {
                        final float toPrevX = prevX - curX;
                        final float toPrevY = prevY - curY;
                        if (toPrevX * ndx + toPrevY * ndy > 0.0f) {
                            markFadeOut(cur);
                        }
                    }
                }
            }

            if (i == 0) {
                brightness = 0.0f;
            }

            if (cur.fadeOut) {
                fadeSource = cur;
                fadeSrcX = curX;
                fadeSrcY = curY;
                fadeSrcFastFull = cur.origMax <= 0.0f || cur.maxBrightness <= cur.origMax;
                fadeSrcRatio = cur.origMax > 0.0f
                        ? (1.0f - cur.maxBrightness / cur.origMax)
                        : 1.0f;
            }
            if (fadeSource != null) {
                final float dx = curX - fadeSrcX;
                final float dy = curY - fadeSrcY;
                final float distSq = dx * dx + dy * dy;
                final float mult;
                if (distSq >= FULL_BRIGHTNESS_LENGTH_SQ && fadeSrcFastFull) {
                    mult = 1.0f;
                } else {
                    final float dist = (float) Math.sqrt(distSq);
                    mult = 1.0f - fadeSrcRatio + fadeSrcRatio * Math.min(1.0f, dist / FULL_BRIGHTNESS_LENGTH);
                }
                final float finalMult = mult > cur.lastProximityMult ? cur.lastProximityMult : mult;
                cur.lastProximityMult = finalMult;
                brightness *= finalMult;
            }

            final int alpha = (int) (baseAlpha * cur.maxBrightness * brightness);
            final int p = pairIdx * TRAIL_STRIDE;
            pts[p] = curX;
            pts[p + 1] = curY;
            pts[p + 2] = curPx;
            pts[p + 3] = curPy;
            pts[p + 4] = curW * 0.5f;
            pts[p + 5] = cur.texCoord;
            lastColor = rgbMask | (alpha & 0xFF);
            cols[pairIdx++] = lastColor;

            prev = cur;
            prevX = curX;
            prevY = curY;
            prevPx = curPx;
            prevPy = curPy;
            prevW = curW;
            prevIntersectValid = nextIntersectValidForNextIter;
            prevIntersectResult = nextIntersectResultForNextIter;
            cur = next;
            curX = nextX;
            curY = nextY;
            curPx = nextPx;
            curPy = nextPy;
            curW = nextW;
        }

        if (lastPoint != null) {
            final int p = pairIdx * TRAIL_STRIDE;
            pts[p] = lastPoint.x;
            pts[p + 1] = lastPoint.y;
            pts[p + 2] = prevPx;
            pts[p + 3] = prevPy;
            pts[p + 4] = prevW * 0.25f;
            pts[p + 5] = prev.texCoord;
            lastColor = rgbMask;
            cols[pairIdx++] = lastColor;
        }

        batch.commitSize(pairIdx);
        queued.recordLastColor(lastColor);
        return fadeSource;
    }

    private static ContrailEngineV2.ContrailPoint encodeContrail(ContrailEngineV2.Contrail contrail,
            float alphaMult, ContrailEngineV2.ContrailPoint fadeSource, Pairs output) {
        List<ContrailEngineV2.ContrailPoint> points = contrail.points;
        int size = points.size();
        if (size == 0) {
            return fadeSource;
        }
        Color color = contrail.color;
        int red = color.getRed();
        int green = color.getGreen();
        int blue = color.getBlue();
        int baseAlpha = color.getAlpha();

        output.join();

        float fadeSrcX = 0.0f;
        float fadeSrcY = 0.0f;
        boolean fadeSrcFastFull = false;
        float fadeSrcRatio = 1.0f;
        if (fadeSource != null) {
            fadeSrcX = fadeSource.point.x;
            fadeSrcY = fadeSource.point.y;
            fadeSrcFastFull = fadeSource.origMax <= 0.0f || fadeSource.maxBrightness <= fadeSource.origMax;
            fadeSrcRatio = fadeSource.origMax > 0.0f
                    ? (1.0f - fadeSource.maxBrightness / fadeSource.origMax)
                    : 1.0f;
        }

        ContrailEngineV2.ContrailPoint prev = null;
        float prevX = 0.0f;
        float prevY = 0.0f;
        float prevPx = 0.0f;
        float prevPy = 0.0f;
        float prevW = 0.0f;
        boolean prevIntersectValid = false;
        boolean prevIntersectResult = false;

        ContrailEngineV2.ContrailPoint cur = points.get(0);
        float curX = cur.point.x;
        float curY = cur.point.y;
        float curPx = cur.perp.x;
        float curPy = cur.perp.y;
        float curW = cur.width;

        for (int i = 0; i < size; i++) {
            final ContrailEngineV2.ContrailPoint next;
            final float nextX;
            final float nextY;
            final float nextPx;
            final float nextPy;
            final float nextW;
            if (i + 1 < size) {
                next = points.get(i + 1);
                nextX = next.point.x;
                nextY = next.point.y;
                nextPx = next.perp.x;
                nextPy = next.perp.y;
                nextW = next.width;
            } else {
                next = null;
                nextX = 0.0f;
                nextY = 0.0f;
                nextPx = 0.0f;
                nextPy = 0.0f;
                nextW = 0.0f;
            }

            // 已 fadeOut 且亮度为零时 alpha 必为零，但仍须写回 fadeSource 与 lastProximityMult。
            if (cur.fadeOut && cur.maxBrightness == 0.0f) {
                fadeSource = cur;
                fadeSrcX = curX;
                fadeSrcY = curY;
                fadeSrcFastFull = true;
                fadeSrcRatio = 1.0f;
                if (0.0f < cur.lastProximityMult) {
                    cur.lastProximityMult = 0.0f;
                }

                output.pair(red, green, blue, 0, cur.texCoord, curX, curY,
                        curPx, curPy, curW * 0.5f);
                prev = cur;
                prevX = curX;
                prevY = curY;
                prevPx = curPx;
                prevPy = curPy;
                prevW = curW;
                prevIntersectValid = false;
                cur = next;
                curX = nextX;
                curY = nextY;
                curPx = nextPx;
                curPy = nextPy;
                curW = nextW;
                continue;
            }

            float fadeWindow = 0.1f;
            float elapsed = cur.elapsed;
            if (elapsed > cur.elapsedWhenFadeOut) {
                elapsed = cur.elapsedWhenFadeOut;
            }
            final float duration = cur.duration;
            final float halfDuration = duration * 0.5f;
            if (fadeWindow > halfDuration) {
                fadeWindow = halfDuration;
            }
            float brightness = elapsed < fadeWindow
                    ? elapsed / fadeWindow
                    : (duration - elapsed) / (duration - fadeWindow);
            if (brightness > 1.0f) {
                brightness = 1.0f;
            }
            brightness *= alphaMult;

            boolean nextIntersectValidForNextIter = false;
            boolean nextIntersectResultForNextIter = false;

            if (!cur.fadeOut && next != null) {
                final float ndx = nextX - curX;
                final float ndy = nextY - curY;
                final float nextRadSum = (curW + nextW) * 0.75f;
                boolean nextIntersects = false;
                boolean curVecReady = false;
                float curUx = 0.0f;
                float curUy = 0.0f;

                if (ndx * ndx + ndy * ndy <= nextRadSum * nextRadSum) {
                    final float curExt = curW * 0.75f;
                    curUx = curPx * curExt;
                    curUy = curPy * curExt;
                    curVecReady = true;
                    final float nextExt = nextW * 0.75f;
                    final float nextUx = nextPx * nextExt;
                    final float nextUy = nextPy * nextExt;
                    final float denom = curUx * nextUy - curUy * nextUx;
                    final float crossV = ndx * nextUy - ndy * nextUx;
                    final float crossU = ndx * curUy - ndy * curUx;
                    if (denom != 0.0f) {
                        final float absDenom = Math.abs(denom);
                        nextIntersects = Math.abs(crossV) <= absDenom && Math.abs(crossU) <= absDenom;
                        nextIntersectValidForNextIter = true;
                        nextIntersectResultForNextIter = nextIntersects;
                    } else if (crossV == 0.0f && crossU == 0.0f) {
                        nextIntersects = collinearCenteredSegmentsOverlap(ndx, ndy, curUx, curUy, nextUx, nextUy);
                    } else {
                        nextIntersectValidForNextIter = true;
                        nextIntersectResultForNextIter = false;
                    }
                } else {
                    nextIntersectValidForNextIter = true;
                    nextIntersectResultForNextIter = false;
                }

                if (nextIntersects) {
                    markFadeOut(cur);
                } else if (prev != null) {
                    boolean prevIntersects;
                    if (prevIntersectValid) {
                        prevIntersects = prevIntersectResult;
                    } else {
                        final float pdx = prevX - curX;
                        final float pdy = prevY - curY;
                        final float prevRadSum = (curW + prevW) * 0.75f;
                        if (pdx * pdx + pdy * pdy <= prevRadSum * prevRadSum) {
                            if (!curVecReady) {
                                final float curExt = curW * 0.75f;
                                curUx = curPx * curExt;
                                curUy = curPy * curExt;
                            }
                            final float prevExt = prevW * 0.75f;
                            prevIntersects = centeredSegmentsIntersect(
                                    pdx, pdy, curUx, curUy, prevPx * prevExt, prevPy * prevExt);
                        } else {
                            prevIntersects = false;
                        }
                    }
                    if (prevIntersects) {
                        markFadeOut(cur);
                    }

                    if (brightness > 0.0f) {
                        final float toPrevX = prevX - curX;
                        final float toPrevY = prevY - curY;
                        if (toPrevX * ndx + toPrevY * ndy > 0.0f) {
                            markFadeOut(cur);
                        }
                    }
                }
            }

            if (i == 0) {
                brightness = 0.0f;
            }

            if (cur.fadeOut) {
                fadeSource = cur;
                fadeSrcX = curX;
                fadeSrcY = curY;
                fadeSrcFastFull = cur.origMax <= 0.0f || cur.maxBrightness <= cur.origMax;
                fadeSrcRatio = cur.origMax > 0.0f
                        ? (1.0f - cur.maxBrightness / cur.origMax)
                        : 1.0f;
            }
            if (fadeSource != null) {
                final float dx = curX - fadeSrcX;
                final float dy = curY - fadeSrcY;
                final float distSq = dx * dx + dy * dy;
                final float mult;
                if (distSq >= FULL_BRIGHTNESS_LENGTH_SQ && fadeSrcFastFull) {
                    mult = 1.0f;
                } else {
                    final float dist = (float) Math.sqrt(distSq);
                    mult = 1.0f - fadeSrcRatio + fadeSrcRatio * Math.min(1.0f, dist / FULL_BRIGHTNESS_LENGTH);
                }
                final float finalMult = mult > cur.lastProximityMult ? cur.lastProximityMult : mult;
                cur.lastProximityMult = finalMult;
                brightness *= finalMult;
            }

            int alpha = (int) (baseAlpha * cur.maxBrightness * brightness);
            output.pair(red, green, blue, alpha, cur.texCoord, curX, curY,
                    curPx, curPy, curW * 0.5f);

            prev = cur;
            prevX = curX;
            prevY = curY;
            prevPx = curPx;
            prevPy = curPy;
            prevW = curW;
            prevIntersectValid = nextIntersectValidForNextIter;
            prevIntersectResult = nextIntersectResultForNextIter;
            cur = next;
            curX = nextX;
            curY = nextY;
            curPx = nextPx;
            curPy = nextPy;
            curW = nextW;
        }

        Vector2f lastPoint = contrail.lastPoint;
        if (lastPoint != null) {
            output.pair(red, green, blue, 0, prev.texCoord, lastPoint.x, lastPoint.y,
                    prevPx, prevPy, prevW * 0.25f);
        }
        return fadeSource;
    }

    private static void markFadeOut(ContrailEngineV2.ContrailPoint point) {
        if (!point.fadeOut) {
            point.origMax = point.maxBrightness;
            point.elapsedWhenFadeOut = point.elapsed;
        }
        point.fadeOut = true;
    }

    static boolean centeredSegmentsIntersect(final float dx, final float dy,
                                             final float ux, final float uy,
                                             final float vx, final float vy) {
        final float denom = ux * vy - uy * vx;
        final float crossV = dx * vy - dy * vx;
        final float crossU = dx * uy - dy * ux;
        if (denom != 0.0f) {
            final float absDenom = Math.abs(denom);
            return Math.abs(crossV) <= absDenom && Math.abs(crossU) <= absDenom;
        }
        if (crossV == 0.0f && crossU == 0.0f) {
            return collinearCenteredSegmentsOverlap(dx, dy, ux, uy, vx, vy);
        }
        return false;
    }

    /**
     * 对齐原版 {@code VectorMathUtils.segmentIntersection} 共线分支语义：
     * 仅判定第二条线段端点 {@code Q ± V} 是否落入第一条线段包围盒 {@code P ± U}；
     * 因该判定对两条线段非对称，调用方在共线分支不得缓存复用给下一轮的反向检测。
     */
    private static boolean collinearCenteredSegmentsOverlap(final float dx, final float dy,
                                                            final float ux, final float uy,
                                                            final float vx, final float vy) {
        final float absUx = Math.abs(ux);
        final float absUy = Math.abs(uy);
        final float cX = dx - vx;
        final float cY = dy - vy;
        if (Math.abs(cX) <= absUx && Math.abs(cY) <= absUy) {
            return true;
        }
        final float dX = dx + vx;
        final float dY = dy + vy;
        return Math.abs(dX) <= absUx && Math.abs(dY) <= absUy;
    }

    static boolean segmentsIntersect(float ax, float ay, float bx, float by,
                                     float cx, float cy, float dx, float dy) {
        final float denom = (dy - cy) * (bx - ax) - (dx - cx) * (by - ay);
        final float ua = (dx - cx) * (ay - cy) - (dy - cy) * (ax - cx);
        final float ub = (bx - ax) * (ay - cy) - (by - ay) * (ax - cx);
        if (denom > 0.0f) {
            return ua >= 0.0f && ua <= denom && ub >= 0.0f && ub <= denom;
        }
        if (denom < 0.0f) {
            return ua <= 0.0f && ua >= denom && ub <= 0.0f && ub >= denom;
        }
        if (ua == 0.0f && ub == 0.0f) {
            return collinearSegmentsOverlap(ax, ay, bx, by, cx, cy, dx, dy);
        }
        return false;
    }

    private static boolean collinearSegmentsOverlap(final float ax, final float ay,
                                                    final float bx, final float by,
                                                    final float cx, final float cy,
                                                    final float dx, final float dy) {
        final float minX = Math.min(ax, bx);
        final float maxX = Math.max(ax, bx);
        final float minY = Math.min(ay, by);
        final float maxY = Math.max(ay, by);
        if (cx >= minX && cx <= maxX && cy >= minY && cy <= maxY) {
            return true;
        }
        return dx >= minX && dx <= maxX && dy >= minY && dy <= maxY;
    }

    private static void applyBlendMode(EngineSlot.BlendMode blendMode) {
        if (blendMode == EngineSlot.BlendMode.GLOW) {
            GL11.glBlendFunc(GL_SRC_ALPHA, GL_ONE);
        } else {
            GL11.glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        }
    }

    static void beginStrip() { DIRECT.get().beginStrip(); }
    static int getNumVertices() { return DIRECT.get().numVertices; }
    static EncodedVertex vertexAt(int index) { return DIRECT.get().vertexAt(index); }

    private interface Pairs {
        void pair(int r, int g, int b, int a, float u, float x, float y, float nx, float ny, float halfWidth);
        void join();
        void flush();
        void restoreCurrentColor();
    }

    private static int estimatePairCount(final Map<Object, ContrailEngineV2.Contrail> contrails) {
        int total = 0;
        for (final ContrailEngineV2.Contrail contrail : contrails.values()) {
            final int size = contrail.points.size();
            if (size > 1) {
                total += size + (contrail.lastPoint != null ? 2 : 1);
                if (total >= MAX_ESTIMATED_PAIRS) {
                    return MAX_ESTIMATED_PAIRS;
                }
            }
        }
        return total;
    }

    static final class QueuedPairs implements Pairs {
        private CampaignTrailPairs pending;
        private int estimatedPairs;
        private boolean hasColor;
        private int lastColor;

        void reset(final int estimatedPairs) {
            pending = null;
            this.estimatedPairs = estimatedPairs;
            hasColor = false;
            lastColor = 0;
        }

        CampaignTrailPairs pendingBatch() {
            return pending;
        }

        CampaignTrailPairs prepareBatchForContrail(final int neededPairs) {
            if (pending != null) {
                if (pending.size() + neededPairs + 1 > MAX_PAIRS) {
                    flush();
                } else {
                    pending.join();
                }
            }
            if (pending == null) {
                pending = new CampaignTrailPairs(Math.max(estimatedPairs, neededPairs));
            }
            pending.ensureAdditional(neededPairs);
            return pending;
        }

        void recordLastColor(final int rgba) {
            this.lastColor = rgba;
            this.hasColor = true;
        }

        public void pair(int r, int g, int b, int a, float u, float x, float y, float nx, float ny, float halfWidth) {
            if (pending != null && pending.size() == MAX_PAIRS) flush();
            if (pending == null) pending = new CampaignTrailPairs(estimatedPairs);
            lastColor = r << 24 | g << 16 | b << 8 | a & 255;
            hasColor = true;
            pending.add(x, y, nx, ny, halfWidth, u, lastColor);
        }

        public void join() {
            if (pending == null) return;
            if (pending.size() == MAX_PAIRS) flush();
            else pending.join();
        }

        public void flush() {
            if (pending == null) return;
            CampaignTrailPairs batch = pending;
            pending = null;
            if (GlDispatch.canSubmitOwnedDraw()) {
                CampaignArrayDraw.submit(batch);
            } else {
                // 纹理绑定或颜色回调可能在收集期间改变 display list 状态。
                DirectPairs direct = DIRECT.get();
                direct.beginStrip();
                batch.expand(direct::appendVertex);
                direct.flush();
            }
        }

        public void restoreCurrentColor() {
            if (hasColor) GL11.glColor4ub((byte) (lastColor >>> 24), (byte) (lastColor >>> 16),
                    (byte) (lastColor >>> 8), (byte) lastColor);
        }
    }

    private static final class DirectPairs implements Pairs {
        private ByteBuffer  colorBuf;
        private FloatBuffer vertexBuf;
        private FloatBuffer texCoordBuf;
        private int         numVertices;

        private boolean hasFlushedStrip;
        private byte finalR;
        private byte finalG;
        private byte finalB;
        private byte finalA;
        private float lastU;
        private float lastX;
        private float lastY;
        private byte  lastR;
        private byte  lastG;
        private byte  lastB;
        private byte  lastA;

        void beginStrip() {
            ensureBuffers();
            colorBuf.clear();
            vertexBuf.clear();
            texCoordBuf.clear();
            numVertices = 0;
            hasFlushedStrip = false;
        }

        private void ensureBuffers() {
            if (colorBuf != null) {
                return;
            }

            colorBuf = ByteBuffer.allocateDirect(MAX_VERTICES * 4)
                                 .order(ByteOrder.nativeOrder());
            vertexBuf = ByteBuffer.allocateDirect(MAX_VERTICES * 2 * 4)
                                  .order(ByteOrder.nativeOrder()).asFloatBuffer();
            texCoordBuf = ByteBuffer.allocateDirect(MAX_VERTICES * 2 * 4)
                                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
        }

        public void join() {
            if (numVertices == 0) {
                return;
            }
            if (numVertices + 2 > MAX_VERTICES) {
                flush();
                return;
            }
            putVertex(lastU, lastX, lastY, lastR, lastG, lastB, lastA);
            putVertex(lastU, lastX, lastY, lastR, lastG, lastB, lastA);
        }

        private void appendVertex(float x, float y, float u, float v, int rgba) {
            colorBuf.put((byte) (rgba >>> 24)).put((byte) (rgba >>> 16)).put((byte) (rgba >>> 8)).put((byte) rgba);
            texCoordBuf.put(u).put(v);
            vertexBuf.put(x).put(y);
            numVertices++;
        }

        private void putVertex(float u, float x, float y, byte r, byte g, byte b, byte a) {
            colorBuf.put(r).put(g).put(b).put(a);
            texCoordBuf.put(u).put(V_MAX);
            vertexBuf.put(x).put(y);
            numVertices++;
        }

        public void pair(int r, int g, int b, int a, float u, float x, float y,
                         float nx, float ny, float halfWidth) {
            float leftX = x - nx * halfWidth, leftY = y - ny * halfWidth;
            float rightX = x + nx * halfWidth, rightY = y + ny * halfWidth;
            if (numVertices + 2 > MAX_VERTICES) {
                flush();
            }

            byte rb = (byte) r;
            byte gb = (byte) g;
            byte bb = (byte) b;
            byte ab = (byte) a;

            colorBuf.put(rb).put(gb).put(bb).put(ab);
            colorBuf.put(rb).put(gb).put(bb).put(ab);

            texCoordBuf.put(u).put(V_MIN);
            texCoordBuf.put(u).put(V_MAX);

            vertexBuf.put(leftX).put(leftY);
            vertexBuf.put(rightX).put(rightY);

            numVertices += 2;

            lastU = u;
            lastX = rightX;
            lastY = rightY;
            lastR = rb;
            lastG = gb;
            lastB = bb;
            lastA = ab;
        }

        public void flush() {
            if (numVertices == 0) {
                return;
            }

            colorBuf.flip();
            vertexBuf.flip();
            texCoordBuf.flip();

            int finalColorIndex = (numVertices - 1) * 4;
            finalR = colorBuf.get(finalColorIndex);
            finalG = colorBuf.get(finalColorIndex + 1);
            finalB = colorBuf.get(finalColorIndex + 2);
            finalA = colorBuf.get(finalColorIndex + 3);
            hasFlushedStrip = true;

            GL11.glColorPointer(4, true, 0, colorBuf);
            GL11.glVertexPointer(2, 0, vertexBuf);
            GL11.glTexCoordPointer(2, 0, texCoordBuf);

            GL11.glDrawArrays(GL11.GL_QUAD_STRIP, 0, numVertices);

            colorBuf.clear();
            vertexBuf.clear();
            texCoordBuf.clear();
            numVertices = 0;
        }

        public void restoreCurrentColor() {
            if (!hasFlushedStrip) {
                return;
            }
            GL11.glColor4ub(finalR, finalG, finalB, finalA);
        }

        EncodedVertex vertexAt(int index) {
            if (index < 0 || index >= numVertices) {
                throw new IndexOutOfBoundsException(
                        "vertex index " + index + " out of [0, " + numVertices + ")");
            }
            int colorIndex = index * 4;
            int coordIndex = index * 2;
            return new EncodedVertex(
                    vertexBuf.get(coordIndex),
                    vertexBuf.get(coordIndex + 1),
                    texCoordBuf.get(coordIndex),
                    texCoordBuf.get(coordIndex + 1),
                    colorBuf.get(colorIndex) & 0xFF,
                    colorBuf.get(colorIndex + 1) & 0xFF,
                    colorBuf.get(colorIndex + 2) & 0xFF,
                    colorBuf.get(colorIndex + 3) & 0xFF);
        }

    }

    record EncodedVertex(float x, float y, float u, float v, int r, int g, int b, int a) {
    }
}
