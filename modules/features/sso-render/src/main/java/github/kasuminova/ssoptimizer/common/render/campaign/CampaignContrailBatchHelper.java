package github.kasuminova.ssoptimizer.common.render.campaign;

import com.fs.starfarer.campaign.fleet.ContrailEngineV2;
import com.fs.starfarer.loading.specs.EngineSlot;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.flare2d.state.BlendEquation;
import github.kasuminova.flare2d.state.BlendFactor;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.List;
import java.util.Map;

public final class CampaignContrailBatchHelper {

    private static final int MAX_VERTICES        = 262_144;
    private static final int MAX_PAIRS           = MAX_VERTICES / 2;
    private static final int MAX_ESTIMATED_PAIRS = 4096;
    private static final int TRAIL_STRIDE        = 6;

    private static final float FULL_BRIGHTNESS_LENGTH    = 50.0f;
    private static final float FULL_BRIGHTNESS_LENGTH_SQ = FULL_BRIGHTNESS_LENGTH * FULL_BRIGHTNESS_LENGTH;

    private static final Object UNSET_BLEND = new Object();

    private static final ThreadLocal<QueuedPairs> QUEUED = ThreadLocal.withInitial(QueuedPairs::new);

    private CampaignContrailBatchHelper() {
    }

    public static boolean tryRenderContrails(Map<Object, ContrailEngineV2.Contrail> contrails, float alphaMult) {
        if (!GlDispatch.canSubmitOwnedDraw() || !CampaignArrayDraw.canBeginRecording()) {
            return false;
        }
        Standard2DPipelines.recordLegacyTextureBlend(true, true, null, null, BlendEquation.INHERIT);
        if (BridgeSupport.resolveRecordingBlendMode(true) == null) {
            return false;
        }
        if (contrails.isEmpty()) {
            return true;
        }

        final QueuedPairs queued = QUEUED.get();
        queued.reset(estimatePairCount(contrails));

        ContrailEngineV2.ContrailPoint fadeSource = null;
        Object activeBlend = UNSET_BLEND;
        boolean textureBound = false;
        for (ContrailEngineV2.Contrail contrail : contrails.values()) {
            EngineSlot.BlendMode blend = contrail.blendMode;
            if (activeBlend != blend) {
                queued.flush();
                applyBlendMode(blend);
                activeBlend = blend;
            }

            if (contrail.points.size() > 1) {
                if (!textureBound) {
                    contrail.tex.bind();
                    textureBound = true;
                }
                fadeSource = encodeContrailQueued(contrail, alphaMult, fadeSource, queued);
            } else {
                for (ContrailEngineV2.ContrailPoint point : contrail.points) {
                    point.maxBrightness = 0.0f;
                }
            }
        }

        queued.flush();
        queued.restoreCurrentColor();
        return true;
    }

    static ContrailEngineV2.@Nullable ContrailPoint encodeContrailQueued(
                                                                         final ContrailEngineV2.Contrail contrail,
                                                                         final float alphaMult,
                                                                         final ContrailEngineV2.@Nullable ContrailPoint initialFadeSource,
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

            if (cur == null) {
                break;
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

        if (lastPoint != null && prev != null) {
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

    private static ContrailEngineV2.@Nullable ContrailPoint encodeContrail(
                                                                           ContrailEngineV2.Contrail contrail,
                                                                           float alphaMult,
                                                                           ContrailEngineV2.@Nullable ContrailPoint fadeSource,
                                                                           QueuedPairs output) {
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
            if (cur == null) {
                break;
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
        if (lastPoint != null && prev != null) {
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
     * 仅判定第二条线段端点 {@code Q ± V} 是否位于第一条线段包围盒 {@code P ± U} 内；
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
        BridgeSupport.recordLegacyTextureBlend(
                true,
                true,
                BlendFactor.SRC_ALPHA,
                blendMode == EngineSlot.BlendMode.GLOW ? BlendFactor.ONE : BlendFactor.ONE_MINUS_SRC_ALPHA,
                BlendEquation.INHERIT);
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

    static final class QueuedPairs {

        private @Nullable CampaignTrailPairs pending;

        private int     estimatedPairs;
        private boolean hasColor;
        private int     lastColor;

        void reset(final int estimatedPairs) {
            pending = null;
            this.estimatedPairs = estimatedPairs;
            hasColor = false;
            lastColor = 0;
        }

        @Nullable
        CampaignTrailPairs pendingBatch() {
            return pending;
        }

        CampaignTrailPairs prepareBatchForContrail(final int neededPairs) {
            CampaignTrailPairs batch = pending;
            if (batch != null) {
                if (batch.size() + neededPairs + 1 > MAX_PAIRS) {
                    flush();
                    batch = pending;
                } else {
                    batch.join();
                }
            }
            if (batch == null) {
                batch = new CampaignTrailPairs(Math.max(estimatedPairs, neededPairs));
                pending = batch;
            }
            batch.ensureAdditional(neededPairs);
            return batch;
        }

        void recordLastColor(final int rgba) {
            this.lastColor = rgba;
            this.hasColor = true;
        }

        void pair(int r, int g, int b, int a, float u, float x, float y, float nx, float ny, float halfWidth) {
            CampaignTrailPairs batch = pending;
            if (batch != null && batch.size() == MAX_PAIRS) {
                flush();
                batch = pending;
            }
            if (batch == null) {
                batch = new CampaignTrailPairs(estimatedPairs);
                pending = batch;
            }
            lastColor = r << 24 | g << 16 | b << 8 | a & 255;
            hasColor = true;
            batch.add(x, y, nx, ny, halfWidth, u, lastColor);
        }

        void join() {
            final CampaignTrailPairs batch = pending;
            if (batch == null) {
                return;
            }
            if (batch.size() == MAX_PAIRS) {
                flush();
            } else {
                batch.join();
            }
        }

        void flush() {
            if (pending == null) {
                return;
            }
            CampaignTrailPairs batch = pending;
            pending = null;
            CampaignArrayDraw.submit(batch);
        }

        void restoreCurrentColor() {
            if (hasColor) {
                BridgeSupport.recordColor4ub(
                        (byte) (lastColor >>> 24),
                        (byte) (lastColor >>> 16),
                        (byte) (lastColor >>> 8),
                        (byte) lastColor);
            }
        }

    }

}
