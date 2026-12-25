package github.kasuminova.ssomagiclib.mixin;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.util.IntervalUtil;
import github.kasuminova.ssomagiclib.pipeline.TrailFrameData;
import github.kasuminova.ssomagiclib.pipeline.TrailPluginAccess;
import github.kasuminova.ssomagiclib.pipeline.TrailTrackerAccess;
import github.kasuminova.ssomagiclib.render.MagicLibRuntimeBridge;
import github.kasuminova.ssoptimizer.api.concurrent.FrameRangeScheduler;
import org.magiclib.plugins.MagicTrailPlugin;
import org.magiclib.util.MagicTrailTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

@Mixin(value = MagicTrailPlugin.class, remap = false)
public abstract class MagicTrailPluginMixin implements TrailPluginAccess {
    @Unique private static final int PARALLEL_TRACKER_THRESHOLD = 16;
    @Unique private static final int PARALLEL_PART_THRESHOLD = 256;

    @Shadow protected Map<CombatEngineLayers, Map<Integer, Map<Float, MagicTrailTracker>>> mainMap;
    @Shadow private Map<CombatEngineLayers, Map<Integer, Map<CombatEntityAPI, List<Float>>>> cuttingMap;
    @Shadow private IntervalUtil cleanTimer;
    @Shadow private CombatEngineAPI engine;

    @Shadow
    public static void cutTrailsOnEntity(CombatEntityAPI entity) {
        throw new AssertionError();
    }

    @Unique private TrailTrackerAccess[] ssoActiveTrackers = new TrailTrackerAccess[256];

    @Inject(method = "advance", at = @At("HEAD"), cancellable = true)
    private void ssoOnAdvance(float amount, List<InputEventAPI> events, CallbackInfo ci) {
        CombatEngineAPI activeEngine = engine;
        if (activeEngine == null || activeEngine.isPaused()) {
            ci.cancel();
            return;
        }

        cleanTimer.advance(amount);
        boolean shouldClean = cleanTimer.intervalElapsed();

        int activeCount = 0;
        int totalParts = 0;
        TrailTrackerAccess[] trackers = ssoActiveTrackers;

        for (Map<Integer, Map<Float, MagicTrailTracker>> layerMap : mainMap.values()) {
            if (layerMap == null || layerMap.isEmpty()) {
                continue;
            }
            for (Map<Float, MagicTrailTracker> texMap : layerMap.values()) {
                if (texMap == null || texMap.isEmpty()) {
                    continue;
                }
                if (shouldClean) {
                    Iterator<Map.Entry<Float, MagicTrailTracker>> it = texMap.entrySet().iterator();
                    while (it.hasNext()) {
                        MagicTrailTracker tracker = it.next().getValue();
                        if (tracker == null || tracker.isExpired()) {
                            it.remove();
                            continue;
                        }
                        if (activeCount >= trackers.length) {
                            trackers = Arrays.copyOf(trackers, trackers.length * 2);
                            ssoActiveTrackers = trackers;
                        }
                        TrailTrackerAccess access = (TrailTrackerAccess) (Object) tracker;
                        trackers[activeCount++] = access;
                        totalParts += access.ssoPartCount();
                    }
                } else {
                    for (MagicTrailTracker tracker : texMap.values()) {
                        if (tracker == null || tracker.isExpired()) {
                            continue;
                        }
                        if (activeCount >= trackers.length) {
                            trackers = Arrays.copyOf(trackers, trackers.length * 2);
                            ssoActiveTrackers = trackers;
                        }
                        TrailTrackerAccess access = (TrailTrackerAccess) (Object) tracker;
                        trackers[activeCount++] = access;
                        totalParts += access.ssoPartCount();
                    }
                }
            }
        }

        if (activeCount > 0) {
            final TrailTrackerAccess[] workTrackers = trackers;
            FrameRangeScheduler scheduler = MagicLibRuntimeBridge.frameRangeScheduler();
            if (scheduler.workerCount() > 1
                    && (activeCount >= PARALLEL_TRACKER_THRESHOLD || totalParts >= PARALLEL_PART_THRESHOLD)) {
                int minGrain = Math.max(4, activeCount / (scheduler.workerCount() * 4));
                scheduler.executeRanges(activeCount, minGrain, (start, end) -> {
                    for (int i = start; i < end; i++) {
                        workTrackers[i].ssoTickTimers(amount);
                    }
                });
            } else {
                for (int i = 0; i < activeCount; i++) {
                    workTrackers[i].ssoTickTimers(amount);
                }
            }
            Arrays.fill(workTrackers, 0, activeCount, null);
        }

        if (shouldClean) {
            for (Map<Integer, Map<CombatEntityAPI, List<Float>>> layerCut : cuttingMap.values()) {
                if (layerCut == null || layerCut.isEmpty()) {
                    continue;
                }
                for (Map<CombatEntityAPI, List<Float>> entityMap : layerCut.values()) {
                    if (entityMap == null || entityMap.isEmpty()) {
                        continue;
                    }
                    Iterator<Map.Entry<CombatEntityAPI, List<Float>>> it = entityMap.entrySet().iterator();
                    while (it.hasNext()) {
                        CombatEntityAPI entity = it.next().getKey();
                        if (!activeEngine.isEntityInPlay(entity)) {
                            it.remove();
                        }
                    }
                }
            }
        }

        Map<String, Object> customData = activeEngine.getCustomData();
        if (customData != null && !customData.isEmpty()) {
            Iterator<Map.Entry<String, Object>> it = customData.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Object> entry = it.next();
                Object value = entry.getValue();
                if (value instanceof CombatEntityAPI entity) {
                    String key = entry.getKey();
                    if (key != null && key.contains("MagicTrailPlugin_LIB_FREE_TRAIL_CUT")) {
                        cutTrailsOnEntity(entity);
                        it.remove();
                    }
                }
            }
        }

        ci.cancel();
    }

    @Override
    public boolean ssoHasLayerEntries(CombatEngineLayers layer) {
        Map<Integer, Map<Float, MagicTrailTracker>> layerMap = mainMap.get(layer);
        return layerMap != null && !layerMap.isEmpty();
    }

    @Override
    public void ssoCollectLayer(CombatEngineLayers layer,
                                TrailFrameData data,
                                float llx,
                                float lly,
                                float vpMaxX,
                                float vpMaxY,
                                boolean everythingNear) {
        Map<Integer, Map<Float, MagicTrailTracker>> layerMap = mainMap.get(layer);
        if (layerMap == null || layerMap.isEmpty()) {
            return;
        }
        for (Map.Entry<Integer, Map<Float, MagicTrailTracker>> texEntry : layerMap.entrySet()) {
            Map<Float, MagicTrailTracker> texMap = texEntry.getValue();
            if (texMap == null || texMap.isEmpty()) {
                continue;
            }
            int mapTextureId = texEntry.getKey();
            for (MagicTrailTracker tracker : texMap.values()) {
                if (tracker != null) {
                    ((TrailTrackerAccess) (Object) tracker).ssoCollectIfVisible(
                            mapTextureId, data, llx, lly, vpMaxX, vpMaxY, everythingNear);
                }
            }
        }
    }
}
