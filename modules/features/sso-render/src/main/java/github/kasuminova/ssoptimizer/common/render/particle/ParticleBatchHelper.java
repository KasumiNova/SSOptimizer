package github.kasuminova.ssoptimizer.common.render.particle;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleParameters.Kind;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.awt.Color;
import java.util.concurrent.atomic.AtomicLong;

public final class ParticleBatchHelper {

    static final int MAX_PARTICLES = 16384;

    private static final Logger LOGGER = Logger.getLogger(ParticleBatchHelper.class);

    private static final long       REJECT_LOG_INTERVAL_NANOS = 5_000_000_000L;
    private static final AtomicLong LAST_REJECT_LOG_NANOS     = new AtomicLong(System.nanoTime() - REJECT_LOG_INTERVAL_NANOS);

    private static final ThreadLocal<BatchSet> FALLBACK_BATCHES = ThreadLocal.withInitial(BatchSet::new);

    private static volatile @Nullable PrimaryOwner primaryOwner;

    private ParticleBatchHelper() {
    }

    private static BatchSet currentBatches() {
        final Thread current = Thread.currentThread();
        final PrimaryOwner owner = primaryOwner;
        if (owner != null) {
            if (owner.thread == current) {
                return owner.batches;
            }
            return FALLBACK_BATCHES.get();
        }
        return bindPrimaryOrFallback(current);
    }

    private static BatchSet bindPrimaryOrFallback(final Thread current) {
        synchronized (ParticleBatchHelper.class) {
            PrimaryOwner owner = primaryOwner;
            if (owner == null) {
                owner = new PrimaryOwner(current, new BatchSet());
                primaryOwner = owner;
                return owner.batches;
            }
            if (owner.thread == current) {
                return owner.batches;
            }
        }
        return FALLBACK_BATCHES.get();
    }

    public static Color adjustBrightness(@Nullable Color color, float brightness) {
        int rgba = brightnessRgba(color, brightness);
        return new Color(Integer.rotateRight(rgba, 8), true);
    }

    public static int brightnessRgba(@Nullable Color color, float brightness) {
        if (color == null || !Float.isFinite(brightness) || brightness <= 0) {
            return 0;
        }
        return brightnessRgbaFromArgb(color.getRGB(), brightness);
    }

    public static int brightnessRgbaFromArgb(int argb, float brightness) {
        if (!Float.isFinite(brightness) || brightness <= 0) {
            return 0;
        }
        int r = scale((argb >>> 16) & 255, brightness);
        int g = scale((argb >>> 8) & 255, brightness);
        int b = scale(argb & 255, brightness);
        int a = scale((argb >>> 24) & 255, brightness);
        return ParticleParameters.rgba(r, g, b, a);
    }

    private static int scale(int component, float brightness) {
        return Math.max(0, Math.min(255, Math.round(component * brightness)));
    }

    public static void pushForceLegacyBatch() {
        currentBatches().forceLegacyDepth++;
    }

    public static void popForceLegacyBatch() {
        final BatchSet batches = currentBatches();
        if (batches.forceLegacyDepth > 0) {
            batches.forceLegacyDepth--;
        }
    }

    public static boolean beginSmoothBatch(boolean allowModern) {
        final BatchSet batches = currentBatches();
        return batches.smooth.beginWithLegacyQuads(allowModern && batches.forceLegacyDepth == 0);
    }

    public static boolean beginNegativeBatch(boolean allowModern) {
        final BatchSet batches = currentBatches();
        return batches.negative.beginWithLegacyQuads(allowModern && batches.forceLegacyDepth == 0);
    }

    public static boolean beginSmokeBatch(boolean allowModern) {
        final BatchSet batches = currentBatches();
        return batches.smoke.begin(allowModern && batches.forceLegacyDepth == 0);
    }

    public static boolean beginGenericTextureBatch(boolean allowModern) {
        final BatchSet batches = currentBatches();
        return batches.generic.begin(allowModern && batches.forceLegacyDepth == 0);
    }

    public static boolean beginNebulaBatch(boolean allowModern) {
        final BatchSet batches = currentBatches();
        return batches.nebula.begin(allowModern && batches.forceLegacyDepth == 0);
    }

    public static boolean isSmoothBatchActive() {
        return currentBatches().smooth.isActive();
    }

    public static boolean isNegativeBatchActive() {
        return currentBatches().negative.isActive();
    }

    public static boolean isSmokeBatchActive() {
        return currentBatches().smoke.isActive();
    }

    public static boolean isGenericTextureBatchActive() {
        return currentBatches().generic.isActive();
    }

    public static boolean isNebulaBatchActive() {
        return currentBatches().nebula.isActive();
    }

    public static boolean hasPendingSmoothBatch() {
        return currentBatches().smooth.hasPending();
    }

    public static boolean hasPendingNegativeBatch() {
        return currentBatches().negative.hasPending();
    }

    public static void addSmoothParticle(int r, int g, int b, int a, float x, float y,
                                         float offsetX, float offsetY, float size) {
        addSmoothParticle(ParticleParameters.rgba(r, g, b, a), x, y, offsetX, offsetY, size);
    }

    public static void addSmoothParticle(int color, float x, float y, float offsetX, float offsetY, float size) {
        currentBatches().smooth.writable(ParticleBatchGl.maxQuadsPerBatch()).axis(color, x + offsetX, y + offsetY, size);
    }

    public static void addNegativeParticle(int r, int g, int b, int a, float x, float y,
                                           float offsetX, float offsetY, float size) {
        addNegativeParticle(ParticleParameters.rgba(r, g, b, a), x, y, offsetX, offsetY, size);
    }

    public static void addNegativeParticle(int color, float x, float y, float offsetX, float offsetY, float size) {
        currentBatches().negative.writable(ParticleBatchGl.maxQuadsPerBatch()).axis(color, x + offsetX, y + offsetY, size);
    }

    public static void addSmokeParticle(int r, int g, int b, int a, float x, float y, float angle,
                                        float offsetX, float offsetY, float size) {
        addSmokeParticle(ParticleParameters.rgba(r, g, b, a), x, y, angle, offsetX, offsetY, size);
    }

    public static void addSmokeParticle(int color, float x, float y, float angle,
                                        float offsetX, float offsetY, float size) {
        currentBatches().smoke.writable(ParticleBatchGl.maxQuadsPerBatch()).smoke(color, x, y, angle, offsetX, offsetY, size);
    }

    public static void addGenericTextureParticle(int r, int g, int b, int a, int blendSrc, int blendDst,
                                                 float x, float y, float angle, float offsetX, float offsetY,
                                                 float width, float height, float tw, float th, int renderCount) {
        addGenericTextureParticle(ParticleParameters.rgba(r, g, b, a), blendSrc, blendDst,
                x, y, angle, offsetX, offsetY, width, height, tw, th, renderCount);
    }

    public static void addGenericTextureParticle(int color, int blendSrc, int blendDst,
                                                 float x, float y, float angle, float offsetX, float offsetY,
                                                 float width, float height, float tw, float th, int renderCount) {
        Batch batch = currentBatches().generic;
        batch.blend(blendSrc, blendDst);
        int maxQuads = ParticleBatchGl.maxQuadsPerBatch();
        for (int first = 0; first < renderCount;) {
            ParticleParameters params = batch.writable(maxQuads);
            int count = Math.min(renderCount - first, maxQuads - params.quadCount());
            params.generic(color, x, y, angle, offsetX, offsetY, width, height, tw, th, first, count);
            first += count;
        }
    }

    public static void addNebulaParticle(int r, int g, int b, int a, int blendSrc, int blendDst,
                                         float x, float y, float angle, float offsetX, float offsetY,
                                         float width, float height, float u0, float v0, float u1, float v1) {
        addNebulaParticle(ParticleParameters.rgba(r, g, b, a), blendSrc, blendDst,
                x, y, angle, offsetX, offsetY, width, height, u0, v0, u1, v1);
    }

    public static void addNebulaParticle(int color, int blendSrc, int blendDst,
                                         float x, float y, float angle, float offsetX, float offsetY,
                                         float width, float height, float u0, float v0, float u1, float v1) {
        Batch batch = currentBatches().nebula;
        batch.blend(blendSrc, blendDst);
        batch.writable(ParticleBatchGl.maxQuadsPerBatch())
                .nebula(color, x, y, angle, offsetX, offsetY, width, height, u0, v0, u1, v1);
    }

    public static boolean flushSmoothBatch() {
        return currentBatches().smooth.flushWithLegacyQuads();
    }

    public static boolean flushNegativeBatch() {
        return currentBatches().negative.flushWithLegacyQuads();
    }

    public static void flushSmokeBatch() {
        currentBatches().smoke.flush();
    }

    public static void flushGenericTextureBatch() {
        currentBatches().generic.flush();
    }

    public static void flushNebulaBatch() {
        currentBatches().nebula.flush();
    }

    static void submitPacked(ParticleParameters params) {
        if (ParticleBatchGl.trySubmit(params)) {
            return;
        }
        final int quadCount = params.quadCount();
        final Kind kind = params.kind();
        final String reason;
        final boolean fallbackDrawn;
        try {
            reason = ParticleBatchGl.diagnoseRejection(params);
            if (quadCount > 0 && BridgeSupport.installedQueue() != null) {
                final ParticleParameters.Vertices vertices = params.expand();
                BridgeSupport.recordLegacyTexturedQuads(
                        vertices.positions(), vertices.texCoords(), vertices.colors(), quadCount);
                fallbackDrawn = true;
            } else {
                fallbackDrawn = false;
            }
        } finally {
            params.release();
        }
        logRejectedSubmit(kind, quadCount, reason, fallbackDrawn);
    }

    private static void logRejectedSubmit(Kind kind, int quadCount, String reason, boolean fallbackDrawn) {
        long now = System.nanoTime();
        long last = LAST_REJECT_LOG_NANOS.get();
        if (now - last >= REJECT_LOG_INTERVAL_NANOS
                && LAST_REJECT_LOG_NANOS.compareAndSet(last, now)) {
            LOGGER.warn("[SSOptimizer] 粒子批次提交被当前录制状态拒绝（kind=" + kind
                    + ", quads=" + quadCount
                    + ", reason=" + reason + "），"
                    + (fallbackDrawn ? "已回退兼容顶点流绘制" : "队列未安装已跳过"));
        }
    }

    private record PrimaryOwner(Thread thread, BatchSet batches) {
    }

    private static final class BatchSet {

        int         forceLegacyDepth;
        final Batch smooth   = new Batch(Kind.SMOOTH);
        final Batch negative = new Batch(Kind.NEGATIVE);
        final Batch smoke    = new Batch(Kind.SMOKE);
        final Batch generic  = new Batch(Kind.GENERIC);
        final Batch nebula   = new Batch(Kind.NEBULA);

    }

    private static final class Batch {

        private final Kind kind;

        private @Nullable ParticleParameters pending;

        private boolean active;
        private boolean legacyQuadsOpen;
        private int     src = -1;
        private int     dst = -1;

        Batch(Kind kind) {
            this.kind = kind;
        }

        boolean begin(boolean allowModern) {
            if (pending != null) {
                pending.release();
                pending = null;
            }
            src = dst = -1;
            legacyQuadsOpen = false;
            active = allowModern && ParticleBatchGl.canSubmitOnRecordingThread(kind == Kind.GENERIC || kind == Kind.NEBULA);
            return active;
        }

        boolean beginWithLegacyQuads(boolean allowModern) {
            boolean started = begin(allowModern);
            legacyQuadsOpen = !started;
            return started;
        }

        boolean isActive() {
            return active;
        }

        boolean hasPending() {
            return pending != null && !pending.isEmpty();
        }

        void blend(int newSrc, int newDst) {
            if (newSrc == src && newDst == dst) {
                return;
            }
            flushPending();
            BridgeSupport.recordLegacyBlendFunc(newSrc, newDst);
            src = newSrc;
            dst = newDst;
        }

        ParticleParameters writable(int maxQuads) {
            ParticleParameters current = pending;
            if (current != null && current.quadCount() >= maxQuads) {
                flushPending();
                current = pending;
            }
            if (current == null) {
                current = kind.acquire();
                pending = current;
            }
            return current;
        }

        void flush() {
            try {
                flushPending();
            } finally {
                active = false;
                src = dst = -1;
            }
        }

        boolean flushWithLegacyQuads() {
            boolean needLegacyEnd = legacyQuadsOpen;
            legacyQuadsOpen = false;
            flush();
            return needLegacyEnd;
        }

        private void flushPending() {
            if (pending == null) {
                return;
            }
            ParticleParameters params = pending;
            pending = null;
            submitPacked(params);
        }

    }

}
