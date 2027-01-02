package github.kasuminova.ssoptimizer.common.render.contrail;

import com.fs.starfarer.combat.entities.ContrailEngine;
import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailGroupAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailSegmentAccessor;
import github.kasuminova.stride.JobScheduler;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.RandomAccess;

public final class ContrailAdvanceHelper {

    private static final int PARALLEL_THRESHOLD = 64;
    private static final int MIN_PARALLEL_CHUNK = 16;

    private static final ThreadLocal<ArrayList<Object>> SCRATCH_REMOVALS = ThreadLocal.withInitial(() -> new ArrayList<>(32));

    private static final ThreadLocal<@Nullable ContrailGroupAccessor[]> SCRATCH_SNAPSHOT = ThreadLocal
            .withInitial(() -> new ContrailGroupAccessor[128]);

    private ContrailAdvanceHelper() {
    }

    public static void advance(Map<?, ?> groups, float amount) {
        int size = groups.size();
        if (size == 0) {
            return;
        }
        if (size >= PARALLEL_THRESHOLD
                && SsoConfig.getBoolean(SsoConfigSchema.RENDER_COMBAT_CONTRAIL_PARALLEL)
                && !SharedFrameWorkers.isWorkerThread()) {
            final JobScheduler scheduler = SharedFrameWorkers.get();
            if (scheduler.parallelism() > 1) {
                advanceParallel(groups, amount, scheduler);
                return;
            }
        }
        advanceSerial(groups, amount);
    }

    static void advanceSerial(Map<?, ?> groups, float amount) {
        ArrayList<Object> removals = SCRATCH_REMOVALS.get();
        removals.clear();
        try {
            for (Object groupObject : groups.values()) {
                ContrailGroupAccessor group = (ContrailGroupAccessor) groupObject;
                advanceGroup(group, amount, removals);
            }
            for (int i = 0, n = removals.size(); i < n; i++) {
                groups.remove(removals.get(i));
            }
        } finally {
            removals.clear();
        }
    }

    static void advanceParallel(final Map<?, ?> groups, final float amount, final JobScheduler scheduler) {
        final int size = groups.size();
        @Nullable ContrailGroupAccessor[] snapshot = SCRATCH_SNAPSHOT.get();
        if (snapshot.length < size) {
            final int newCap = Math.max(size, snapshot.length << 1);
            snapshot = new ContrailGroupAccessor[newCap];
            SCRATCH_SNAPSHOT.set(snapshot);
        }

        int count = 0;
        for (final Object groupObject : groups.values()) {
            snapshot[count++] = (ContrailGroupAccessor) groupObject;
        }
        if (count == 0) {
            return;
        }

        if (count <= MIN_PARALLEL_CHUNK) {
            final ArrayList<Object> removals = SCRATCH_REMOVALS.get();
            removals.clear();
            try {
                for (int i = 0; i < count; i++) {
                    final ContrailGroupAccessor group = snapshot[i];
                    if (group != null) {
                        advanceGroup(group, amount, removals);
                    }
                }
                for (int i = 0, n = removals.size(); i < n; i++) {
                    groups.remove(removals.get(i));
                }
            } finally {
                removals.clear();
                Arrays.fill(snapshot, 0, count, null);
            }
            return;
        }

        final ArrayList<Object> collectedRemovals = new ArrayList<>(8);
        final @Nullable ContrailGroupAccessor[] groupsRef = snapshot;
        try {
            scheduler.executeRanges("render.contrail.advance", count, MIN_PARALLEL_CHUNK, (start, end) -> {
                final ArrayList<Object> localRemovals = SCRATCH_REMOVALS.get();
                localRemovals.clear();
                try {
                    for (int i = start; i < end; i++) {
                        final ContrailGroupAccessor group = groupsRef[i];
                        if (group != null) {
                            advanceGroup(group, amount, localRemovals);
                        }
                    }
                    if (!localRemovals.isEmpty()) {
                        synchronized (collectedRemovals) {
                            collectedRemovals.addAll(localRemovals);
                        }
                    }
                } finally {
                    localRemovals.clear();
                }
            });

            for (int i = 0, n = collectedRemovals.size(); i < n; i++) {
                groups.remove(collectedRemovals.get(i));
            }
        } finally {
            Arrays.fill(snapshot, 0, count, null);
        }
    }

    static void advanceGroup(ContrailGroupAccessor group, float amount, List<Object> removals) {
        List<Object> segments = group.ssoptimizer$getSegments();
        boolean ended = group.ssoptimizer$getEnded();
        ContrailEngine.ContrailWidthMode widthMode = group.ssoptimizer$getWidthMode();
        float widthMultiplier = group.ssoptimizer$getWidthMultiplier();
        ContrailGroupBoundsBridge bounds = (group instanceof ContrailGroupBoundsBridge b) ? b : null;

        int segCount = segments.size();
        if (segments instanceof ContrailSegmentStore store) {
            @Nullable Object[] elements = store.rawElements();
            for (int i = 0; i < segCount; i++) {
                ContrailSegmentAccessor seg = (ContrailSegmentAccessor) elements[i];
                if (seg != null) {
                    advanceSegment(seg, amount, ended, widthMode, widthMultiplier);
                }
            }
        } else if (segments instanceof RandomAccess) {
            for (int i = 0; i < segCount; i++) {
                advanceSegment((ContrailSegmentAccessor) segments.get(i), amount, ended, widthMode, widthMultiplier);
            }
        } else {
            for (final Object segment : segments) {
                advanceSegment((ContrailSegmentAccessor) segment, amount, ended, widthMode, widthMultiplier);
            }
        }

        if (segCount >= 2) {
            if (segments instanceof RandomAccess) {
                removeExpiredSegmentsBatch(group, segments, segCount);
            } else {
                while (segments.size() >= 2 && group.ssoptimizer$removeExpiredSegment()) {
                }
            }
        } else if (ended) {
            removals.add(group.ssoptimizer$getKey());
        }

        if (bounds != null) {
            updateGroupBounds(group, segments, bounds);
        }
    }

    private static void updateGroupBounds(ContrailGroupAccessor group, List<Object> segments, ContrailGroupBoundsBridge bounds) {
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        float maxHalfWidth = 0.0f;
        boolean hasPoint = false;

        int remaining = segments.size();
        if (segments instanceof ContrailSegmentStore store) {
            @Nullable Object[] elements = store.rawElements();
            for (int i = 0; i < remaining; i++) {
                ContrailSegmentAccessor seg = (ContrailSegmentAccessor) elements[i];
                if (seg == null) {
                    continue;
                }
                Vector2f pos = seg.ssoptimizer$getPosition();
                if (pos == null) {
                    continue;
                }
                float px = pos.x;
                float py = pos.y;
                float hw = Math.abs(seg.ssoptimizer$getWidth()) * 0.5f;
                if (Float.isNaN(px) || Float.isNaN(py) || Float.isNaN(hw)) {
                    bounds.ssoptimizer$invalidateBounds();
                    return;
                }
                if (px < minX) {
                    minX = px;
                }
                if (px > maxX) {
                    maxX = px;
                }
                if (py < minY) {
                    minY = py;
                }
                if (py > maxY) {
                    maxY = py;
                }
                if (hw > maxHalfWidth) {
                    maxHalfWidth = hw;
                }
                hasPoint = true;
            }
        } else {
            for (final Object segment : segments) {
                ContrailSegmentAccessor seg = (ContrailSegmentAccessor) segment;
                Vector2f pos = seg.ssoptimizer$getPosition();
                if (pos == null) {
                    continue;
                }
                float px = pos.x;
                float py = pos.y;
                float hw = Math.abs(seg.ssoptimizer$getWidth()) * 0.5f;
                if (Float.isNaN(px) || Float.isNaN(py) || Float.isNaN(hw)) {
                    bounds.ssoptimizer$invalidateBounds();
                    return;
                }
                if (px < minX) {
                    minX = px;
                }
                if (px > maxX) {
                    maxX = px;
                }
                if (py < minY) {
                    minY = py;
                }
                if (py > maxY) {
                    maxY = py;
                }
                if (hw > maxHalfWidth) {
                    maxHalfWidth = hw;
                }
                hasPoint = true;
            }
        }

        Vector2f tail = group.ssoptimizer$getTail();
        if (tail != null) {
            float tx = tail.x;
            float ty = tail.y;
            if (Float.isNaN(tx) || Float.isNaN(ty)) {
                bounds.ssoptimizer$invalidateBounds();
                return;
            }
            if (tx < minX) {
                minX = tx;
            }
            if (tx > maxX) {
                maxX = tx;
            }
            if (ty < minY) {
                minY = ty;
            }
            if (ty > maxY) {
                maxY = ty;
            }
            hasPoint = true;
        }
        if (hasPoint) {
            bounds.ssoptimizer$setBounds(minX, minY, maxX, maxY, maxHalfWidth);
        } else {
            bounds.ssoptimizer$invalidateBounds();
        }
    }

    static int removeExpiredSegmentsBatch(ContrailGroupAccessor group, List<Object> segments, int size) {
        int removeCount = 0;
        float totalLength = group.ssoptimizer$getTotalLength();
        if (segments instanceof ContrailSegmentStore store) {
            @Nullable Object[] elements = store.rawElements();
            while (size - removeCount >= 2) {
                ContrailSegmentAccessor s0 = (ContrailSegmentAccessor) elements[removeCount];
                ContrailSegmentAccessor s1 = (ContrailSegmentAccessor) elements[removeCount + 1];
                if (s0 == null || s1 == null) {
                    break;
                }
                if (s0.ssoptimizer$getAge() >= s0.ssoptimizer$getMaxAge()
                        && s1.ssoptimizer$getAge() >= s1.ssoptimizer$getMaxAge()) {
                    totalLength -= s1.ssoptimizer$getLength();
                    s1.ssoptimizer$setLength(0.0f);
                    removeCount++;
                } else {
                    s0.ssoptimizer$setAlphaMult(0.0f);
                    break;
                }
            }
            if (removeCount > 0) {
                group.ssoptimizer$setTotalLength(totalLength);
                store.removeHead(removeCount);
            }
            return removeCount;
        }
        while (size - removeCount >= 2) {
            ContrailSegmentAccessor s0 = (ContrailSegmentAccessor) segments.get(removeCount);
            ContrailSegmentAccessor s1 = (ContrailSegmentAccessor) segments.get(removeCount + 1);
            if (s0.ssoptimizer$getAge() >= s0.ssoptimizer$getMaxAge()
                    && s1.ssoptimizer$getAge() >= s1.ssoptimizer$getMaxAge()) {
                totalLength -= s1.ssoptimizer$getLength();
                s1.ssoptimizer$setLength(0.0f);
                removeCount++;
            } else {
                s0.ssoptimizer$setAlphaMult(0.0f);
                break;
            }
        }
        if (removeCount > 0) {
            group.ssoptimizer$setTotalLength(totalLength);
            segments.subList(0, removeCount).clear();
        }
        return removeCount;
    }

    static void advanceSegment(ContrailSegmentAccessor segment, float amount, boolean ended,
                               ContrailEngine.@Nullable ContrailWidthMode widthMode, float widthMultiplier) {
        float age = segment.ssoptimizer$getAge();
        age += amount;
        if (ended) {
            age += amount / 3.0f;
        }
        float maxAge = segment.ssoptimizer$getMaxAge();
        if (age > maxAge) {
            age = maxAge;
        }
        segment.ssoptimizer$setAge(age);

        // maxAge 为 0 时保留原除法产生的 NaN。
        float progress = (age == maxAge && maxAge != 0.0f) ? 1.0f : age / maxAge;
        segment.ssoptimizer$setProgress(progress);

        if (widthMode == ContrailEngine.ContrailWidthMode.WIDEN) {
            segment.ssoptimizer$setWidth(segment.ssoptimizer$getBaseWidth()
                    * (progress * widthMultiplier + 1.0f));
        } else if (widthMode == ContrailEngine.ContrailWidthMode.NARROW) {
            segment.ssoptimizer$setWidth(segment.ssoptimizer$getBaseWidth()
                    * (0.25f + (1.0f - progress) * 0.75f));
        }

        if (!ended) {
            // 必须先缩放速度，再用缩放后的速度推进位置。
            Vector2f vel = segment.ssoptimizer$getVel();
            vel.scale(1.0f - progress);
            Vector2f position = segment.ssoptimizer$getPosition();
            if (position != null) {
                position.x += vel.x * amount;
                position.y += vel.y * amount;
            }
        }
    }

}
