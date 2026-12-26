package github.kasuminova.ssoptimizer.common.render.contrail;

import com.fs.graphics.TextureObject;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.loading.specs.EngineSlot;
import github.kasuminova.ssoptimizer.bridge.draw.ContrailDraw;
import github.kasuminova.ssoptimizer.bridge.opengl.GL11;
import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.state.GlDispatch;
import github.kasuminova.ssoptimizer.bridge.state.RetainedListManager;
import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.runtime.ProfilerStateTracker;
import github.kasuminova.ssoptimizer.common.runtime.RenderThreadMode;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailGroupAccessor;
import github.kasuminova.stride.JobScheduler;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public final class ContrailBatchHelper {
    static final float CULL_PADDING = 64.0f;
    static final int MIN_PARALLEL_GROUPS = 16;
    static final int MIN_PARALLEL_SEGMENTS = 256;
    static final int MIN_SLICE_SEGMENTS = 128;
    static final int MAX_SLICE_SEGMENTS = 512;

    // 仅在主线程 !renderingContrails 保护内复用，重入时回退为局部计划实例。
    private static boolean renderingContrails;
    private static final ContrailBucketPlan MAIN_PLAN = new ContrailBucketPlan();
    private static ContrailTaskSlot[] mainTaskSlots = new ContrailTaskSlot[32];

    private ContrailBatchHelper() {
    }

    static final class ContrailTaskSlot {
        private ContrailBatch first;
        private ArrayList<ContrailBatch> overflow;
        private int overflowReadIndex;

        void addBatch(ContrailBatch batch) {
            if (first == null) {
                first = batch;
                return;
            }
            if (overflow == null) {
                overflow = new ArrayList<>(2);
            }
            overflow.add(batch);
        }

        boolean hasNonEmptyBatch() {
            if (first != null && !first.empty()) {
                return true;
            }
            if (overflow != null) {
                for (int i = overflowReadIndex, n = overflow.size(); i < n; i++) {
                    ContrailBatch batch = overflow.get(i);
                    if (batch != null && !batch.empty()) {
                        return true;
                    }
                }
            }
            return false;
        }

        ContrailBatch pollBatch() {
            if (first != null) {
                ContrailBatch batch = first;
                first = null;
                return batch;
            }
            if (overflow != null && overflowReadIndex < overflow.size()) {
                ContrailBatch batch = overflow.get(overflowReadIndex);
                overflow.set(overflowReadIndex, null);
                overflowReadIndex++;
                if (overflowReadIndex == overflow.size()) {
                    overflow.clear();
                    overflowReadIndex = 0;
                }
                return batch;
            }
            return null;
        }

        void discardAll() {
            if (first != null) {
                ContrailBatch batch = first;
                first = null;
                batch.discard();
            }
            if (overflow != null && !overflow.isEmpty()) {
                for (int i = overflowReadIndex, n = overflow.size(); i < n; i++) {
                    ContrailBatch batch = overflow.get(i);
                    if (batch != null) {
                        overflow.set(i, null);
                        batch.discard();
                    }
                }
                overflow.clear();
                overflowReadIndex = 0;
            }
        }
    }

    public static boolean renderContrails(Map<?, ?> groups, float alphaScale) {
        boolean queued = RenderThreadMode.isEnabled();
        if (queued ? !GlDispatch.canSubmitOwnedDraw() : RetainedListManager.isRecordingList()) {
            return false;
        }

        GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
        GL11.glEnable(org.lwjgl.opengl.GL11.GL_BLEND);
        if (groups == null || groups.isEmpty()) {
            return true;
        }

        boolean cullActive = false;
        float viewMinX = 0.0f;
        float viewMinY = 0.0f;
        float viewMaxX = 0.0f;
        float viewMaxY = 0.0f;
        CombatEngineAPI engine = Global.getCombatEngine();
        ViewportAPI viewport = engine != null ? engine.getViewport() : null;
        if (viewport != null
                && !viewport.isEverythingNearViewport()
                && viewport.getVisibleWidth() > 0.0f
                && viewport.getVisibleHeight() > 0.0f) {
            viewMinX = viewport.getLLX();
            viewMinY = viewport.getLLY();
            viewMaxX = viewMinX + viewport.getVisibleWidth();
            viewMaxY = viewMinY + viewport.getVisibleHeight();
            cullActive = true;
        }

        boolean ownsMainPlan = !renderingContrails;
        ContrailBucketPlan plan;
        if (ownsMainPlan) {
            renderingContrails = true;
            plan = MAIN_PLAN;
        } else {
            plan = new ContrailBucketPlan();
        }

        int taskCount = 0;
        try {
            for (Object value : groups.values()) {
                ContrailGroupAccessor group = (ContrailGroupAccessor) value;
                if (group == null) {
                    continue;
                }
                TextureObject texture = group.ssoptimizer$getTexture();
                List<Object> segments = group.ssoptimizer$getSegments();
                int segCount;
                if (texture == null || segments == null || (segCount = segments.size()) <= 1
                        || group.ssoptimizer$getColor() == null) {
                    continue;
                }
                if (cullActive && value instanceof ContrailGroupBoundsBridge bounds
                        && bounds.ssoptimizer$isBoundsValid()
                        && isBoundsOutsideViewport(
                                bounds.ssoptimizer$getBoundsMinX(),
                                bounds.ssoptimizer$getBoundsMinY(),
                                bounds.ssoptimizer$getBoundsMaxX(),
                                bounds.ssoptimizer$getBoundsMaxY(),
                                bounds.ssoptimizer$getBoundsMaxHalfWidth(),
                                viewMinX, viewMinY, viewMaxX, viewMaxY)) {
                    continue;
                }
                boolean glow = group.ssoptimizer$getBlendMode() == EngineSlot.BlendMode.GLOW;
                plan.addGroup(glow, texture, group, segCount);
            }

            if (plan.totalGroups() == 0) {
                return true;
            }

            int orderedCount = plan.buildOrderedBuckets();
            if (ownsMainPlan
                    && canParallelRecord(queued)
                    && plan.totalGroups() >= MIN_PARALLEL_GROUPS
                    && plan.totalSegments() >= MIN_PARALLEL_SEGMENTS) {
                JobScheduler scheduler = SharedFrameWorkers.get();
                int workers = scheduler.parallelism();
                if (workers > 1) {
                    int sliceTarget = computeSliceSegmentTarget(plan.totalSegments(), workers);
                    taskCount = plan.buildParallelTasks(sliceTarget);
                    if (taskCount >= 2) {
                        renderBucketsParallel(plan, orderedCount, taskCount, alphaScale, scheduler);
                        return true;
                    }
                }
            }

            renderBucketsSerial(plan, orderedCount, alphaScale, queued);
            return true;
        } finally {
            if (ownsMainPlan) {
                discardSlotRange(mainTaskSlots, 0, taskCount);
            }
            plan.reset();
            if (ownsMainPlan) {
                renderingContrails = false;
            }
        }
    }

    private static void renderBucketsSerial(
            ContrailBucketPlan plan,
            int orderedCount,
            float alphaScale,
            boolean queued
    ) {
        boolean blendSet = false;
        boolean activeGlow = false;
        TextureObject boundTexture = null;
        try (ContrailRecorder recorder = new ContrailRecorder(alphaScale,
                queued ? ContrailBatch::enqueue : ContrailBatch::drawDirect)) {
            for (int o = 0; o < orderedCount; o++) {
                ContrailBucketPlan.Bucket bucket = plan.orderedBucket(o);
                TextureObject texture = (TextureObject) bucket.texture;
                if (!blendSet || activeGlow != bucket.glow) {
                    recorder.flush();
                    GL11.glBlendFunc(org.lwjgl.opengl.GL11.GL_SRC_ALPHA,
                            bucket.glow ? org.lwjgl.opengl.GL11.GL_ONE : org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA);
                    blendSet = true;
                    activeGlow = bucket.glow;
                }
                if (texture != boundTexture) {
                    recorder.flush();
                    texture.bind();
                    boundTexture = texture;
                }
                ContrailGroupAccessor[] bucketGroups = bucket.groups;
                int count = bucket.groupCount;
                for (int g = 0; g < count; g++) {
                    ContrailGroupAccessor group = bucketGroups[g];
                    recorder.capture(group, group.ssoptimizer$getSegments());
                }
            }
            recorder.finish(queued);
        }
    }

    private static void renderBucketsParallel(
            ContrailBucketPlan plan,
            int orderedCount,
            int taskCount,
            float alphaScale,
            JobScheduler scheduler
    ) {
        ensureTaskSlotCapacity(taskCount);
        final ContrailDraw.CurrentColor currentColor = new ContrailDraw.CurrentColor();
        final ContrailBucketPlan.Bucket[] taskBuckets = plan.taskBuckets();
        final int[] taskStarts = plan.taskGroupStarts();
        final int[] taskEnds = plan.taskGroupEnds();
        final ContrailTaskSlot[] slots = mainTaskSlots;

        scheduler.executeRanges(taskCount, 1, (lo, hi) -> {
            for (int t = lo; t < hi; t++) {
                ContrailTaskSlot slot = slots[t];
                slot.discardAll();
                try (ContrailRecorder workerRecorder = new ContrailRecorder(alphaScale, currentColor, slot::addBatch)) {
                    ContrailBucketPlan.Bucket bucket = taskBuckets[t];
                    ContrailGroupAccessor[] bucketGroups = bucket.groups;
                    int end = taskEnds[t];
                    for (int g = taskStarts[t]; g < end; g++) {
                        ContrailGroupAccessor group = bucketGroups[g];
                        workerRecorder.capture(group, group.ssoptimizer$getSegments());
                    }
                    workerRecorder.flush();
                } catch (Throwable error) {
                    slot.discardAll();
                    throw error;
                }
            }
        });

        boolean blendSet = false;
        boolean activeGlow = false;
        TextureObject boundTexture = null;
        boolean anySubmitted = false;
        for (int o = 0; o < orderedCount; o++) {
            int startSlot = plan.bucketTaskStart(o);
            int slotCount = plan.bucketTaskCount(o);
            if (!hasAnyNonEmptyBatch(slots, startSlot, slotCount)) {
                discardSlotRange(slots, startSlot, slotCount);
                continue;
            }
            ContrailBucketPlan.Bucket bucket = plan.orderedBucket(o);
            TextureObject texture = (TextureObject) bucket.texture;
            if (!blendSet || activeGlow != bucket.glow) {
                GL11.glBlendFunc(org.lwjgl.opengl.GL11.GL_SRC_ALPHA,
                        bucket.glow ? org.lwjgl.opengl.GL11.GL_ONE : org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA);
                blendSet = true;
                activeGlow = bucket.glow;
            }
            if (texture != boundTexture) {
                texture.bind();
                boundTexture = texture;
            }
            if (drainMergedBucketBatches(slots, startSlot, slotCount, ContrailBatch::enqueue)) {
                anySubmitted = true;
            }
        }
        if (anySubmitted) {
            currentColor.restore(true);
        }
    }

    static boolean drainMergedBucketBatches(
            ContrailTaskSlot[] slots,
            int startSlot,
            int slotCount,
            Consumer<ContrailBatch> consumer
    ) {
        ContrailBatch merged = null;
        boolean submitted = false;
        try {
            for (int i = 0; i < slotCount; i++) {
                ContrailTaskSlot slot = slots[startSlot + i];
                ContrailBatch next;
                while ((next = slot.pollBatch()) != null) {
                    if (next.empty()) {
                        next.discard();
                        continue;
                    }
                    if (merged == null) {
                        merged = next;
                    } else if (merged.canAppend(next)) {
                        merged.appendFrom(next);
                        next.discard();
                    } else {
                        ContrailBatch toSubmit = merged;
                        merged = next;
                        consumer.accept(toSubmit);
                        submitted = true;
                    }
                }
            }
            if (merged != null) {
                ContrailBatch toSubmit = merged;
                merged = null;
                consumer.accept(toSubmit);
                submitted = true;
            }
            return submitted;
        } finally {
            if (merged != null) {
                merged.discard();
            }
            discardSlotRange(slots, startSlot, slotCount);
        }
    }

    static int computeSliceSegmentTarget(int totalSegments, int parallelism) {
        int slices = Math.max(2, parallelism * 2);
        int perSlice = (totalSegments + slices - 1) / slices;
        return Math.clamp(perSlice, MIN_SLICE_SEGMENTS, MAX_SLICE_SEGMENTS);
    }

    private static boolean canParallelRecord(boolean queued) {
        if (!queued || !SsoConfig.getBoolean(SsoConfigSchema.RENDER_COMBAT_CONTRAIL_PARALLEL)) {
            return false;
        }
        if (BridgeSupport.installedQueue() == null
                || !BridgeSupport.isMainRecordingThread()
                || BridgeSupport.isRecordingSecondarySlice()
                || BridgeSupport.isCompilingDisplayList()) {
            return false;
        }
        if (RetainedListManager.isRecordingList()
                || GlDispatch.isRenderThread()
                || ProfilerStateTracker.isProfilerEnabled()) {
            return false;
        }
        return !SharedFrameWorkers.isWorkerThread() && !SharedFrameWorkers.isBatchActive();
    }

    private static boolean hasAnyNonEmptyBatch(ContrailTaskSlot[] slots, int startSlot, int slotCount) {
        for (int i = 0; i < slotCount; i++) {
            if (slots[startSlot + i].hasNonEmptyBatch()) {
                return true;
            }
        }
        return false;
    }

    private static void discardSlotRange(ContrailTaskSlot[] slots, int startSlot, int slotCount) {
        int limit = Math.min(slots.length, startSlot + slotCount);
        for (int i = startSlot; i < limit; i++) {
            ContrailTaskSlot slot = slots[i];
            if (slot != null) {
                slot.discardAll();
            }
        }
    }

    private static void ensureTaskSlotCapacity(int required) {
        if (required > mainTaskSlots.length) {
            int next = mainTaskSlots.length;
            while (next < required) {
                next <<= 1;
            }
            mainTaskSlots = Arrays.copyOf(mainTaskSlots, next);
        }
        for (int i = 0; i < required; i++) {
            if (mainTaskSlots[i] == null) {
                mainTaskSlots[i] = new ContrailTaskSlot();
            }
        }
    }

    static boolean isBoundsOutsideViewport(
            float minX, float minY, float maxX, float maxY, float maxHalfWidth,
            float viewMinX, float viewMinY, float viewMaxX, float viewMaxY
    ) {
        float pad = maxHalfWidth + CULL_PADDING;
        return (maxX + pad) < viewMinX
                || (minX - pad) > viewMaxX
                || (maxY + pad) < viewMinY
                || (minY - pad) > viewMaxY;
    }
}
