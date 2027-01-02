package github.kasuminova.ssoptimizer.common.render.contrail;

import com.fs.graphics.TextureObject;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.loading.specs.EngineSlot;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.parallel.FrozenFramePlan;
import github.kasuminova.flare2d.state.BlendEquation;
import github.kasuminova.flare2d.state.BlendFactor;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.common.render.list.RetainedListManager;
import github.kasuminova.ssoptimizer.common.runtime.ProfilerStateTracker;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailGroupAccessor;
import github.kasuminova.stride.JobScheduler;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

public final class ContrailBatchHelper {

    static final float CULL_PADDING          = 64.0f;
    static final int   MIN_PARALLEL_GROUPS   = 16;
    static final int   MIN_PARALLEL_SEGMENTS = 256;
    static final int   MIN_SLICE_SEGMENTS    = 128;
    static final int   MAX_SLICE_SEGMENTS    = 512;

    // 仅在主线程 !renderingContrails 保护内复用，重入时改用局部计划实例。
    private static boolean renderingContrails;

    private static final ContrailBucketPlan MAIN_PLAN = new ContrailBucketPlan();

    private static final ContrailFrozenSnapshot MAIN_FROZEN_SNAPSHOT = new ContrailFrozenSnapshot();

    private ContrailBatchHelper() {
    }

    public static boolean renderContrails(@Nullable Map<?, ?> groups, float alphaScale) {
        if (!GlDispatch.canSubmitOwnedDraw() || !ContrailDraw.canBeginRecording()) {
            return false;
        }

        Standard2DPipelines.recordLegacyTextureBlend(true, true, null, null, BlendEquation.INHERIT);
        final BlendMode baseBlend = BridgeSupport.resolveRecordingBlendMode(true, true);
        if (baseBlend == null) {
            return false;
        }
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
                    && canParallelRecord()
                    && plan.totalGroups() >= MIN_PARALLEL_GROUPS
                    && plan.totalSegments() >= MIN_PARALLEL_SEGMENTS) {
                JobScheduler scheduler = SharedFrameWorkers.get();
                int workers = scheduler.parallelism();
                if (workers > 1) {
                    int sliceTarget = computeSliceSegmentTarget(plan.totalSegments(), workers);
                    int taskCount = plan.buildParallelTasks(sliceTarget);
                    if (taskCount >= 2) {
                        renderBucketsParallel(plan, orderedCount, taskCount, alphaScale, baseBlend, scheduler);
                        return true;
                    }
                }
            }

            renderBucketsSerial(plan, orderedCount, alphaScale);
            return true;
        } finally {
            if (ownsMainPlan) {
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
            float alphaScale
    ) {
        boolean blendSet = false;
        boolean activeGlow = false;
        TextureObject boundTexture = null;
        try (ContrailRecorder recorder = new ContrailRecorder(alphaScale, ContrailBatch::enqueue)) {
            for (int o = 0; o < orderedCount; o++) {
                ContrailBucketPlan.Bucket bucket = plan.orderedBucket(o);
                TextureObject texture = (TextureObject) bucket.texture;
                if (texture == null) {
                    continue;
                }
                if (!blendSet || activeGlow != bucket.glow) {
                    recorder.flush();
                    applyBucketBlend(bucket.glow);
                    blendSet = true;
                    activeGlow = bucket.glow;
                }
                if (texture != boundTexture) {
                    recorder.flush();
                    texture.bind();
                    boundTexture = texture;
                }
                @Nullable ContrailGroupAccessor[] bucketGroups = bucket.groups;
                int count = bucket.groupCount;
                for (int g = 0; g < count; g++) {
                    ContrailGroupAccessor group = bucketGroups[g];
                    if (group != null) {
                        recorder.capture(group, group.ssoptimizer$getSegments());
                    }
                }
            }
            recorder.finish(true);
        }
    }

    private static void renderBucketsParallel(
            ContrailBucketPlan plan,
            int orderedCount,
            int taskCount,
            float alphaScale,
            BlendMode baseBlend,
            JobScheduler scheduler
    ) {
        final ContrailDraw.CurrentColor currentColor = new ContrailDraw.CurrentColor();
        MAIN_FROZEN_SNAPSHOT.extractTasks(plan, taskCount);
        final BlendMode nonGlowBlend = ContrailDraw.resolveBucketBlendMode(baseBlend, false);
        final BlendMode glowBlend = ContrailDraw.resolveBucketBlendMode(baseBlend, true);

        final ParallelPublishState publisher = new ParallelPublishState(currentColor);
        try (FrozenFramePlan<FrozenSliceTask, EncodedContrailSlice> framePlan = new FrozenFramePlan<>(
                scheduler,
                "render.contrail.batch",
                2,
                task -> encodeFrozenSlice(MAIN_FROZEN_SNAPSHOT, task, alphaScale, currentColor),
                publisher::publish,
                ContrailBatchHelper::releaseEncodedSlice)) {
            for (int o = 0; o < orderedCount; o++) {
                final ContrailBucketPlan.Bucket bucket = plan.orderedBucket(o);
                final TextureObject texture = (TextureObject) bucket.texture;
                final BlendMode blendMode = bucket.glow ? glowBlend : nonGlowBlend;
                final int startSlot = plan.bucketTaskStart(o);
                final int endSlot = startSlot + plan.bucketTaskCount(o);
                for (int t = startSlot; t < endSlot; t++) {
                    framePlan.enqueueFrozen(new FrozenSliceTask(o, t, bucket.glow, texture, blendMode));
                }
            }
            framePlan.finish();
        }
        if (publisher.anySubmitted) {
            currentColor.restore(true);
        }
    }

    static void runFrozenPlanForBatches(
            final ContrailBucketPlan plan,
            final int orderedCount,
            final ContrailFrozenSnapshot snapshot,
            final float alphaScale,
            final ContrailDraw.CurrentColor currentColor,
            final JobScheduler scheduler,
            final BiConsumer<Integer, ContrailBatch> bucketBatchConsumer
    ) {
        final int[] activeBucket = {-1};
        try (BucketBatchMerger merger = new BucketBatchMerger();
             FrozenFramePlan<FrozenSliceTask, EncodedContrailSlice> framePlan = new FrozenFramePlan<>(
                     scheduler,
                     "render.contrail.batch",
                     2,
                     task -> encodeFrozenSlice(snapshot, task, alphaScale, currentColor),
                     slice -> {
                         if (slice.bucketIndex != activeBucket[0]) {
                             final int prevBucket = activeBucket[0];
                             if (prevBucket >= 0) {
                                 merger.flush(batch -> bucketBatchConsumer.accept(prevBucket, batch));
                             }
                             activeBucket[0] = slice.bucketIndex;
                         }
                         final int currentBucket = slice.bucketIndex;
                         if (slice.items != null) {
                             for (int i = 0, n = slice.items.size(); i < n; i++) {
                                 final Object item = slice.items.get(i);
                                 slice.items.set(i, null);
                                 if (item instanceof ContrailBatch batch) {
                                     merger.accept(batch, ready -> bucketBatchConsumer.accept(currentBucket, ready));
                                 }
                             }
                         }
                     },
                     ContrailBatchHelper::releaseEncodedSlice)) {
            for (int o = 0; o < orderedCount; o++) {
                final int startSlot = plan.bucketTaskStart(o);
                final int endSlot = startSlot + plan.bucketTaskCount(o);
                for (int t = startSlot; t < endSlot; t++) {
                    framePlan.enqueueFrozen(new FrozenSliceTask(o, t, false, null, null));
                }
            }
            framePlan.finish();
            if (activeBucket[0] >= 0) {
                final int lastBucket = activeBucket[0];
                merger.flush(batch -> bucketBatchConsumer.accept(lastBucket, batch));
            }
        }
    }

    private static @Nullable EncodedContrailSlice encodeFrozenSlice(final ContrailFrozenSnapshot snapshot,
                                                                    final FrozenSliceTask task,
                                                                    final float alphaScale,
                                                                    final ContrailDraw.CurrentColor currentColor) {
        final List<@Nullable ContrailBatch> encoded = new ArrayList<>(2);
        try (ContrailRecorder workerRecorder = new ContrailRecorder(alphaScale, currentColor, encoded::add)) {
            final int end = snapshot.taskGroupEnd(task.taskIndex());
            for (int g = snapshot.taskGroupStart(task.taskIndex()); g < end; g++) {
                workerRecorder.captureFrozenGroup(snapshot, g);
            }
            workerRecorder.flush();
        } catch (Throwable failure) {
            discardBatchList(encoded);
            throw failure;
        }
        if (encoded.isEmpty()) {
            return null;
        }
        final BlendMode blendMode = task.blendMode();
        if (blendMode == null) {
            return EncodedContrailSlice.ofBatches(task.bucketIndex(), task.glow(), task.texture(), encoded);
        }
        if (encoded.size() == 1) {
            final ContrailBatch only = encoded.get(0);
            if (only == null) {
                return null;
            }
            if (only.vertexCount() < 3) {
                only.discard();
                return null;
            }
            final ContrailDraw.EncodedSegment seg = ContrailDraw.encodeBatchToSegment(only, blendMode);
            return EncodedContrailSlice.ofSingleSegment(
                    task.bucketIndex(), task.glow(), task.texture(), seg.segment(), seg.lastRgba());
        }
        final List<@Nullable Object> segments = new ArrayList<>(encoded.size());
        try {
            for (int i = 0, n = encoded.size(); i < n; i++) {
                final ContrailBatch batch = encoded.get(i);
                encoded.set(i, null);
                if (batch == null) {
                    continue;
                }
                if (batch.vertexCount() < 3) {
                    batch.discard();
                    continue;
                }
                segments.add(ContrailDraw.encodeBatchToSegment(batch, blendMode));
            }
            if (segments.isEmpty()) {
                return null;
            }
            return EncodedContrailSlice.ofItems(task.bucketIndex(), task.glow(), task.texture(), segments);
        } catch (Throwable failure) {
            discardBatchList(encoded);
            releaseSliceItems(segments);
            throw failure;
        }
    }

    private static void applyBucketBlend(final boolean glow) {
        BridgeSupport.recordLegacyTextureBlend(
                true,
                true,
                BlendFactor.SRC_ALPHA,
                glow ? BlendFactor.ONE : BlendFactor.ONE_MINUS_SRC_ALPHA,
                BlendEquation.INHERIT);
    }

    private static void releaseEncodedSlice(final @Nullable EncodedContrailSlice slice) {
        if (slice == null) {
            return;
        }
        if (slice.singleSegment != null) {
            final CommandSegment seg = slice.singleSegment;
            slice.singleSegment = null;
            seg.release();
        }
        if (slice.items != null) {
            releaseSliceItems(slice.items);
            slice.items = null;
        }
    }

    private static void releaseSliceItems(final List<@Nullable Object> items) {
        for (int i = 0, n = items.size(); i < n; i++) {
            final Object item = items.get(i);
            items.set(i, null);
            if (item instanceof ContrailDraw.EncodedSegment seg) {
                seg.segment().release();
            } else if (item instanceof ContrailBatch batch) {
                batch.discard();
            }
        }
    }

    static void discardBatchList(final @Nullable List<@Nullable ContrailBatch> batches) {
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

    private static boolean canParallelRecord() {
        if (!SsoConfig.getBoolean(SsoConfigSchema.RENDER_COMBAT_CONTRAIL_PARALLEL)) {
            return false;
        }
        if (BridgeSupport.installedQueue() == null
                || !BridgeSupport.isMainRecordingThread()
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

    private record FrozenSliceTask(
            int bucketIndex,
            int taskIndex,
            boolean glow,
            @Nullable TextureObject texture,
            @Nullable BlendMode blendMode
    ) {
    }

    private static final class EncodedContrailSlice {

        final int     bucketIndex;
        final boolean glow;
        final int     singleLastRgba;

        final @Nullable TextureObject texture;
        @Nullable
        CommandSegment                singleSegment;

        @Nullable
        List<@Nullable Object> items;

        private EncodedContrailSlice(final int bucketIndex,
                                     final boolean glow,
                                     final @Nullable TextureObject texture,
                                     final @Nullable CommandSegment singleSegment,
                                     final int singleLastRgba,
                                     final @Nullable List<@Nullable Object> items) {
            this.bucketIndex = bucketIndex;
            this.glow = glow;
            this.texture = texture;
            this.singleSegment = singleSegment;
            this.singleLastRgba = singleLastRgba;
            this.items = items;
        }

        static EncodedContrailSlice ofSingleSegment(final int bucketIndex,
                                                    final boolean glow,
                                                    final @Nullable TextureObject texture,
                                                    final CommandSegment segment,
                                                    final int lastRgba) {
            return new EncodedContrailSlice(bucketIndex, glow, texture, segment, lastRgba, null);
        }

        static EncodedContrailSlice ofBatches(final int bucketIndex,
                                              final boolean glow,
                                              final @Nullable TextureObject texture,
                                              final List<@Nullable ContrailBatch> batches) {
            final List<@Nullable Object> items = new ArrayList<>(batches.size());
            items.addAll(batches);
            batches.clear();
            return new EncodedContrailSlice(bucketIndex, glow, texture, null, 0, items);
        }

        static EncodedContrailSlice ofItems(final int bucketIndex,
                                            final boolean glow,
                                            final @Nullable TextureObject texture,
                                            final List<@Nullable Object> items) {
            return new EncodedContrailSlice(bucketIndex, glow, texture, null, 0, items);
        }

    }

    private static final class ParallelPublishState {

        private final ContrailDraw.CurrentColor currentColor;

        private boolean blendSet;
        private boolean activeGlow;

        private @Nullable TextureObject boundTexture;

        boolean anySubmitted;

        ParallelPublishState(final ContrailDraw.CurrentColor currentColor) {
            this.currentColor = currentColor;
        }

        void publish(final EncodedContrailSlice slice) {
            if (slice.singleSegment != null) {
                applyBucketState(slice.glow, slice.texture);
                final CommandSegment seg = slice.singleSegment;
                slice.singleSegment = null;
                submitPublishedSegment(seg, slice.singleLastRgba);
                anySubmitted = true;
                return;
            }
            final List<@Nullable Object> items = slice.items;
            if (items == null) {
                return;
            }
            for (int i = 0, n = items.size(); i < n; i++) {
                final Object item = items.get(i);
                items.set(i, null);
                if (item instanceof ContrailDraw.EncodedSegment seg) {
                    applyBucketState(slice.glow, slice.texture);
                    submitPublishedSegment(seg.segment(), seg.lastRgba());
                    anySubmitted = true;
                }
            }
        }

        private void submitPublishedSegment(final CommandSegment segment, final int lastRgba) {
            boolean submitted = false;
            try {
                BridgeSupport.submitCommandSegment(segment);
                submitted = true;
            } finally {
                if (!submitted) {
                    segment.release();
                }
            }
            currentColor.setRgba(lastRgba);
        }

        private void applyBucketState(final boolean glow, final @Nullable TextureObject texture) {
            if (!blendSet || activeGlow != glow) {
                applyBucketBlend(glow);
                blendSet = true;
                activeGlow = glow;
            }
            if (texture != null && texture != boundTexture) {
                texture.bind();
                boundTexture = texture;
            }
        }

    }

    static final class BucketBatchMerger implements AutoCloseable {

        private @Nullable ContrailBatch merged;

        void accept(final @Nullable ContrailBatch next, final Consumer<ContrailBatch> consumer) {
            if (next == null) {
                return;
            }
            if (next.empty()) {
                next.discard();
                return;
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
            }
        }

        void flush(final Consumer<ContrailBatch> consumer) {
            if (merged != null) {
                final ContrailBatch toSubmit = merged;
                merged = null;
                consumer.accept(toSubmit);
            }
        }

        @Override
        public void close() {
            if (merged != null) {
                merged.discard();
                merged = null;
            }
        }

    }

}
