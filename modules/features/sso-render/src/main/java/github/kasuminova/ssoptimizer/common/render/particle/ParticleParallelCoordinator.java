package github.kasuminova.ssoptimizer.common.render.particle;

import com.fs.graphics.anim.Animation;
import com.fs.graphics.particle.BaseParticle;
import com.fs.graphics.particle.DynamicParticleGroup;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.renderers.damage.DebrisParticleSystem;
import com.fs.starfarer.renderers.damage.ExplosionParticleSystem;
import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.state.GlDispatch;
import github.kasuminova.ssoptimizer.bridge.state.RetainedListManager;
import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleParameters.Kind;
import github.kasuminova.ssoptimizer.common.runtime.ProfilerStateTracker;
import github.kasuminova.ssoptimizer.common.runtime.RenderThreadMode;
import github.kasuminova.stride.JobScheduler;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.RandomAccess;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 协调粒子推进与粒子渲染打包的帧内并行调度。
 * 工作线程只读写互不重叠的粒子实例或独占任务槽，不接触任何 OpenGL 或录制队列状态；
 * 主线程复用缓冲数组受重入标记保护，发生重入时自动退回串行路径。
 */
public final class ParticleParallelCoordinator {
    private static final Logger LOGGER = Logger.getLogger(ParticleParallelCoordinator.class);
    private static final long ERROR_LOG_INTERVAL_NANOS = 5_000_000_000L;
    private static final AtomicLong LAST_ERROR_LOG_NANOS = new AtomicLong();

    static final int MIN_PARALLEL_ADVANCE_PARTICLES = 512;
    static final int ADVANCE_CHUNK_SIZE = 256;
    static final int MIN_PARALLEL_COMPACT_PARTICLES = 1024;

    static final int MIN_PARALLEL_MULTI_GROUP_RENDER = 256;
    static final int MIN_PARALLEL_SINGLE_GROUP_RENDER = 512;
    static final int RENDER_CHUNK_SIZE = 256;

    private static boolean advancingParticles;
    private static boolean usingRemoveLookup;
    private static boolean renderingParticles;

    // 推进阶段主线程复用缓冲（仅在 !advancingParticles 保护内访问）
    private static ParticleRingBuffer[] advanceRings = new ParticleRingBuffer[32];
    private static ParticleRingBuffer[] advTaskRings = new ParticleRingBuffer[64];
    private static int[] advTaskStarts = new int[64];
    private static int[] advTaskEnds = new int[64];
    private static boolean[] advTaskWhole = new boolean[64];
    private static ParticleRingBuffer[] splitRings = new ParticleRingBuffer[16];
    private static final ArrayList<Animation> SERIAL_ANIMATIONS = new ArrayList<>(64);
    private static final IdentityHashMap<ParticleRingBuffer, Boolean> SEEN_ADVANCE_RINGS = new IdentityHashMap<>(32);
    private static final IdentityHashMap<Animation, Boolean> REMOVE_LOOKUP = new IdentityHashMap<>(32);

    // 渲染打包阶段主线程复用缓冲（仅在 !renderingParticles 保护内访问）
    private static ParticleRingBuffer[] renderTaskRings = new ParticleRingBuffer[64];
    private static int[] renderTaskStarts = new int[64];
    private static int[] renderTaskEnds = new int[64];
    private static Kind[] renderTaskKinds = new Kind[64];
    private static ParticleChunkBuffer[] renderChunks = new ParticleChunkBuffer[64];
    private static ParticleRingBuffer[] groupRings = new ParticleRingBuffer[32];
    private static Kind[] groupKinds = new Kind[32];
    private static int[] groupTaskStarts = new int[32];
    private static int[] groupTaskCounts = new int[32];
    private static int submitLastSrc = -1;
    private static int submitLastDst = -1;

    private ParticleParallelCoordinator() {
    }

    @FunctionalInterface
    interface SegmentConsumer {
        void accept(int blendSrc, int blendDst, ParticleParameters params);
    }

    public static void advanceAnimationManager(
            List<Animation> animations,
            List<Animation> added,
            List<Animation> removing,
            List<Animation> starting,
            float amount
    ) {
        starting.clear();
        if (!added.isEmpty()) {
            starting.addAll(added);
            added.clear();
            int startCount = starting.size();
            for (int i = 0; i < startCount; i++) {
                Animation anim = starting.get(i);
                anim.started();
                animations.add(anim);
            }
        }

        compactFinished(animations);

        if (!animations.isEmpty()) {
            if (canParallelAdvance()) {
                advanceAnimationsParallel(animations, amount);
            } else {
                advanceAnimationsSerial(animations, amount);
            }
        }

        compactRemovedAndFinished(animations, removing);
    }

    private static boolean canParallelAdvance() {
        if (advancingParticles || ProfilerStateTracker.isProfilerEnabled()) {
            return false;
        }
        return !SharedFrameWorkers.isWorkerThread() && !SharedFrameWorkers.isBatchActive();
    }

    private static void advanceAnimationsSerial(List<Animation> animations, float amount) {
        if (animations instanceof RandomAccess) {
            int count = animations.size();
            for (int i = 0; i < count; i++) {
                animations.get(i).advance(amount);
            }
            return;
        }
        for (Animation anim : animations) {
            anim.advance(amount);
        }
    }

    private static void advanceAnimationsParallel(List<Animation> animations, float amount) {
        advancingParticles = true;
        int ringCount = 0;
        int taskCount = 0;
        int splitCount = 0;
        try {
            SERIAL_ANIMATIONS.clear();
            SEEN_ADVANCE_RINGS.clear();
            int totalParticles = 0;
            int animCount = animations.size();
            for (int i = 0; i < animCount; i++) {
                Animation anim = animations.get(i);
                if (anim == null) {
                    continue;
                }
                Class<?> cls = anim.getClass();
                if (cls == DynamicParticleGroup.class) {
                    ParticleRingBuffer ring = extractParallelAdvanceRing((DynamicParticleGroup) anim);
                    if (ring != null && SEEN_ADVANCE_RINGS.put(ring, Boolean.TRUE) == null) {
                        ringCount = appendAdvanceRing(ring, ringCount);
                        totalParticles += ring.size();
                    } else if (ring != null
                            || ((ParticleGroupAccess) anim).ssoptimizer$isExternalListExposed()
                            || !((DynamicParticleGroup) anim).isEmpty()) {
                        SERIAL_ANIMATIONS.add(anim);
                    }
                } else if (cls == DebrisParticleSystem.class || cls == ExplosionParticleSystem.class) {
                    ParticleSystemAccess system = (ParticleSystemAccess) anim;
                    system.ssoptimizer$ensureViewportInitialized();
                    DynamicParticleGroup[] groups = system.ssoptimizer$particleGroups();
                    for (int g = 0; g < groups.length; g++) {
                        DynamicParticleGroup group = groups[g];
                        if (group == null) {
                            continue;
                        }
                        if (group.getClass() == DynamicParticleGroup.class) {
                            ParticleRingBuffer ring = extractParallelAdvanceRing(group);
                            if (ring != null && SEEN_ADVANCE_RINGS.put(ring, Boolean.TRUE) == null) {
                                ringCount = appendAdvanceRing(ring, ringCount);
                                totalParticles += ring.size();
                            } else if (ring != null
                                    || ((ParticleGroupAccess) group).ssoptimizer$isExternalListExposed()
                                    || !group.isEmpty()) {
                                SERIAL_ANIMATIONS.add(group);
                            }
                        } else {
                            SERIAL_ANIMATIONS.add(group);
                        }
                    }
                } else {
                    SERIAL_ANIMATIONS.add(anim);
                }
            }

            if (ringCount > 0) {
                if (totalParticles < MIN_PARALLEL_ADVANCE_PARTICLES) {
                    for (int i = 0; i < ringCount; i++) {
                        advanceRings[i].advance(amount);
                    }
                } else {
                    int splitParticles = 0;
                    for (int i = 0; i < ringCount; i++) {
                        ParticleRingBuffer ring = advanceRings[i];
                        int size = ring.size();
                        if (size <= ADVANCE_CHUNK_SIZE) {
                            taskCount = appendAdvanceTask(ring, 0, size, true, taskCount);
                        } else {
                            for (int start = 0; start < size; start += ADVANCE_CHUNK_SIZE) {
                                int end = Math.min(size, start + ADVANCE_CHUNK_SIZE);
                                taskCount = appendAdvanceTask(ring, start, end, false, taskCount);
                            }
                            splitCount = appendSplitRing(ring, splitCount);
                            splitParticles += size;
                        }
                    }

                    if (taskCount >= 2) {
                        final JobScheduler scheduler = SharedFrameWorkers.get();
                        final ParticleRingBuffer[] tasks = advTaskRings;
                        final int[] starts = advTaskStarts;
                        final int[] ends = advTaskEnds;
                        final boolean[] wholes = advTaskWhole;
                        scheduler.executeRanges(taskCount, 1, (lo, hi) -> {
                            for (int t = lo; t < hi; t++) {
                                if (wholes[t]) {
                                    tasks[t].advance(amount);
                                } else {
                                    tasks[t].advanceRange(starts[t], ends[t], amount);
                                }
                            }
                        });
                        if (splitCount >= 2 && splitParticles >= MIN_PARALLEL_COMPACT_PARTICLES) {
                            final ParticleRingBuffer[] toCompact = splitRings;
                            scheduler.executeIndexed(splitCount, idx -> toCompact[idx].compactExpired());
                        } else {
                            for (int i = 0; i < splitCount; i++) {
                                splitRings[i].compactExpired();
                            }
                        }
                    } else {
                        for (int i = 0; i < ringCount; i++) {
                            advanceRings[i].advance(amount);
                        }
                    }
                }
            }

            int serialCount = SERIAL_ANIMATIONS.size();
            for (int i = 0; i < serialCount; i++) {
                SERIAL_ANIMATIONS.get(i).advance(amount);
            }
        } finally {
            if (ringCount > 0) {
                Arrays.fill(advanceRings, 0, ringCount, null);
            }
            if (taskCount > 0) {
                Arrays.fill(advTaskRings, 0, taskCount, null);
            }
            if (splitCount > 0) {
                Arrays.fill(splitRings, 0, splitCount, null);
            }
            SERIAL_ANIMATIONS.clear();
            SEEN_ADVANCE_RINGS.clear();
            advancingParticles = false;
        }
    }

    private static ParticleRingBuffer extractParallelAdvanceRing(DynamicParticleGroup group) {
        ParticleRingBuffer ring = ((ParticleGroupAccess) group).ssoptimizer$getRingForParallel();
        if (ring == null || ring.isEmpty() || !ring.isAllKnownPureParticles()) {
            return null;
        }
        return ring;
    }

    static void compactFinished(List<Animation> animations) {
        int size = animations.size();
        if (size == 0) {
            return;
        }
        if (!(animations instanceof RandomAccess)) {
            Iterator<Animation> it = animations.iterator();
            while (it.hasNext()) {
                Animation anim = it.next();
                if (anim.isDone()) {
                    anim.finished();
                    it.remove();
                }
            }
            return;
        }
        int write = 0;
        for (int read = 0; read < size; read++) {
            Animation anim = animations.get(read);
            if (anim.isDone()) {
                anim.finished();
                if (animations.size() != size) {
                    cleanupPartialCompaction(animations, write, read);
                    return;
                }
                continue;
            }
            if (write != read) {
                animations.set(write, anim);
            }
            write++;
        }
        if (write < size) {
            animations.subList(write, size).clear();
        }
    }

    private static void cleanupPartialCompaction(List<Animation> animations, int write, int read) {
        if (animations.isEmpty()) {
            return;
        }
        int end = Math.min(read, animations.size());
        if (write < end) {
            animations.subList(write, end).clear();
        }
    }

    static void compactRemovedAndFinished(List<Animation> animations, List<Animation> removing) {
        int remCount = removing == null ? 0 : removing.size();
        if (remCount == 0) {
            compactFinished(animations);
            return;
        }
        if (animations.isEmpty()) {
            removing.clear();
            return;
        }

        Animation rem0 = null;
        Animation rem1 = null;
        Animation rem2 = null;
        Animation rem3 = null;
        IdentityHashMap<Animation, Boolean> removeMap = null;
        boolean ownsSharedMap = false;

        if (remCount <= 4) {
            rem0 = removing.get(0);
            if (remCount > 1) rem1 = removing.get(1);
            if (remCount > 2) rem2 = removing.get(2);
            if (remCount > 3) rem3 = removing.get(3);
            removing.clear();
        } else {
            if (!usingRemoveLookup) {
                usingRemoveLookup = true;
                removeMap = REMOVE_LOOKUP;
                removeMap.clear();
                ownsSharedMap = true;
            } else {
                removeMap = new IdentityHashMap<>(remCount * 2);
            }
            for (int i = 0; i < remCount; i++) {
                removeMap.put(removing.get(i), Boolean.TRUE);
            }
            removing.clear();
        }

        try {
            if (!(animations instanceof RandomAccess)) {
                Iterator<Animation> it = animations.iterator();
                while (it.hasNext()) {
                    Animation anim = it.next();
                    if (isMarkedRemoved(anim, remCount, rem0, rem1, rem2, rem3, removeMap)) {
                        it.remove();
                    } else if (anim.isDone()) {
                        anim.finished();
                        it.remove();
                    }
                }
                return;
            }

            int size = animations.size();
            int write = 0;
            for (int read = 0; read < size; read++) {
                Animation anim = animations.get(read);
                if (isMarkedRemoved(anim, remCount, rem0, rem1, rem2, rem3, removeMap)) {
                    continue;
                }
                if (anim.isDone()) {
                    anim.finished();
                    if (animations.size() != size) {
                        cleanupPartialCompaction(animations, write, read);
                        return;
                    }
                    continue;
                }
                if (write != read) {
                    animations.set(write, anim);
                }
                write++;
            }
            if (write < size) {
                animations.subList(write, size).clear();
            }
        } finally {
            if (ownsSharedMap) {
                REMOVE_LOOKUP.clear();
                usingRemoveLookup = false;
            }
        }
    }

    private static boolean isMarkedRemoved(
            Animation anim,
            int remCount,
            Animation rem0,
            Animation rem1,
            Animation rem2,
            Animation rem3,
            IdentityHashMap<Animation, Boolean> removeMap
    ) {
        if (removeMap != null) {
            return removeMap.containsKey(anim);
        }
        if (anim == rem0) return true;
        if (remCount > 1 && anim == rem1) return true;
        if (remCount > 2 && anim == rem2) return true;
        return remCount > 3 && anim == rem3;
    }

    public static boolean canParallelPackRender() {
        if (renderingParticles || !RenderThreadMode.isEnabled()) {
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
        if (SharedFrameWorkers.isWorkerThread() || SharedFrameWorkers.isBatchActive()) {
            return false;
        }
        return GlDispatch.canSubmitOwnedDraw();
    }

    public static void renderParticleGroups(DynamicParticleGroup[] groups, float dx, float dy) {
        if (groups == null || groups.length == 0) {
            return;
        }
        ViewportAPI viewport = DynamicParticleGroupRenderHelper.resolveCombatCullViewport(dx, dy);
        if (!canParallelPackRender()) {
            for (int i = 0; i < groups.length; i++) {
                renderGroupWithViewport(groups[i], dx, dy, viewport);
            }
            return;
        }

        int groupCount = groups.length;
        renderingParticles = true;
        int totalTasks = 0;
        try {
            ensureGroupPlanCapacity(groupCount);
            int totalParallelParticles = 0;
            for (int g = 0; g < groupCount; g++) {
                groupRings[g] = null;
                groupKinds[g] = null;
                groupTaskStarts[g] = -1;
                groupTaskCounts[g] = 0;

                DynamicParticleGroup group = groups[g];
                if (group == null || group.getClass() != DynamicParticleGroup.class) {
                    continue;
                }
                ParticleRingBuffer ring = ((ParticleGroupAccess) group).ssoptimizer$getRingForParallel();
                if (ring == null || ring.isEmpty() || !ring.isAllKnownPureParticles()) {
                    continue;
                }
                if (containsRingIdentity(groupRings, g, ring)) {
                    continue;
                }
                Kind kind = resolveKnownKind(ring.get(0));
                if (kind == null) {
                    continue;
                }

                int size = ring.size();
                groupRings[g] = ring;
                groupKinds[g] = kind;
                groupTaskStarts[g] = totalTasks;
                int chunks = 0;
                for (int start = 0; start < size; start += RENDER_CHUNK_SIZE) {
                    int end = Math.min(size, start + RENDER_CHUNK_SIZE);
                    totalTasks = appendRenderTask(ring, start, end, kind, totalTasks);
                    chunks++;
                }
                groupTaskCounts[g] = chunks;
                totalParallelParticles += size;
            }

            if (totalParallelParticles < MIN_PARALLEL_MULTI_GROUP_RENDER || totalTasks < 2) {
                for (int g = 0; g < groupCount; g++) {
                    renderGroupWithViewport(groups[g], dx, dy, viewport);
                }
                return;
            }

            dispatchParallelPack(totalTasks, dx, dy, viewport);

            for (int g = 0; g < groupCount; g++) {
                ParticleRingBuffer ring = groupRings[g];
                if (ring != null) {
                    submitGroupChunks(ring, groupKinds[g], renderChunks,
                            groupTaskStarts[g], groupTaskCounts[g], dx, dy, viewport);
                } else {
                    renderGroupWithViewport(groups[g], dx, dy, viewport);
                }
            }
        } finally {
            cleanupRenderScratch(totalTasks, groupCount);
            renderingParticles = false;
        }
    }

    static boolean tryRenderSingleGroupParallel(ParticleRingBuffer ring, float dx, float dy, ViewportAPI viewport) {
        int size = ring.size();
        if (size < MIN_PARALLEL_SINGLE_GROUP_RENDER
                || !ring.isAllKnownPureParticles()
                || !canParallelPackRender()) {
            return false;
        }
        Kind kind = resolveKnownKind(ring.get(0));
        if (kind == null) {
            return false;
        }

        renderingParticles = true;
        int totalTasks = 0;
        try {
            for (int start = 0; start < size; start += RENDER_CHUNK_SIZE) {
                int end = Math.min(size, start + RENDER_CHUNK_SIZE);
                totalTasks = appendRenderTask(ring, start, end, kind, totalTasks);
            }
            if (totalTasks < 2) {
                return false;
            }
            dispatchParallelPack(totalTasks, dx, dy, viewport);
            submitGroupChunks(ring, kind, renderChunks, 0, totalTasks, dx, dy, viewport);
            return true;
        } finally {
            cleanupRenderScratch(totalTasks, 0);
            renderingParticles = false;
        }
    }

    private static void dispatchParallelPack(int totalTasks, float dx, float dy, ViewportAPI viewport) {
        ensureRenderChunkCapacity(totalTasks);
        boolean useCull = viewport != null;
        float viewMinX = useCull ? viewport.getLLX() : 0.0f;
        float viewMinY = useCull ? viewport.getLLY() : 0.0f;
        float viewMaxX = useCull ? viewMinX + viewport.getVisibleWidth() : 0.0f;
        float viewMaxY = useCull ? viewMinY + viewport.getVisibleHeight() : 0.0f;
        float margin = DynamicParticleGroupRenderHelper.CULL_MARGIN;

        final ParticleRingBuffer[] rings = renderTaskRings;
        final int[] starts = renderTaskStarts;
        final int[] ends = renderTaskEnds;
        final Kind[] kinds = renderTaskKinds;
        final ParticleChunkBuffer[] chunks = renderChunks;

        SharedFrameWorkers.get().executeRanges(totalTasks, 1, (lo, hi) -> {
            for (int t = lo; t < hi; t++) {
                ParticleChunkBuffer chunk = chunks[t];
                Kind expectedKind = kinds[t];
                chunk.reset(expectedKind);
                try {
                    packRingRange(rings[t], starts[t], ends[t], expectedKind,
                            dx, dy, useCull, viewMinX, viewMinY, viewMaxX, viewMaxY, margin, chunk);
                } catch (Throwable unexpected) {
                    chunk.abortAndRelease();
                    logUnexpectedPackError(unexpected);
                }
            }
        });
    }

    static void packRingRange(
            ParticleRingBuffer ring,
            int logicalStart,
            int logicalEnd,
            Kind expectedKind,
            float dx,
            float dy,
            boolean useCull,
            float viewMinX,
            float viewMinY,
            float viewMaxX,
            float viewMaxY,
            float margin,
            ParticleChunkBuffer sink
    ) {
        int len = logicalEnd - logicalStart;
        if (len <= 0) {
            return;
        }
        BaseParticle[] arr = ring.rawElements();
        int cap = arr.length;
        int physStart = (ring.rawHead() + logicalStart) & (cap - 1);
        int firstLen = Math.min(len, cap - physStart);
        int firstEnd = physStart + firstLen;
        if (!packLinearSlice(arr, physStart, firstEnd, expectedKind,
                dx, dy, useCull, viewMinX, viewMinY, viewMaxX, viewMaxY, margin, sink)) {
            return;
        }
        int secondLen = len - firstLen;
        if (secondLen > 0) {
            packLinearSlice(arr, 0, secondLen, expectedKind,
                    dx, dy, useCull, viewMinX, viewMinY, viewMaxX, viewMaxY, margin, sink);
        }
    }

    private static boolean packLinearSlice(
            BaseParticle[] arr,
            int start,
            int end,
            Kind expectedKind,
            float dx,
            float dy,
            boolean useCull,
            float viewMinX,
            float viewMinY,
            float viewMaxX,
            float viewMaxY,
            float margin,
            ParticleChunkBuffer sink
    ) {
        if (useCull) {
            for (int i = start; i < end; i++) {
                BaseParticle particle = arr[i];
                if (!ParticleRingBuffer.isParticleVisible(
                        particle.getX(), particle.getY(), dx, dy,
                        viewMinX, viewMinY, viewMaxX, viewMaxY, margin)) {
                    continue;
                }
                if (!packKnownParticle(particle, expectedKind, sink)) {
                    sink.abortAndRelease();
                    return false;
                }
            }
        } else {
            for (int i = start; i < end; i++) {
                if (!packKnownParticle(arr[i], expectedKind, sink)) {
                    sink.abortAndRelease();
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean packKnownParticle(BaseParticle particle, Kind expectedKind, ParticleChunkBuffer sink) {
        if (!ParticleRingBuffer.isKnownPureParticle(particle) || !(particle instanceof ParticlePackable packable)) {
            return false;
        }
        if (packable.ssoptimizer$particleKind() != expectedKind) {
            return false;
        }
        packable.ssoptimizer$packInto(sink);
        return true;
    }

    private static void submitGroupChunks(
            ParticleRingBuffer ring,
            Kind kind,
            ParticleChunkBuffer[] chunks,
            int startSlot,
            int slotCount,
            float dx,
            float dy,
            ViewportAPI viewport
    ) {
        boolean anySegments = false;
        for (int i = 0; i < slotCount; i++) {
            ParticleChunkBuffer chunk = chunks[startSlot + i];
            if (chunk.isAborted()) {
                releaseChunkRange(chunks, startSlot, slotCount);
                DynamicParticleGroupRenderHelper.renderRingSerial(ring, dx, dy, viewport);
                return;
            }
            if (chunk.segmentCount() > 0) {
                anySegments = true;
            }
        }
        if (!anySegments) {
            return;
        }

        BaseParticle first = ring.get(0);
        boolean needsPerSegmentBlend = (kind == Kind.GENERIC || kind == Kind.NEBULA);
        GL11.glPushMatrix();
        GL11.glTranslatef(dx, dy, 0.0f);
        first.preBatch();
        try {
            submitLastSrc = -1;
            submitLastDst = -1;
            SegmentConsumer consumer = needsPerSegmentBlend
                    ? ParticleParallelCoordinator::submitSegmentWithBlend
                    : ParticleParallelCoordinator::submitSegmentFixedBlend;
            drainMergedSegments(chunks, startSlot, slotCount, needsPerSegmentBlend, consumer);
        } finally {
            first.postBatch();
            GL11.glTranslatef(-dx, -dy, 0.0f);
            GL11.glPopMatrix();
        }
    }

    private static void submitSegmentWithBlend(int src, int dst, ParticleParameters params) {
        boolean submitted = false;
        try {
            if (src != submitLastSrc || dst != submitLastDst) {
                GL11.glBlendFunc(src, dst);
                submitLastSrc = src;
                submitLastDst = dst;
            }
            submitted = true;
            ParticleBatchHelper.submitPacked(params);
        } finally {
            if (!submitted) {
                params.release();
            }
        }
    }

    private static void submitSegmentFixedBlend(int src, int dst, ParticleParameters params) {
        ParticleBatchHelper.submitPacked(params);
    }

    /**
     * 按任务槽与段顺序归并相邻同混合模式的粒子参数片段（单段不超过 {@link ParticleBatchHelper#MAX_PARTICLES}），
     * 并将所有权移交给 {@code consumer}；异常时保证未提交片段归还对象池。
     */
    static void drainMergedSegments(
            ParticleChunkBuffer[] chunks,
            int startSlot,
            int slotCount,
            boolean needsPerSegmentBlend,
            SegmentConsumer consumer
    ) {
        ParticleParameters merged = null;
        int mergedSrc = -1;
        int mergedDst = -1;
        try {
            for (int c = 0; c < slotCount; c++) {
                ParticleChunkBuffer chunk = chunks[startSlot + c];
                int segCount = chunk.segmentCount();
                for (int s = 0; s < segCount; s++) {
                    ParticleParameters seg = chunk.takeSegment(s);
                    if (seg == null) {
                        continue;
                    }
                    if (seg.isEmpty()) {
                        seg.release();
                        continue;
                    }
                    int src = chunk.blendSrc(s);
                    int dst = chunk.blendDst(s);
                    if (merged == null) {
                        merged = seg;
                        mergedSrc = src;
                        mergedDst = dst;
                        continue;
                    }
                    boolean sameBlend = !needsPerSegmentBlend || (src == mergedSrc && dst == mergedDst);
                    if (sameBlend && merged.quadCount() + seg.quadCount() <= ParticleBatchHelper.MAX_PARTICLES) {
                        merged.appendFrom(seg);
                        seg.release();
                    } else {
                        ParticleParameters toSubmit = merged;
                        int submitSrc = mergedSrc;
                        int submitDst = mergedDst;
                        merged = seg;
                        mergedSrc = src;
                        mergedDst = dst;
                        consumer.accept(submitSrc, submitDst, toSubmit);
                    }
                }
            }
            if (merged != null) {
                ParticleParameters toSubmit = merged;
                merged = null;
                consumer.accept(mergedSrc, mergedDst, toSubmit);
            }
        } finally {
            if (merged != null) {
                merged.release();
            }
            releaseChunkRange(chunks, startSlot, slotCount);
        }
    }

    private static void renderGroupWithViewport(DynamicParticleGroup group, float dx, float dy, ViewportAPI viewport) {
        if (group == null) {
            return;
        }
        if (group.getClass() == DynamicParticleGroup.class) {
            ParticleRingBuffer ring = ((ParticleGroupAccess) group).ssoptimizer$getRingForParallel();
            if (ring != null) {
                if (!ring.isEmpty()) {
                    DynamicParticleGroupRenderHelper.renderRingSerial(ring, dx, dy, viewport);
                }
                return;
            }
            if (!((ParticleGroupAccess) group).ssoptimizer$isExternalListExposed()) {
                return;
            }
        }
        group.render(dx, dy);
    }

    private static boolean containsRingIdentity(ParticleRingBuffer[] rings, int count, ParticleRingBuffer target) {
        for (int i = 0; i < count; i++) {
            if (rings[i] == target) {
                return true;
            }
        }
        return false;
    }

    private static Kind resolveKnownKind(BaseParticle particle) {
        if (!ParticleRingBuffer.isKnownPureParticle(particle) || !(particle instanceof ParticlePackable packable)) {
            return null;
        }
        return packable.ssoptimizer$particleKind();
    }

    private static void releaseChunkRange(ParticleChunkBuffer[] chunks, int startSlot, int slotCount) {
        for (int i = 0; i < slotCount; i++) {
            ParticleChunkBuffer chunk = chunks[startSlot + i];
            if (chunk != null) {
                chunk.releaseAll();
            }
        }
    }

    private static void cleanupRenderScratch(int totalTasks, int groupCount) {
        for (int i = 0; i < totalTasks; i++) {
            if (i < renderChunks.length && renderChunks[i] != null) {
                renderChunks[i].releaseAll();
            }
            renderTaskRings[i] = null;
            renderTaskKinds[i] = null;
        }
        if (groupCount > 0) {
            Arrays.fill(groupRings, 0, groupCount, null);
            Arrays.fill(groupKinds, 0, groupCount, null);
        }
    }

    private static int appendAdvanceRing(ParticleRingBuffer ring, int count) {
        if (count == advanceRings.length) {
            advanceRings = Arrays.copyOf(advanceRings, advanceRings.length << 1);
        }
        advanceRings[count] = ring;
        return count + 1;
    }

    private static int appendAdvanceTask(ParticleRingBuffer ring, int start, int end, boolean whole, int count) {
        if (count == advTaskRings.length) {
            int next = advTaskRings.length << 1;
            advTaskRings = Arrays.copyOf(advTaskRings, next);
            advTaskStarts = Arrays.copyOf(advTaskStarts, next);
            advTaskEnds = Arrays.copyOf(advTaskEnds, next);
            advTaskWhole = Arrays.copyOf(advTaskWhole, next);
        }
        advTaskRings[count] = ring;
        advTaskStarts[count] = start;
        advTaskEnds[count] = end;
        advTaskWhole[count] = whole;
        return count + 1;
    }

    private static int appendSplitRing(ParticleRingBuffer ring, int count) {
        if (count == splitRings.length) {
            splitRings = Arrays.copyOf(splitRings, splitRings.length << 1);
        }
        splitRings[count] = ring;
        return count + 1;
    }

    private static void ensureGroupPlanCapacity(int required) {
        if (required <= groupRings.length) {
            return;
        }
        int next = groupRings.length;
        while (next < required) {
            next <<= 1;
        }
        groupRings = Arrays.copyOf(groupRings, next);
        groupKinds = Arrays.copyOf(groupKinds, next);
        groupTaskStarts = Arrays.copyOf(groupTaskStarts, next);
        groupTaskCounts = Arrays.copyOf(groupTaskCounts, next);
    }

    private static int appendRenderTask(ParticleRingBuffer ring, int start, int end, Kind kind, int count) {
        if (count == renderTaskRings.length) {
            int next = renderTaskRings.length << 1;
            renderTaskRings = Arrays.copyOf(renderTaskRings, next);
            renderTaskStarts = Arrays.copyOf(renderTaskStarts, next);
            renderTaskEnds = Arrays.copyOf(renderTaskEnds, next);
            renderTaskKinds = Arrays.copyOf(renderTaskKinds, next);
        }
        renderTaskRings[count] = ring;
        renderTaskStarts[count] = start;
        renderTaskEnds[count] = end;
        renderTaskKinds[count] = kind;
        return count + 1;
    }

    private static void ensureRenderChunkCapacity(int required) {
        if (required > renderChunks.length) {
            int next = renderChunks.length;
            while (next < required) {
                next <<= 1;
            }
            renderChunks = Arrays.copyOf(renderChunks, next);
        }
        for (int i = 0; i < required; i++) {
            if (renderChunks[i] == null) {
                renderChunks[i] = new ParticleChunkBuffer();
            }
        }
    }

    private static void logUnexpectedPackError(Throwable unexpected) {
        long now = System.nanoTime();
        long last = LAST_ERROR_LOG_NANOS.get();
        if (now - last >= ERROR_LOG_INTERVAL_NANOS
                && LAST_ERROR_LOG_NANOS.compareAndSet(last, now)) {
            LOGGER.warn("[SSOptimizer] 粒子并行渲染打包异常，已自动回退该组至主线程串行渲染", unexpected);
        }
    }
}
