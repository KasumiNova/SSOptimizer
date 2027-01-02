package github.kasuminova.ssoptimizer.common.render.campaign;

import com.fs.starfarer.campaign.fleet.ContrailEngineV2;
import com.fs.starfarer.combat.entities.ContrailEngine;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class CampaignContrailAdvanceHelper {

    private static final List<Object> REMOVALS = new ArrayList<>();

    private CampaignContrailAdvanceHelper() {
    }

    public static boolean advance(Map<Object, ContrailEngineV2.Contrail> contrails, float amount) {
        List<Object> removals = REMOVALS;
        removals.clear();
        for (ContrailEngineV2.Contrail contrail : contrails.values()) {
            advanceContrail(contrail, amount, removals);
        }
        if (removals.isEmpty()) {
            return false;
        }
        for (Object key : removals) {
            contrails.remove(key);
        }
        return true;
    }

    static void advanceContrail(ContrailEngineV2.Contrail contrail, float amount, List<Object> removals) {
        List<ContrailEngineV2.ContrailPoint> points = contrail.points;
        boolean remove = contrail.remove;
        ContrailEngine.ContrailWidthMode mode = contrail.mode;
        float widthMultiplier = contrail.widthMultiplier;
        float removeExtraAge = amount / 3.0f;
        float fadeOutStep = amount * 2.0f;
        boolean nonNegativeAmount = amount >= 0.0f;
        float widenScale = mode == ContrailEngine.ContrailWidthMode.WIDEN ? (widthMultiplier + 1.0f) : 0.0f;

        int size = points.size();
        for (int i = 0; i < size; i++) {
            ContrailEngineV2.ContrailPoint point = points.get(i);
            float duration = point.duration;
            // 单遍遍历内联已完全老化稳态点短路，避免先预扫描全表再逐点推进的双遍开销。
            if (nonNegativeAmount
                    && point.elapsed == duration
                    && duration != 0.0f
                    && point.progress == 1.0f
                    && point.fadeOut
                    && Float.floatToRawIntBits(point.maxBrightness) == 0) {
                if (mode == ContrailEngine.ContrailWidthMode.WIDEN) {
                    point.width = point.maxWidth * widenScale;
                } else if (mode == ContrailEngine.ContrailWidthMode.NARROW) {
                    point.width = point.maxWidth * 0.25f;
                }
                if (!remove) {
                    Vector2f vel = point.vel;
                    if (vel.x != 0.0f || vel.y != 0.0f) {
                        point.point.x = point.point.x + vel.x * amount;
                        point.point.y = point.point.y + vel.y * amount;
                    }
                }
                continue;
            }
            advancePoint(point, amount, removeExtraAge, fadeOutStep, remove, mode, widthMultiplier);
        }

        int remainingSize = points.size();
        if (remainingSize >= 3) {
            int removeCount = 0;
            float totalLength = contrail.totalLength;
            while (remainingSize - removeCount >= 3) {
                ContrailEngineV2.ContrailPoint p0 = points.get(removeCount);
                ContrailEngineV2.ContrailPoint p1 = points.get(removeCount + 1);
                ContrailEngineV2.ContrailPoint p2 = points.get(removeCount + 2);
                if (p0.elapsed >= p0.duration && p1.elapsed >= p1.duration && p2.elapsed >= p2.duration) {
                    totalLength -= p1.distToPrev;
                    p1.distToPrev = 0.0f;
                    removeCount++;
                } else {
                    p0.maxBrightness = 0.0f;
                    break;
                }
            }
            if (removeCount > 0) {
                contrail.totalLength = totalLength;
                points.subList(0, removeCount).clear();
            }
        }
        if ((remove || contrail.autoCleanup) && points.size() < 3) {
            boolean allAged = true;
            for (int i = 0; i < points.size(); i++) {
                ContrailEngineV2.ContrailPoint point = points.get(i);
                if (point.elapsed < point.duration) {
                    allAged = false;
                }
            }
            if (allAged) {
                removals.add(contrail.source);
            }
        }
    }

    static void advancePoint(ContrailEngineV2.ContrailPoint point, float amount,
                             float removeExtraAge, float fadeOutStep, boolean remove,
                             ContrailEngine.@Nullable ContrailWidthMode mode, float widthMultiplier) {
        point.elapsed += amount;
        if (remove) {
            point.elapsed += removeExtraAge;
        }
        if (point.elapsed > point.duration) {
            point.elapsed = point.duration;
        }

        // duration==0 时必须保留 0/0 的 NaN 语义。
        float duration = point.duration;
        point.progress = (point.elapsed == duration && duration != 0.0f)
                ? 1.0f
                : point.elapsed / duration;

        if (point.fadeOut) {
            point.maxBrightness -= fadeOutStep;
            if (point.maxBrightness < 0.0f) {
                point.maxBrightness = 0.0f;
            }
        }

        if (mode == ContrailEngine.ContrailWidthMode.WIDEN) {
            point.width = point.maxWidth * (point.progress * widthMultiplier + 1.0f);
        } else if (mode == ContrailEngine.ContrailWidthMode.NARROW) {
            point.width = point.maxWidth * (0.25f + (1.0f - point.progress) * 0.75f);
        }

        if (!remove) {
            point.point.x = point.point.x + point.vel.x * amount;
            point.point.y = point.point.y + point.vel.y * amount;
        }
    }

}
