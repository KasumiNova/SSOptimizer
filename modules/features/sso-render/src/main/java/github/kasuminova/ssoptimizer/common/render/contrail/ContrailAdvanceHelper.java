package github.kasuminova.ssoptimizer.common.render.contrail;

import com.fs.starfarer.combat.entities.ContrailEngine;
import github.kasuminova.ssoptimizer.common.concurrent.FrameParallelExecutor;
import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailGroupAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailSegmentAccessor;
import org.apache.log4j.Logger;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.RandomAccess;

public final class ContrailAdvanceHelper {

    public static final String PARALLEL_PROPERTY = "ssoptimizer.render.combatcontrail.parallel";
    public static final String PARALLEL_THRESHOLD_PROPERTY = "ssoptimizer.render.combatcontrail.parallel.threshold";

    private static final Logger LOGGER = Logger.getLogger(ContrailAdvanceHelper.class);
    private static final int DEFAULT_PARALLEL_THRESHOLD = 64;
    private static final int MIN_PARALLEL_CHUNK = 16;

    private static final boolean PARALLEL_ENABLED =
            Boolean.parseBoolean(System.getProperty(PARALLEL_PROPERTY, "true"));
    private static final int PARALLEL_THRESHOLD =
            parsePositiveInt(PARALLEL_THRESHOLD_PROPERTY, DEFAULT_PARALLEL_THRESHOLD);

    private static final ThreadLocal<ArrayList<Object>> SCRATCH_REMOVALS =
            ThreadLocal.withInitial(() -> new ArrayList<>(32));
    private static final ThreadLocal<ContrailGroupAccessor[]> SCRATCH_SNAPSHOT =
            ThreadLocal.withInitial(() -> new ContrailGroupAccessor[128]);

    private ContrailAdvanceHelper() {
    }

    public static void advance(Map<?, ?> groups, float amount) {
        int size = groups.size();
        if (size == 0) {
            return;
        }
        if (PARALLEL_ENABLED && size >= PARALLEL_THRESHOLD && !SharedFrameWorkers.isWorkerThread()) {
            FrameParallelExecutor executor = SharedFrameWorkers.get();
            if (executor.threadCount() > 1) {
                advanceParallel(groups, amount, executor);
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

    static void advanceParallel(Map<?, ?> groups, float amount, FrameParallelExecutor executor) {
        int size = groups.size();
        ContrailGroupAccessor[] snapshot = SCRATCH_SNAPSHOT.get();
        if (snapshot.length < size) {
            int newCap = Math.max(size, snapshot.length << 1);
            snapshot = new ContrailGroupAccessor[newCap];
            SCRATCH_SNAPSHOT.set(snapshot);
        }

        int count = 0;
        for (Object groupObject : groups.values()) {
            snapshot[count++] = (ContrailGroupAccessor) groupObject;
        }
        if (count == 0) {
            return;
        }

        int maxChunks = Math.max(1, (count + MIN_PARALLEL_CHUNK - 1) / MIN_PARALLEL_CHUNK);
        int chunks = Math.min(executor.threadCount() + 1, maxChunks);
        if (chunks <= 1) {
            ArrayList<Object> removals = SCRATCH_REMOVALS.get();
            removals.clear();
            try {
                for (int i = 0; i < count; i++) {
                    advanceGroup(snapshot[i], amount, removals);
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

        final ContrailGroupAccessor[] groupsRef = snapshot;
        final int chunkSize = (count + chunks - 1) / chunks;
        @SuppressWarnings("unchecked")
        final ArrayList<Object>[] chunkRemovals = new ArrayList[chunks];
        for (int c = 0; c < chunks; c++) {
            chunkRemovals[c] = new ArrayList<>(8);
        }

        try {
            for (int c = 1; c < chunks; c++) {
                final int start = c * chunkSize;
                if (start >= count) {
                    break;
                }
                final int end = Math.min(count, start + chunkSize);
                final ArrayList<Object> localRemovals = chunkRemovals[c];
                executor.submit(() -> {
                    localRemovals.clear();
                    for (int i = start; i < end; i++) {
                        advanceGroup(groupsRef[i], amount, localRemovals);
                    }
                }, null);
            }

            final int firstEnd = Math.min(count, chunkSize);
            final ArrayList<Object> mainRemovals = chunkRemovals[0];
            for (int i = 0; i < firstEnd; i++) {
                advanceGroup(groupsRef[i], amount, mainRemovals);
            }

            executor.awaitAll();

            for (int c = 0; c < chunks; c++) {
                ArrayList<Object> local = chunkRemovals[c];
                for (int i = 0, n = local.size(); i < n; i++) {
                    groups.remove(local.get(i));
                }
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
        ContrailGroupBoundsBridge bounds =
                (group instanceof ContrailGroupBoundsBridge b) ? b : null;

        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        float maxHalfWidth = 0.0f;
        boolean hasPoint = false;
        boolean invalidCoord = false;

        int segCount = segments.size();
        if (segments instanceof RandomAccess) {
            for (int i = 0; i < segCount; i++) {
                ContrailSegmentAccessor seg = (ContrailSegmentAccessor) segments.get(i);
                advanceSegment(seg, amount, ended, widthMode, widthMultiplier);
                if (bounds != null && !invalidCoord) {
                    Vector2f pos = seg.ssoptimizer$getPosition();
                    if (pos != null) {
                        float px = pos.x;
                        float py = pos.y;
                        float hw = Math.abs(seg.ssoptimizer$getWidth()) * 0.5f;
                        if (!(px == px && py == py && hw == hw)) {
                            invalidCoord = true;
                        } else {
                            if (px < minX) minX = px;
                            if (px > maxX) maxX = px;
                            if (py < minY) minY = py;
                            if (py > maxY) maxY = py;
                            if (hw > maxHalfWidth) maxHalfWidth = hw;
                            hasPoint = true;
                        }
                    }
                }
            }
        } else {
            for (final Object segment : segments) {
                ContrailSegmentAccessor seg = (ContrailSegmentAccessor) segment;
                advanceSegment(seg, amount, ended, widthMode, widthMultiplier);
                if (bounds != null && !invalidCoord) {
                    Vector2f pos = seg.ssoptimizer$getPosition();
                    if (pos != null) {
                        float px = pos.x;
                        float py = pos.y;
                        float hw = Math.abs(seg.ssoptimizer$getWidth()) * 0.5f;
                        if (!(px == px && py == py && hw == hw)) {
                            invalidCoord = true;
                        } else {
                            if (px < minX) minX = px;
                            if (px > maxX) maxX = px;
                            if (py < minY) minY = py;
                            if (py > maxY) maxY = py;
                            if (hw > maxHalfWidth) maxHalfWidth = hw;
                            hasPoint = true;
                        }
                    }
                }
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
            Vector2f tail = group.ssoptimizer$getTail();
            if (!invalidCoord && tail != null) {
                float tx = tail.x;
                float ty = tail.y;
                if (!(tx == tx && ty == ty)) {
                    invalidCoord = true;
                } else {
                    if (tx < minX) minX = tx;
                    if (tx > maxX) maxX = tx;
                    if (ty < minY) minY = ty;
                    if (ty > maxY) maxY = ty;
                    hasPoint = true;
                }
            }
            if (!invalidCoord && hasPoint) {
                bounds.ssoptimizer$setBounds(minX, minY, maxX, maxY, maxHalfWidth);
            } else {
                bounds.ssoptimizer$invalidateBounds();
            }
        }
    }

    /**
     * 批量移除头部连续过期段，语义与原版循环调用 {@code ContrailGroup.removeExpiredSegment()} 逐比特等价。
     */
    static int removeExpiredSegmentsBatch(ContrailGroupAccessor group, List<Object> segments, int size) {
        int removeCount = 0;
        float totalLength = group.ssoptimizer$getTotalLength();
        while (size - removeCount >= 2) {
            ContrailSegmentAccessor s0 = (ContrailSegmentAccessor) segments.get(removeCount);
            ContrailSegmentAccessor s1 = (ContrailSegmentAccessor) segments.get(removeCount + 1);
            if (s0.ssoptimizer$getU() >= s0.ssoptimizer$getMaxAge()
                    && s1.ssoptimizer$getU() >= s1.ssoptimizer$getMaxAge()) {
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
            if (segments instanceof ContrailSegmentStore store) {
                store.removeHead(removeCount);
            } else {
                segments.subList(0, removeCount).clear();
            }
        }
        return removeCount;
    }

    static void advanceSegment(ContrailSegmentAccessor segment, float amount, boolean ended,
                               ContrailEngine.ContrailWidthMode widthMode, float widthMultiplier) {
        float texU = segment.ssoptimizer$getU();
        texU += amount;
        if (ended) {
            texU += amount / 3.0f;
        }
        float maxAge = segment.ssoptimizer$getMaxAge();
        if (texU > maxAge) {
            texU = maxAge;
        }
        segment.ssoptimizer$setTexU(texU);

        // maxAge 为 0 时保留原除法产生的 NaN。
        float progress = (texU == maxAge && maxAge != 0.0f) ? 1.0f : texU / maxAge;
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
            position.x += vel.x * amount;
            position.y += vel.y * amount;
        }
    }

    private static int parsePositiveInt(String property, int fallback) {
        String raw = System.getProperty(property);
        if (raw == null || raw.isEmpty()) {
            return fallback;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            if (parsed > 0) {
                return parsed;
            }
            LOGGER.warn("[SSOptimizer] " + property + " 取值 " + parsed + " 必须 > 0，按默认 " + fallback + " 处理");
        } catch (NumberFormatException e) {
            LOGGER.warn("[SSOptimizer] " + property + " 取值 \"" + raw + "\" 无法解析，按默认 " + fallback + " 处理", e);
        }
        return fallback;
    }
}
