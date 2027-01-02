package github.kasuminova.ssoptimizer.common.render.particle;

import com.fs.graphics.particle.BaseParticle;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.ssoptimizer.common.render.list.RetainedListManager;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.Iterator;
import java.util.LinkedList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * {@code DynamicParticleGroup} 的渲染与就地推进辅助，通过 {@link BridgeSupport} 录制矩阵状态。
 */
public final class DynamicParticleGroupRenderHelper {

    private static final Logger LOGGER = Logger.getLogger(DynamicParticleGroupRenderHelper.class);

    private static final long       NULL_LOG_INTERVAL_NANOS = 5_000_000_000L;
    private static final AtomicLong LAST_NULL_LOG_NANOS     = new AtomicLong(System.nanoTime() - NULL_LOG_INTERVAL_NANOS);

    static final float CULL_MARGIN = 1024.0f;

    private DynamicParticleGroupRenderHelper() {
    }

    public static void renderRing(ParticleRingBuffer ring, float dx, float dy) {
        tryRenderRing(ring, dx, dy);
    }

    public static boolean tryRenderRing(ParticleRingBuffer ring, float dx, float dy) {
        ViewportAPI viewport = resolveCombatCullViewport(dx, dy);
        BaseParticle[] customSnapshot = null;
        ring.beginParallelRead();
        boolean readLocked = true;
        try {
            if (ring.isRetiredUnlocked()) {
                return false;
            }
            int size = ring.sizeUnlocked();
            if (size == 0) {
                return true;
            }
            if (ring.isAllKnownPureParticlesUnlocked()) {
                if (size >= ParticleParallelCoordinator.MIN_PARALLEL_SINGLE_GROUP_RENDER
                        && ParticleParallelCoordinator.canParallelPackRender()) {
                    BaseParticle first = ring.getUnlocked(0);
                    ParticleParameters.Kind kind = ParticleParallelCoordinator.resolveKnownKind(first);
                    if (kind != null) {
                        readLocked = false;
                        ParticleParallelCoordinator.renderSingleGroupParallelConsumingReadLock(
                                ring, size, first, kind, dx, dy, viewport);
                        return true;
                    }
                }
                renderRingArray(ring.rawElements(), ring.rawHead(), size, dx, dy, viewport);
                return true;
            }
            // 自定义粒子可能在其 render 中重入写回粒子组，先复制快照并释放读锁再渲染。
            customSnapshot = ring.snapshotUnlocked();
        } finally {
            if (readLocked) {
                ring.endParallelRead();
            }
        }
        ParticleBatchHelper.pushForceLegacyBatch();
        try {
            renderRingArray(customSnapshot, 0, customSnapshot.length, dx, dy, viewport);
        } finally {
            ParticleBatchHelper.popForceLegacyBatch();
        }
        return true;
    }

    static void renderRingSerial(ParticleRingBuffer ring, float dx, float dy, @Nullable ViewportAPI viewport) {
        tryRenderRingSerial(ring, dx, dy, viewport);
    }

    static boolean tryRenderRingSerial(ParticleRingBuffer ring, float dx, float dy, @Nullable ViewportAPI viewport) {
        BaseParticle[] customSnapshot = null;
        ring.beginParallelRead();
        try {
            if (ring.isRetiredUnlocked()) {
                return false;
            }
            int size = ring.sizeUnlocked();
            if (size == 0) {
                return true;
            }
            if (ring.isAllKnownPureParticlesUnlocked()) {
                renderRingArray(ring.rawElements(), ring.rawHead(), size, dx, dy, viewport);
                return true;
            }
            // 自定义粒子可能在其 render 中重入写回粒子组，先复制快照并释放读锁再渲染。
            customSnapshot = ring.snapshotUnlocked();
        } finally {
            ring.endParallelRead();
        }
        ParticleBatchHelper.pushForceLegacyBatch();
        try {
            renderRingArray(customSnapshot, 0, customSnapshot.length, dx, dy, viewport);
        } finally {
            ParticleBatchHelper.popForceLegacyBatch();
        }
        return true;
    }

    private static void renderRingArray(
            @Nullable BaseParticle[] arr, int head, int size, float dx, float dy, @Nullable ViewportAPI viewport
    ) {
        int firstEnd = Math.min(arr.length, head + size);
        int secondEnd = size - (firstEnd - head);

        if (viewport == null) {
            BaseParticle first = arr[head];
            if (first == null) {
                return;
            }
            BridgeSupport.recordPushMatrix();
            try {
                BridgeSupport.recordTranslatef(dx, dy, 0.0f);
                first.preBatch();
                try {
                    for (int i = head; i < firstEnd; i++) {
                        BaseParticle particle = arr[i];
                        if (particle != null) {
                            particle.render();
                        }
                    }
                    for (int i = 0; i < secondEnd; i++) {
                        BaseParticle particle = arr[i];
                        if (particle != null) {
                            particle.render();
                        }
                    }
                } finally {
                    first.postBatch();
                }
            } finally {
                BridgeSupport.recordTranslatef(-dx, -dy, 0.0f);
                BridgeSupport.recordPopMatrix();
            }
            return;
        }

        float viewMinX = viewport.getLLX();
        float viewMinY = viewport.getLLY();
        float viewMaxX = viewMinX + viewport.getVisibleWidth();
        float viewMaxY = viewMinY + viewport.getVisibleHeight();
        float margin = CULL_MARGIN;

        BaseParticle batchAnchor = null;
        boolean matrixPushed = false;
        try {
            for (int i = head; i < firstEnd; i++) {
                BaseParticle particle = arr[i];
                if (particle == null || !ParticleRingBuffer.isParticleVisible(
                        particle.getX(), particle.getY(), dx, dy,
                        viewMinX, viewMinY, viewMaxX, viewMaxY, margin)) {
                    continue;
                }
                if (batchAnchor == null) {
                    BaseParticle anchor = arr[head];
                    if (anchor == null) {
                        anchor = particle;
                    }
                    BridgeSupport.recordPushMatrix();
                    matrixPushed = true;
                    BridgeSupport.recordTranslatef(dx, dy, 0.0f);
                    anchor.preBatch();
                    batchAnchor = anchor;
                }
                particle.render();
            }
            for (int i = 0; i < secondEnd; i++) {
                BaseParticle particle = arr[i];
                if (particle == null || !ParticleRingBuffer.isParticleVisible(
                        particle.getX(), particle.getY(), dx, dy,
                        viewMinX, viewMinY, viewMaxX, viewMaxY, margin)) {
                    continue;
                }
                if (batchAnchor == null) {
                    BaseParticle anchor = arr[head];
                    if (anchor == null) {
                        anchor = particle;
                    }
                    BridgeSupport.recordPushMatrix();
                    matrixPushed = true;
                    BridgeSupport.recordTranslatef(dx, dy, 0.0f);
                    anchor.preBatch();
                    batchAnchor = anchor;
                }
                particle.render();
            }
        } finally {
            try {
                if (batchAnchor != null) {
                    batchAnchor.postBatch();
                }
            } finally {
                if (matrixPushed) {
                    BridgeSupport.recordTranslatef(-dx, -dy, 0.0f);
                    BridgeSupport.recordPopMatrix();
                }
            }
        }
    }

    public static void renderList(@Nullable LinkedList<BaseParticle> particles, float dx, float dy) {
        if (particles == null || particles.isEmpty()) {
            return;
        }
        BaseParticle first = null;
        boolean allKnownPure = true;
        for (BaseParticle particle : particles) {
            if (particle != null) {
                if (first == null) {
                    first = particle;
                }
                if (!ParticleRingBuffer.isKnownPureParticle(particle)) {
                    allKnownPure = false;
                    break;
                }
            }
        }
        if (first == null) {
            logNullParticleIgnored("renderList", particles.size());
            return;
        }
        int nullCount = 0;
        if (!allKnownPure) {
            ParticleBatchHelper.pushForceLegacyBatch();
        }
        try {
            BridgeSupport.recordPushMatrix();
            try {
                BridgeSupport.recordTranslatef(dx, dy, 0.0f);
                first.preBatch();
                try {
                    for (BaseParticle particle : particles) {
                        if (particle == null) {
                            nullCount++;
                            continue;
                        }
                        particle.render();
                    }
                } finally {
                    first.postBatch();
                }
            } finally {
                BridgeSupport.recordTranslatef(-dx, -dy, 0.0f);
                BridgeSupport.recordPopMatrix();
            }
        } finally {
            if (!allKnownPure) {
                ParticleBatchHelper.popForceLegacyBatch();
            }
        }
        if (nullCount > 0) {
            logNullParticleIgnored("renderList", nullCount);
        }
    }

    public static void advanceListInPlace(@Nullable LinkedList<BaseParticle> particles, float amount) {
        if (particles == null || particles.isEmpty()) {
            return;
        }
        int nullCount = 0;
        Iterator<BaseParticle> iterator = particles.iterator();
        while (iterator.hasNext()) {
            BaseParticle particle = iterator.next();
            if (particle == null) {
                iterator.remove();
                nullCount++;
                continue;
            }
            particle.advance(amount);
            if (particle.isExpired()) {
                iterator.remove();
            }
        }
        if (nullCount > 0) {
            logNullParticleIgnored("advanceListInPlace", nullCount);
        }
    }

    public static void logNullParticleIgnored(String source, int count) {
        long now = System.nanoTime();
        long last = LAST_NULL_LOG_NANOS.get();
        if (now - last >= NULL_LOG_INTERVAL_NANOS
                && LAST_NULL_LOG_NANOS.compareAndSet(last, now)) {
            LOGGER.warn("[SSOptimizer] " + source + " 收到 " + count + " 个 null 粒子引用，已跳过");
        }
    }

    static @Nullable ViewportAPI resolveCombatCullViewport(float dx, float dy) {
        if (dx != 0.0f || dy != 0.0f || RetainedListManager.isRecordingList()) {
            return null;
        }
        if (Global.getCurrentState() != GameState.COMBAT) {
            return null;
        }
        CombatEngineAPI engine = Global.getCombatEngine();
        ViewportAPI viewport = engine != null ? engine.getViewport() : null;
        if (viewport == null
                || viewport.isEverythingNearViewport()
                || viewport.getVisibleWidth() <= 0.0f
                || viewport.getVisibleHeight() <= 0.0f) {
            return null;
        }
        return viewport;
    }

}
