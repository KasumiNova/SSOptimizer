package github.kasuminova.ssoptimizer.common.render.particle;

import com.fs.graphics.anim.Animation;
import com.fs.graphics.particle.BaseParticle;
import com.fs.graphics.particle.DynamicParticleGroup;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.renderers.damage.DebrisParticleSystem;
import com.fs.starfarer.renderers.damage.ExplosionParticleSystem;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.parallel.OrderedSlotBatch;
import github.kasuminova.flare2d.parallel.SlotState;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.common.render.list.RetainedListManager;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleParameters.Kind;
import github.kasuminova.ssoptimizer.common.runtime.ProfilerStateTracker;
import github.kasuminova.stride.JobScheduler;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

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

    private static final long       ERROR_LOG_INTERVAL_NANOS = 5_000_000_000L;
    private static final AtomicLong LAST_ERROR_LOG_NANOS     = new AtomicLong();

    static final int MIN_PARALLEL_ADVANCE_PARTICLES = 512;
    static final int MIN_PARALLEL_COMPACT_PARTICLES = 1024;

    static final int ADVANCE_CHUNK_SIZE = 256;

    static final int MIN_PARALLEL_MULTI_GROUP_RENDER  = 256;
    static final int MIN_PARALLEL_SINGLE_GROUP_RENDER = 256;

    static final int RENDER_CHUNK_SIZE = 128;

    private static boolean advancingParticles;
    private static boolean usingRemoveLookup;
    private static boolean renderingParticles;

    // 推进阶段主线程复用缓冲（仅在 !advancingParticles 保护内访问）
    private static @Nullable ParticleRingBuffer[]   advanceRings;
    private static @Nullable DynamicParticleGroup[] advanceGroups;
    private static @Nullable ParticleRingBuffer[]   advTaskRings;
    private static @Nullable DynamicParticleGroup[] advTaskGroups;
    private static @Nullable ParticleRingBuffer[]   splitRings;
    private static @Nullable ParticleRingBuffer[]   lockedAdvanceRings;

    private static int[]     advTaskStarts  = new int[64];
    private static int[]     advTaskEnds    = new int[64];
    private static boolean[] advTaskWhole   = new boolean[64];
    private static boolean[] advTaskRetired = new boolean[64];

    private static final ArrayList<Animation> SERIAL_ANIMATIONS = new ArrayList<>(64);

    private static final IdentityHashMap<ParticleRingBuffer, Boolean> SEEN_ADVANCE_RINGS = new IdentityHashMap<>(32);
    private static final IdentityHashMap<Animation, Boolean>          REMOVE_LOOKUP      = new IdentityHashMap<>(32);

    // 渲染打包阶段主线程复用缓冲（仅在 !renderingParticles 保护内访问）
    private static @Nullable ParticleRingBuffer[]  renderTaskRings;
    private static @Nullable ParticleChunkBuffer[] renderChunks;

    private static @Nullable Kind[]      renderTaskKinds;
    private static @Nullable BlendMode[] renderTaskFixedBlends;

    private static int[] renderTaskStarts = new int[64];
    private static int[] renderTaskEnds   = new int[64];

    private static final OrderedSlotBatch<ParticleChunkBuffer> RENDER_SLOT_BATCH = new OrderedSlotBatch<>(64);

    private static @Nullable ParticleRingBuffer[] groupRings;
    private static @Nullable BaseParticle[]       groupFirstParticles;
    private static @Nullable ParticleRingBuffer[] lockedRenderRings;

    private static @Nullable Kind[] groupKinds;

    private static int[] groupTaskStarts = new int[32];
    private static int[] groupTaskCounts = new int[32];

    private static int submitLastSrc = -1;
    private static int submitLastDst = -1;

    static {
        advanceRings = new ParticleRingBuffer[32];
        advanceGroups = new DynamicParticleGroup[32];
        advTaskRings = new ParticleRingBuffer[64];
        advTaskGroups = new DynamicParticleGroup[64];
        splitRings = new ParticleRingBuffer[16];
        lockedAdvanceRings = new ParticleRingBuffer[16];
        renderTaskRings = new ParticleRingBuffer[64];
        renderChunks = new ParticleChunkBuffer[64];
        renderTaskKinds = new Kind[64];
        renderTaskFixedBlends = new BlendMode[64];
        groupRings = new ParticleRingBuffer[32];
        groupFirstParticles = new BaseParticle[32];
        lockedRenderRings = new ParticleRingBuffer[32];
        groupKinds = new Kind[32];
    }

    private ParticleParallelCoordinator() {
    }

    @FunctionalInterface
    interface SegmentConsumer { void accept(int blendSrc, int blendDst, ParticleParameters params); }

    public static void advanceAnimationManager(List<Animation> animations,
                                               List<Animation> added,
                                               List<Animation> removing,
                                               List<Animation> starting,
                                               float amount) {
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
        int lockedSplitCount = 0;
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
                    DynamicParticleGroup group = (DynamicParticleGroup) anim;
                    ParticleRingBuffer ring = ((ParticleGroupAccess) group).ssoptimizer$getRingForParallel();
                    if (ring != null) {
                        int probedSize = ring.probeParallelAdvanceSize();
                        if (probedSize > 0) {
                            if (SEEN_ADVANCE_RINGS.put(ring, Boolean.TRUE) == null) {
                                ringCount = appendAdvanceRing(ring, group, ringCount);
                                totalParticles += probedSize;
                            } else {
                                SERIAL_ANIMATIONS.add(group);
                            }
                        } else if (probedSize < 0) {
                            SERIAL_ANIMATIONS.add(group);
                        }
                    } else if (((ParticleGroupAccess) group).ssoptimizer$isExternalListExposed() || !group.isEmpty()) {
                        SERIAL_ANIMATIONS.add(group);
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
                            ParticleRingBuffer ring = ((ParticleGroupAccess) group).ssoptimizer$getRingForParallel();
                            if (ring != null) {
                                int probedSize = ring.probeParallelAdvanceSize();
                                if (probedSize > 0) {
                                    if (SEEN_ADVANCE_RINGS.put(ring, Boolean.TRUE) == null) {
                                        ringCount = appendAdvanceRing(ring, group, ringCount);
                                        totalParticles += probedSize;
                                    } else {
                                        SERIAL_ANIMATIONS.add(group);
                                    }
                                } else if (probedSize < 0) {
                                    SERIAL_ANIMATIONS.add(group);
                                }
                            } else if (((ParticleGroupAccess) group).ssoptimizer$isExternalListExposed() || !group.isEmpty()) {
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
                        ParticleRingBuffer ring = advanceRings[i];
                        DynamicParticleGroup group = advanceGroups[i];
                        if (ring != null && !ring.tryAdvance(amount) && group != null) {
                            SERIAL_ANIMATIONS.add(group);
                        }
                    }
                } else {
                    int splitParticles = 0;
                    for (int i = 0; i < ringCount; i++) {
                        ParticleRingBuffer ring = advanceRings[i];
                        DynamicParticleGroup group = advanceGroups[i];
                        if (ring == null || group == null) {
                            continue;
                        }
                        ring.beginParallelRead();
                        boolean keepLock = false;
                        try {
                            if (ring.isRetiredUnlocked()) {
                                SERIAL_ANIMATIONS.add(group);
                                continue;
                            }
                            int size = ring.sizeUnlocked();
                            if (size == 0) {
                                continue;
                            }
                            if (!ring.isAllKnownPureParticlesUnlocked()) {
                                SERIAL_ANIMATIONS.add(group);
                                continue;
                            }
                            if (size <= ADVANCE_CHUNK_SIZE) {
                                taskCount = appendAdvanceTask(ring, group, 0, size, true, taskCount);
                            } else {
                                for (int start = 0; start < size; start += ADVANCE_CHUNK_SIZE) {
                                    int end = Math.min(size, start + ADVANCE_CHUNK_SIZE);
                                    taskCount = appendAdvanceTask(ring, group, start, end, false, taskCount);
                                }
                                splitCount = appendSplitRing(ring, splitCount);
                                lockedSplitCount = appendLockedAdvanceRing(ring, lockedSplitCount);
                                splitParticles += size;
                                keepLock = true;
                            }
                        } finally {
                            if (!keepLock) {
                                ring.endParallelRead();
                            }
                        }
                    }

                    if (taskCount >= 2) {
                        final JobScheduler scheduler = SharedFrameWorkers.get();
                        final @Nullable ParticleRingBuffer[] tasks = advTaskRings;
                        final int[] starts = advTaskStarts;
                        final int[] ends = advTaskEnds;
                        final boolean[] wholes = advTaskWhole;
                        final boolean[] retiredFlags = advTaskRetired;
                        try {
                            scheduler.executeRanges("render.particle.advance", taskCount, 1, (lo, hi) -> {
                                for (int t = lo; t < hi; t++) {
                                    ParticleRingBuffer taskRing = tasks[t];
                                    if (taskRing == null) {
                                        retiredFlags[t] = false;
                                        continue;
                                    }
                                    if (wholes[t]) {
                                        retiredFlags[t] = !taskRing.tryAdvance(amount);
                                    } else {
                                        retiredFlags[t] = false;
                                        taskRing.advanceRange(starts[t], ends[t], amount);
                                    }
                                }
                            });
                        } finally {
                            releaseLockedAdvanceRings(lockedSplitCount);
                            lockedSplitCount = 0;
                        }
                        for (int t = 0; t < taskCount; t++) {
                            DynamicParticleGroup group = advTaskGroups[t];
                            if (advTaskRetired[t] && group != null) {
                                SERIAL_ANIMATIONS.add(group);
                            }
                        }
                        if (splitCount >= 2 && splitParticles >= MIN_PARALLEL_COMPACT_PARTICLES) {
                            final @Nullable ParticleRingBuffer[] toCompact = splitRings;
                            scheduler.executeIndexed("render.particle.compact", splitCount, idx -> {
                                ParticleRingBuffer r = toCompact[idx];
                                if (r != null) {
                                    r.compactExpired();
                                }
                            });
                        } else {
                            for (int i = 0; i < splitCount; i++) {
                                ParticleRingBuffer r = splitRings[i];
                                if (r != null) {
                                    r.compactExpired();
                                }
                            }
                        }
                    } else {
                        if (lockedSplitCount > 0) {
                            releaseLockedAdvanceRings(lockedSplitCount);
                            lockedSplitCount = 0;
                        }
                        for (int i = 0; i < taskCount; i++) {
                            ParticleRingBuffer taskRing = advTaskRings[i];
                            DynamicParticleGroup group = advTaskGroups[i];
                            if (taskRing != null && !taskRing.tryAdvance(amount) && group != null) {
                                SERIAL_ANIMATIONS.add(group);
                            }
                        }
                    }
                }
            }

            int serialCount = SERIAL_ANIMATIONS.size();
            for (int i = 0; i < serialCount; i++) {
                SERIAL_ANIMATIONS.get(i).advance(amount);
            }
        } finally {
            if (lockedSplitCount > 0) {
                releaseLockedAdvanceRings(lockedSplitCount);
            }
            if (ringCount > 0) {
                Arrays.fill(advanceRings, 0, ringCount, null);
                Arrays.fill(advanceGroups, 0, ringCount, null);
            }
            if (taskCount > 0) {
                Arrays.fill(advTaskRings, 0, taskCount, null);
                Arrays.fill(advTaskGroups, 0, taskCount, null);
            }
            if (splitCount > 0) {
                Arrays.fill(splitRings, 0, splitCount, null);
            }
            SERIAL_ANIMATIONS.clear();
            SEEN_ADVANCE_RINGS.clear();
            advancingParticles = false;
        }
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

    static void compactRemovedAndFinished(List<Animation> animations, @Nullable List<Animation> removing) {
        if (removing == null || removing.isEmpty()) {
            compactFinished(animations);
            return;
        }
        int remCount = removing.size();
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
            if (remCount > 1) {
                rem1 = removing.get(1);
            }
            if (remCount > 2) {
                rem2 = removing.get(2);
            }
            if (remCount > 3) {
                rem3 = removing.get(3);
            }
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

    private static boolean isMarkedRemoved(Animation anim,
                                           int remCount,
                                           @Nullable Animation rem0,
                                           @Nullable Animation rem1,
                                           @Nullable Animation rem2,
                                           @Nullable Animation rem3,
                                           @Nullable IdentityHashMap<Animation, Boolean> removeMap) {
        if (removeMap != null) {
            return removeMap.containsKey(anim);
        }
        if (anim == rem0) {
            return true;
        }
        if (remCount > 1 && anim == rem1) {
            return true;
        }
        if (remCount > 2 && anim == rem2) {
            return true;
        }
        return remCount > 3 && anim == rem3;
    }

    public static boolean canParallelPackRender() {
        if (renderingParticles) {
            return false;
        }
        if (BridgeSupport.installedQueue() == null
                || !BridgeSupport.isMainRecordingThread()
                || BridgeSupport.isRecordingCompilingDisplayList()) {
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
        return GlDispatch.canSubmitOwnedDraw()
                && BridgeSupport.resolveRecordingBlendMode(false, true) != null;
    }

    public static void renderParticleGroups(@Nullable DynamicParticleGroup @Nullable [] groups, float dx, float dy) {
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
        int lockedRenderCount = 0;
        try {
            ensureGroupPlanCapacity(groupCount);
            int totalParallelParticles = 0;
            for (int g = 0; g < groupCount; g++) {
                groupRings[g] = null;
                groupKinds[g] = null;
                groupFirstParticles[g] = null;
                groupTaskStarts[g] = -1;
                groupTaskCounts[g] = 0;

                DynamicParticleGroup group = groups[g];
                if (group == null || group.getClass() != DynamicParticleGroup.class) {
                    continue;
                }
                ParticleRingBuffer ring = ((ParticleGroupAccess) group).ssoptimizer$getRingForParallel();
                if (ring == null || containsRingIdentity(groupRings, g, ring)) {
                    continue;
                }
                ring.beginParallelRead();
                boolean keepLock = false;
                try {
                    if (ring.isRetiredUnlocked()) {
                        continue;
                    }
                    int size = ring.sizeUnlocked();
                    if (size == 0 || !ring.isAllKnownPureParticlesUnlocked()) {
                        continue;
                    }
                    BaseParticle first = ring.getUnlocked(0);
                    Kind kind = resolveKnownKind(first);
                    if (kind == null) {
                        continue;
                    }

                    groupRings[g] = ring;
                    groupKinds[g] = kind;
                    groupFirstParticles[g] = first;
                    groupTaskStarts[g] = totalTasks;
                    final BlendMode fixedBlend = ParticleBatchGl.resolveFixedBlendMode(kind, first);
                    int chunks = 0;
                    for (int start = 0; start < size; start += RENDER_CHUNK_SIZE) {
                        int end = Math.min(size, start + RENDER_CHUNK_SIZE);
                        totalTasks = appendRenderTask(ring, start, end, kind, fixedBlend, totalTasks);
                        chunks++;
                    }
                    groupTaskCounts[g] = chunks;
                    totalParallelParticles += size;
                    lockedRenderCount = appendLockedRenderRing(ring, lockedRenderCount);
                    keepLock = true;
                } finally {
                    if (!keepLock) {
                        ring.endParallelRead();
                    }
                }
            }

            if (totalParallelParticles < MIN_PARALLEL_MULTI_GROUP_RENDER || totalTasks < 2) {
                releaseLockedRenderRings(lockedRenderCount);
                lockedRenderCount = 0;
                for (int g = 0; g < groupCount; g++) {
                    renderGroupWithViewport(groups[g], dx, dy, viewport);
                }
                return;
            }

            try {
                dispatchParallelPack(totalTasks, dx, dy, viewport);
            } finally {
                releaseLockedRenderRings(lockedRenderCount);
                lockedRenderCount = 0;
            }

            for (int g = 0; g < groupCount; g++) {
                ParticleRingBuffer ring = groupRings[g];
                Kind kind = groupKinds[g];
                BaseParticle first = groupFirstParticles[g];
                if (ring != null && kind != null && first != null) {
                    submitGroupChunks(ring, kind, first, renderChunks,
                            groupTaskStarts[g], groupTaskCounts[g], dx, dy, viewport);
                } else {
                    renderGroupWithViewport(groups[g], dx, dy, viewport);
                }
            }
        } finally {
            if (lockedRenderCount > 0) {
                releaseLockedRenderRings(lockedRenderCount);
            }
            cleanupRenderScratch(totalTasks, groupCount);
            renderingParticles = false;
        }
    }

    static void renderSingleGroupParallelConsumingReadLock(ParticleRingBuffer ring,
                                                           int size,
                                                           BaseParticle first,
                                                           Kind kind,
                                                           float dx,
                                                           float dy,
                                                           @Nullable ViewportAPI viewport) {
        boolean readLocked = true;
        int totalTasks = 0;
        renderingParticles = true;
        try {
            final BlendMode fixedBlend = ParticleBatchGl.resolveFixedBlendMode(kind, first);
            for (int start = 0; start < size; start += RENDER_CHUNK_SIZE) {
                int end = Math.min(size, start + RENDER_CHUNK_SIZE);
                totalTasks = appendRenderTask(ring, start, end, kind, fixedBlend, totalTasks);
            }
            dispatchParallelPack(totalTasks, dx, dy, viewport);
            ring.endParallelRead();
            readLocked = false;
            submitGroupChunks(ring, kind, first, renderChunks, 0, totalTasks, dx, dy, viewport);
        } finally {
            if (readLocked) {
                ring.endParallelRead();
            }
            cleanupRenderScratch(totalTasks, 0);
            renderingParticles = false;
        }
    }

    private static void dispatchParallelPack(int totalTasks, float dx, float dy, @Nullable ViewportAPI viewport) {
        ensureRenderChunkCapacity(totalTasks);
        boolean useCull = viewport != null;
        float viewMinX = viewport != null ? viewport.getLLX() : 0.0f;
        float viewMinY = viewport != null ? viewport.getLLY() : 0.0f;
        float viewMaxX = viewport != null ? viewMinX + viewport.getVisibleWidth() : 0.0f;
        float viewMaxY = viewport != null ? viewMinY + viewport.getVisibleHeight() : 0.0f;
        float margin = DynamicParticleGroupRenderHelper.CULL_MARGIN;

        final @Nullable ParticleRingBuffer[] rings = renderTaskRings;
        final int[] starts = renderTaskStarts;
        final int[] ends = renderTaskEnds;
        final @Nullable Kind[] kinds = renderTaskKinds;
        final @Nullable BlendMode[] fixedBlends = renderTaskFixedBlends;
        final @Nullable ParticleChunkBuffer[] chunks = renderChunks;
        final OrderedSlotBatch<ParticleChunkBuffer> slotBatch = RENDER_SLOT_BATCH;
        final boolean preEncode = ParticleBatchGl.maxQuadsPerBatch() >= ParticleBatchHelper.MAX_PARTICLES;
        final @Nullable RenderPipeline pipeline = preEncode ? Standard2DPipelines.texturedWorldTriangles() : null;
        slotBatch.reset(ParticleChunkBuffer::releaseAll);
        slotBatch.reserve(totalTasks);

        SharedFrameWorkers.get().executeRanges("render.particle.pack", totalTasks, 1, (lo, hi) -> {
            for (int t = lo; t < hi; t++) {
                ParticleChunkBuffer chunk = chunks[t];
                ParticleRingBuffer taskRing = rings[t];
                Kind expectedKind = kinds[t];
                if (chunk == null || taskRing == null || expectedKind == null) {
                    slotBatch.completeEmpty(t);
                    continue;
                }
                chunk.reset(expectedKind);
                try {
                    packRingRange(taskRing, starts[t], ends[t], expectedKind,
                            dx, dy, useCull, viewMinX, viewMinY, viewMaxX, viewMaxY, margin, chunk);
                    if (chunk.isAborted()) {
                        slotBatch.fail(t, new IllegalStateException("非已知纯粒子，回退主线程串行渲染"));
                    } else if (chunk.segmentCount() == 0) {
                        slotBatch.completeEmpty(t);
                    } else {
                        if (pipeline != null) {
                            chunk.encodeAllInWorker(pipeline, fixedBlends[t]);
                        }
                        slotBatch.completeReady(t, chunk);
                    }
                } catch (Throwable unexpected) {
                    chunk.abortAndRelease();
                    slotBatch.fail(t, unexpected);
                    logUnexpectedPackError(unexpected);
                }
            }
        });
        slotBatch.cancelPending();
    }

    static void packRingRange(ParticleRingBuffer ring,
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
                              ParticleChunkBuffer sink) {
        int len = logicalEnd - logicalStart;
        if (len <= 0) {
            return;
        }
        @Nullable BaseParticle[] arr = ring.rawElements();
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

    private static boolean packLinearSlice(@Nullable BaseParticle[] arr,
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
                                           ParticleChunkBuffer sink) {
        if (useCull) {
            for (int i = start; i < end; i++) {
                BaseParticle particle = arr[i];
                if (particle == null || !ParticleRingBuffer.isParticleVisible(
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
                BaseParticle particle = arr[i];
                if (particle == null) {
                    continue;
                }
                if (!packKnownParticle(particle, expectedKind, sink)) {
                    sink.abortAndRelease();
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean packKnownParticle(BaseParticle particle, Kind expectedKind, ParticleChunkBuffer sink) {
        // 调用方（renderParallel / renderSingleGroupParallelConsumingReadLock）已在环读锁下通过
        // isAllKnownPureParticlesUnlocked() 保证当前区间内每个元素均为已知纯粒子，此处无需逐粒子重复类身份校验。
        if (!(particle instanceof ParticlePackable packable)) {
            return false;
        }
        if (packable.ssoptimizer$particleKind() != expectedKind) {
            return false;
        }
        packable.ssoptimizer$packInto(sink);
        return true;
    }

    private static void submitGroupChunks(ParticleRingBuffer ring,
                                          Kind kind,
                                          BaseParticle first,
                                          @Nullable ParticleChunkBuffer[] chunks,
                                          int startSlot,
                                          int slotCount,
                                          float dx,
                                          float dy,
                                          @Nullable ViewportAPI viewport) {
        boolean anySegments = false;
        for (int i = 0; i < slotCount; i++) {
            final int slotIdx = startSlot + i;
            final SlotState state = RENDER_SLOT_BATCH.state(slotIdx);
            if (state == SlotState.FAILED || state == SlotState.CANCELLED || state == SlotState.PENDING) {
                releaseChunkRange(chunks, startSlot, slotCount);
                DynamicParticleGroupRenderHelper.renderRingSerial(ring, dx, dy, viewport);
                return;
            }
            if (state == SlotState.READY) {
                anySegments = true;
            }
        }
        if (!anySegments) {
            return;
        }

        boolean fallbackSerial = false;
        boolean needsPerSegmentBlend = (kind == Kind.GENERIC || kind == Kind.NEBULA);
        BridgeSupport.recordPushMatrix();
        BridgeSupport.recordTranslatef(dx, dy, 0.0f);
        first.preBatch();
        try {
            if (!ParticleBatchGl.canSubmitOnRecordingThread(needsPerSegmentBlend)
                    || ParticleBatchGl.maxQuadsPerBatch() < ParticleBatchHelper.MAX_PARTICLES) {
                releaseChunkRange(chunks, startSlot, slotCount);
                fallbackSerial = true;
            } else {
                submitLastSrc = -1;
                submitLastDst = -1;
                if (areReadyChunksPreEncoded(chunks, startSlot, slotCount)) {
                    submitPreEncodedSegments(chunks, startSlot, slotCount, needsPerSegmentBlend, kind == Kind.SMOOTH);
                } else {
                    SegmentConsumer consumer = needsPerSegmentBlend
                            ? ParticleParallelCoordinator::submitSegmentWithBlend
                            : ParticleParallelCoordinator::submitSegmentFixedBlend;
                    drainMergedSegments(chunks, startSlot, slotCount, needsPerSegmentBlend, consumer);
                }
            }
        } finally {
            first.postBatch();
            BridgeSupport.recordTranslatef(-dx, -dy, 0.0f);
            BridgeSupport.recordPopMatrix();
        }
        if (fallbackSerial) {
            DynamicParticleGroupRenderHelper.renderRingSerial(ring, dx, dy, viewport);
        }
    }

    private static boolean areReadyChunksPreEncoded(final @Nullable ParticleChunkBuffer[] chunks,
                                                    final int startSlot,
                                                    final int slotCount) {
        for (int c = 0; c < slotCount; c++) {
            final ParticleChunkBuffer chunk = chunks[startSlot + c];
            if (chunk != null && chunk.segmentCount() > 0 && !chunk.isEncoded()) {
                return false;
            }
        }
        return true;
    }

    private static void submitPreEncodedSegments(final @Nullable ParticleChunkBuffer[] chunks,
                                                 final int startSlot,
                                                 final int slotCount,
                                                 final boolean needsPerSegmentBlend,
                                                 final boolean smooth) {
        boolean submittedAny = false;
        int trailingRgba = 0;
        int lastSrc = -1;
        int lastDst = -1;
        try {
            for (int c = 0; c < slotCount; c++) {
                final ParticleChunkBuffer chunk = chunks[startSlot + c];
                if (chunk == null) {
                    continue;
                }
                final int segCount = chunk.segmentCount();
                for (int s = 0; s < segCount; s++) {
                    final CommandSegment seg = chunk.takeEncodedSegment(s);
                    if (seg == null) {
                        continue;
                    }
                    // 每个预编码段自身已绑定 BlendMode，无需在段间切回兼容域；仅在组尾统一同步末状态。
                    Standard2DPipelines.submitSegment(seg);
                    if (needsPerSegmentBlend) {
                        lastSrc = chunk.blendSrc(s);
                        lastDst = chunk.blendDst(s);
                    }
                    trailingRgba = chunk.lastColor(s);
                    submittedAny = true;
                }
            }
            if (submittedAny) {
                if (needsPerSegmentBlend && (lastSrc != submitLastSrc || lastDst != submitLastDst)) {
                    BridgeSupport.recordLegacyBlendFunc(lastSrc, lastDst);
                    submitLastSrc = lastSrc;
                    submitLastDst = lastDst;
                }
                ParticleBatchGl.submitTrailingState(trailingRgba, smooth);
            }
        } finally {
            releaseChunkRange(chunks, startSlot, slotCount);
        }
    }

    private static void submitSegmentWithBlend(int src, int dst, ParticleParameters params) {
        boolean submitted = false;
        try {
            if (src != submitLastSrc || dst != submitLastDst) {
                BridgeSupport.recordLegacyBlendFunc(src, dst);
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
    static void drainMergedSegments(@Nullable ParticleChunkBuffer[] chunks,
                                    int startSlot,
                                    int slotCount,
                                    boolean needsPerSegmentBlend,
                                    SegmentConsumer consumer) {
        ParticleParameters merged = null;
        int mergedSrc = -1;
        int mergedDst = -1;
        try {
            for (int c = 0; c < slotCount; c++) {
                ParticleChunkBuffer chunk = chunks[startSlot + c];
                if (chunk == null) {
                    continue;
                }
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

    private static void renderGroupWithViewport(@Nullable DynamicParticleGroup group,
                                                float dx,
                                                float dy,
                                                @Nullable ViewportAPI viewport) {
        if (group == null) {
            return;
        }
        if (group.getClass() == DynamicParticleGroup.class) {
            ParticleRingBuffer ring = ((ParticleGroupAccess) group).ssoptimizer$getRingForParallel();
            if (ring != null) {
                if (DynamicParticleGroupRenderHelper.tryRenderRingSerial(ring, dx, dy, viewport)) {
                    return;
                }
            } else if (!((ParticleGroupAccess) group).ssoptimizer$isExternalListExposed() && group.isEmpty()) {
                return;
            }
        }
        group.render(dx, dy);
    }

    private static boolean containsRingIdentity(@Nullable ParticleRingBuffer[] rings, int count, ParticleRingBuffer target) {
        for (int i = 0; i < count; i++) {
            if (rings[i] == target) {
                return true;
            }
        }
        return false;
    }

    static @Nullable Kind resolveKnownKind(@Nullable BaseParticle particle) {
        if (!(particle instanceof ParticlePackable packable)
                || !ParticleRingBuffer.isKnownPureParticle(particle)) {
            return null;
        }
        return packable.ssoptimizer$particleKind();
    }

    private static void releaseChunkRange(@Nullable ParticleChunkBuffer[] chunks, int startSlot, int slotCount) {
        for (int i = 0; i < slotCount; i++) {
            ParticleChunkBuffer chunk = chunks[startSlot + i];
            if (chunk != null) {
                chunk.releaseAll();
            }
        }
    }

    private static void cleanupRenderScratch(int totalTasks, int groupCount) {
        RENDER_SLOT_BATCH.reset(ParticleChunkBuffer::releaseAll);
        for (int i = 0; i < totalTasks; i++) {
            if (i < renderChunks.length && renderChunks[i] != null) {
                renderChunks[i].releaseAll();
            }
            renderTaskRings[i] = null;
            renderTaskKinds[i] = null;
            renderTaskFixedBlends[i] = null;
        }
        if (groupCount > 0) {
            Arrays.fill(groupRings, 0, groupCount, null);
            Arrays.fill(groupKinds, 0, groupCount, null);
            Arrays.fill(groupFirstParticles, 0, groupCount, null);
        }
    }

    private static int appendLockedAdvanceRing(ParticleRingBuffer ring, int count) {
        if (count == lockedAdvanceRings.length) {
            lockedAdvanceRings = Arrays.copyOf(lockedAdvanceRings, lockedAdvanceRings.length << 1);
        }
        lockedAdvanceRings[count] = ring;
        return count + 1;
    }

    private static void releaseLockedAdvanceRings(int count) {
        for (int i = count - 1; i >= 0; i--) {
            ParticleRingBuffer ring = lockedAdvanceRings[i];
            lockedAdvanceRings[i] = null;
            if (ring != null) {
                ring.endParallelRead();
            }
        }
    }

    private static int appendLockedRenderRing(ParticleRingBuffer ring, int count) {
        if (count == lockedRenderRings.length) {
            lockedRenderRings = Arrays.copyOf(lockedRenderRings, lockedRenderRings.length << 1);
        }
        lockedRenderRings[count] = ring;
        return count + 1;
    }

    private static void releaseLockedRenderRings(int count) {
        for (int i = count - 1; i >= 0; i--) {
            ParticleRingBuffer ring = lockedRenderRings[i];
            lockedRenderRings[i] = null;
            if (ring != null) {
                ring.endParallelRead();
            }
        }
    }

    private static int appendAdvanceRing(ParticleRingBuffer ring, DynamicParticleGroup group, int count) {
        if (count == advanceRings.length) {
            int next = advanceRings.length << 1;
            advanceRings = Arrays.copyOf(advanceRings, next);
            advanceGroups = Arrays.copyOf(advanceGroups, next);
        }
        advanceRings[count] = ring;
        advanceGroups[count] = group;
        return count + 1;
    }

    private static int appendAdvanceTask(ParticleRingBuffer ring, DynamicParticleGroup group, int start, int end, boolean whole, int count) {
        if (count == advTaskRings.length) {
            int next = advTaskRings.length << 1;
            advTaskRings = Arrays.copyOf(advTaskRings, next);
            advTaskGroups = Arrays.copyOf(advTaskGroups, next);
            advTaskStarts = Arrays.copyOf(advTaskStarts, next);
            advTaskEnds = Arrays.copyOf(advTaskEnds, next);
            advTaskWhole = Arrays.copyOf(advTaskWhole, next);
            advTaskRetired = Arrays.copyOf(advTaskRetired, next);
        }
        advTaskRings[count] = ring;
        advTaskGroups[count] = group;
        advTaskStarts[count] = start;
        advTaskEnds[count] = end;
        advTaskWhole[count] = whole;
        advTaskRetired[count] = false;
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
        groupFirstParticles = Arrays.copyOf(groupFirstParticles, next);
        groupTaskStarts = Arrays.copyOf(groupTaskStarts, next);
        groupTaskCounts = Arrays.copyOf(groupTaskCounts, next);
    }

    private static int appendRenderTask(ParticleRingBuffer ring, int start, int end,
                                        Kind kind, @Nullable BlendMode fixedBlend, int count) {
        if (count == renderTaskRings.length) {
            int next = renderTaskRings.length << 1;
            renderTaskRings = Arrays.copyOf(renderTaskRings, next);
            renderTaskStarts = Arrays.copyOf(renderTaskStarts, next);
            renderTaskEnds = Arrays.copyOf(renderTaskEnds, next);
            renderTaskKinds = Arrays.copyOf(renderTaskKinds, next);
            renderTaskFixedBlends = Arrays.copyOf(renderTaskFixedBlends, next);
        }
        renderTaskRings[count] = ring;
        renderTaskStarts[count] = start;
        renderTaskEnds[count] = end;
        renderTaskKinds[count] = kind;
        renderTaskFixedBlends[count] = fixedBlend;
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
