package github.kasuminova.ssoptimizer.common.render.contrail;

import com.fs.graphics.TextureObject;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.loading.specs.EngineSlot;
import github.kasuminova.flare2d.parallel.OrderedSlotBatch;
import github.kasuminova.flare2d.parallel.SlotState;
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
    private static final ContrailFrozenSnapshot MAIN_FROZEN_SNAPSHOT = new ContrailFrozenSnapshot();
    private static final OrderedSlotBatch<List<ContrailBatch>> MAIN_SLOT_BATCH = new OrderedSlotBatch<>(32);

    private ContrailBatchHelper() {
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
                    int taskCount = plan.buildParallelTasks(sliceTarget);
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
                MAIN_SLOT_BATCH.reset(ContrailBatchHelper::discardBatchList);
                MAIN_FROZEN_SNAPSHOT.reset();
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
        final ContrailDraw.CurrentColor currentColor = new ContrailDraw.CurrentColor();
        MAIN_FROZEN_SNAPSHOT.extractTasks(plan, taskCount);
        encodeFrozenTasksParallel(MAIN_FROZEN_SNAPSHOT, MAIN_SLOT_BATCH, alphaScale, currentColor, scheduler);

        boolean blendSet = false;
        boolean activeGlow = false;
        TextureObject boundTexture = null;
        boolean anySubmitted = false;
        for (int o = 0; o < orderedCount; o++) {
            int startSlot = plan.bucketTaskStart(o);
            int slotCount = plan.bucketTaskCount(o);
            if (!MAIN_SLOT_BATCH.hasReadyInRange(startSlot, slotCount)) {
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
            if (drainMergedBucketBatches(MAIN_SLOT_BATCH, startSlot, slotCount, ContrailBatch::enqueue)) {
                anySubmitted = true;
            }
        }
        if (anySubmitted) {
            currentColor.restore(true);
        }
    }

    static void encodeFrozenTasksParallel(final ContrailFrozenSnapshot snapshot,
                                          final OrderedSlotBatch<List<ContrailBatch>> slots,
                                          final float alphaScale,
                                          final ContrailDraw.CurrentColor currentColor,
                                          final JobScheduler scheduler) {
        final int taskCount = snapshot.taskCount();
        slots.reset(ContrailBatchHelper::discardBatchList);
        slots.reserve(taskCount);
        try {
            scheduler.executeRanges(taskCount, 1, (lo, hi) -> {
                for (int t = lo; t < hi; t++) {
                    final List<ContrailBatch> encoded = new ArrayList<>(2);
                    try (ContrailRecorder workerRecorder = new ContrailRecorder(alphaScale, currentColor, encoded::add)) {
                        final int end = snapshot.taskGroupEnd(t);
                        for (int g = snapshot.taskGroupStart(t); g < end; g++) {
                            workerRecorder.captureFrozenGroup(snapshot, g);
                        }
                        workerRecorder.flush();
                        if (encoded.isEmpty()) {
                            slots.completeEmpty(t);
                        } else {
                            slots.completeReady(t, encoded);
                        }
                    } catch (Throwable error) {
                        discardBatchList(encoded);
                        slots.fail(t, error);
                    }
                }
            });
            slots.cancelPending();
            final int failedIdx = slots.firstFailedSlot();
            if (failedIdx >= 0) {
                final Throwable root = slots.failure(failedIdx);
                for (int i = failedIdx + 1; i < taskCount; i++) {
                    if (slots.state(i) == SlotState.FAILED) {
                        final Throwable extra = slots.failure(i);
                        if (extra != null && extra != root) {
                            root.addSuppressed(extra);
                        }
                    }
                }
                slots.releaseRemaining(ContrailBatchHelper::discardBatchList, root);
                if (root instanceof RuntimeException runtime) {
                    throw runtime;
                }
                if (root instanceof Error error) {
                    throw error;
                }
                throw new IllegalStateException("[SSOptimizer] 尾迹冻结并行编码失败", root);
            }
        } catch (Throwable failure) {
            slots.cancelPending();
            slots.releaseRemaining(ContrailBatchHelper::discardBatchList, failure);
            throw failure;
        }
    }

    static boolean drainMergedBucketBatches(
            final OrderedSlotBatch<List<ContrailBatch>> slots,
            final int startSlot,
            final int slotCount,
            final Consumer<ContrailBatch> consumer
    ) {
        ContrailBatch merged = null;
        boolean submitted = false;
        List<ContrailBatch> currentList = null;
        try {
            for (int i = 0; i < slotCount; i++) {
                currentList = slots.takePayload(startSlot + i);
                if (currentList == null) {
                    continue;
                }
                final int count = currentList.size();
                for (int j = 0; j < count; j++) {
                    final ContrailBatch next = currentList.get(j);
                    currentList.set(j, null);
                    if (next == null || next.empty()) {
                        if (next != null) {
                            next.discard();
                        }
                        continue;
                    }
                    if (merged == null) {
                        merged = next;
                    } else if (merged.canAppend(next)) {
                        merged.appendFrom(next);
                        next.discard();
                    } else {
                        final ContrailBatch toSubmit = merged;
                        merged = next;
                        consumer.accept(toSubmit);
                        submitted = true;
                    }
                }
                currentList = null;
            }
            if (merged != null) {
                final ContrailBatch toSubmit = merged;
                merged = null;
                consumer.accept(toSubmit);
                submitted = true;
            }
            return submitted;
        } finally {
            if (merged != null) {
                merged.discard();
            }
            if (currentList != null) {
                discardBatchList(currentList);
            }
            for (int i = 0; i < slotCount; i++) {
                discardBatchList(slots.takePayload(startSlot + i));
            }
        }
    }

    static void discardBatchList(final List<ContrailBatch> batches) {
        if (batches == null) {
            return;
        }
        for (int i = 0, n = batches.size(); i < n; i++) {
            final ContrailBatch batch = batches.get(i);
            if (batch != null) {
                batches.set(i, null);
                batch.discard();
            }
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
