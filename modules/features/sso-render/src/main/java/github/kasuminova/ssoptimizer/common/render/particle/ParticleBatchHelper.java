package github.kasuminova.ssoptimizer.common.render.particle;

import github.kasuminova.ssoptimizer.bridge.draw.ParticleBatchGl;
import github.kasuminova.ssoptimizer.bridge.opengl.GL11;
import github.kasuminova.ssoptimizer.bridge.state.GlDispatch;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleParameters.Kind;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleParameters.Vertices;
import github.kasuminova.ssoptimizer.common.runtime.NativeRuntime;

import java.awt.Color;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

public final class ParticleBatchHelper {
    static final int MAX_PARTICLES = 16384;

    private static final ThreadLocal<BatchSet> FALLBACK_BATCHES = ThreadLocal.withInitial(BatchSet::new);
    private static volatile PrimaryOwner primaryOwner;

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

    public static Color adjustBrightness(Color color, float brightness) {
        int rgba = brightnessRgba(color, brightness);
        return new Color(Integer.rotateRight(rgba, 8), true);
    }

    public static int brightnessRgba(Color color, float brightness) {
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

    public static void beginSmoothBatch() { currentBatches().smooth.begin(); }
    public static void beginNegativeBatch() { currentBatches().negative.begin(); }
    public static void beginSmokeBatch() { currentBatches().smoke.begin(); }
    public static void beginGenericTextureBatch() { currentBatches().generic.begin(); }
    public static void beginNebulaBatch() { currentBatches().nebula.begin(); }

    public static void addSmoothParticle(int r, int g, int b, int a, float x, float y,
                                         float offsetX, float offsetY, float size) {
        addSmoothParticle(ParticleParameters.rgba(r, g, b, a), x, y, offsetX, offsetY, size);
    }

    public static void addSmoothParticle(int color, float x, float y, float offsetX, float offsetY, float size) {
        currentBatches().smooth.writable().axis(color, x + offsetX, y + offsetY, size);
    }

    public static void addNegativeParticle(int r, int g, int b, int a, float x, float y,
                                           float offsetX, float offsetY, float size) {
        addNegativeParticle(ParticleParameters.rgba(r, g, b, a), x, y, offsetX, offsetY, size);
    }

    public static void addNegativeParticle(int color, float x, float y, float offsetX, float offsetY, float size) {
        currentBatches().negative.writable().axis(color, x + offsetX, y + offsetY, size);
    }

    public static void addSmokeParticle(int r, int g, int b, int a, float x, float y, float angle,
                                        float offsetX, float offsetY, float size) {
        addSmokeParticle(ParticleParameters.rgba(r, g, b, a), x, y, angle, offsetX, offsetY, size);
    }

    public static void addSmokeParticle(int color, float x, float y, float angle,
                                        float offsetX, float offsetY, float size) {
        currentBatches().smoke.writable().smoke(color, x, y, angle, offsetX, offsetY, size);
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
        for (int first = 0; first < renderCount; ) {
            ParticleParameters params = batch.writable();
            int count = Math.min(renderCount - first, MAX_PARTICLES - params.quadCount());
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
        batch.writable().nebula(color, x, y, angle, offsetX, offsetY, width, height, u0, v0, u1, v1);
    }

    public static void flushSmoothBatch() { currentBatches().smooth.flush(); }
    public static void flushNegativeBatch() { currentBatches().negative.flush(); }
    public static void flushSmokeBatch() { currentBatches().smoke.flush(); }
    public static void flushGenericTextureBatch() { currentBatches().generic.flush(); }
    public static void flushNebulaBatch() { currentBatches().nebula.flush(); }

    static void submitPacked(ParticleParameters params) {
        if (GlDispatch.canSubmitOwnedDraw()) {
            ParticleBatchGl.submit(params);
            return;
        }
        try {
            drawOnCallingThread(params);
        } finally {
            params.release();
        }
    }

    private record PrimaryOwner(Thread thread, BatchSet batches) {
    }

    private static final class BatchSet {
        final Batch smooth = new Batch(Kind.SMOOTH);
        final Batch negative = new Batch(Kind.NEGATIVE);
        final Batch smoke = new Batch(Kind.SMOKE);
        final Batch generic = new Batch(Kind.GENERIC);
        final Batch nebula = new Batch(Kind.NEBULA);
    }

    private static final class Batch {
        private final Kind kind;
        private ParticleParameters pending;
        private int src = -1;
        private int dst = -1;

        Batch(Kind kind) {
            this.kind = kind;
        }

        void begin() {
            if (pending != null) {
                pending.release();
                pending = null;
            }
            src = dst = -1;
        }

        void blend(int newSrc, int newDst) {
            if (newSrc == src && newDst == dst) {
                return;
            }
            flush();
            GL11.glBlendFunc(newSrc, newDst);
            src = newSrc;
            dst = newDst;
        }

        ParticleParameters writable() {
            if (pending != null && pending.quadCount() == MAX_PARTICLES) {
                flush();
            }
            if (pending == null) {
                pending = kind.acquire();
            }
            return pending;
        }

        void flush() {
            if (pending == null) {
                return;
            }
            ParticleParameters params = pending;
            pending = null;
            submitPacked(params);
        }
    }

    private static void drawOnCallingThread(ParticleParameters params) {
        Vertices vertices = params.expand();
        ByteBuffer colors = vertices.colors();
        FloatBuffer positions = vertices.positions(), uv = vertices.texCoords();
        int numVertices = positions.remaining() / 2;
        if (params.smooth()) {
            if (NativeRuntime.isGlReady()) {
                nativeRenderImmediateQuads(colors, positions, uv, numVertices);
                return;
            }
            GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
            for (int i = 0; i < numVertices; i++) {
                GL11.glColor4ub(colors.get(i * 4), colors.get(i * 4 + 1), colors.get(i * 4 + 2), colors.get(i * 4 + 3));
                GL11.glTexCoord2f(uv.get(i * 2), uv.get(i * 2 + 1));
                GL11.glVertex2f(positions.get(i * 2), positions.get(i * 2 + 1));
            }
            GL11.glEnd();
            return;
        }
        GL11.glPushClientAttrib(org.lwjgl.opengl.GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        try {
            GL11.glEnableClientState(org.lwjgl.opengl.GL11.GL_COLOR_ARRAY);
            GL11.glEnableClientState(org.lwjgl.opengl.GL11.GL_VERTEX_ARRAY);
            GL11.glEnableClientState(org.lwjgl.opengl.GL11.GL_TEXTURE_COORD_ARRAY);
            GL11.glColorPointer(4, true, 0, colors);
            GL11.glVertexPointer(2, 0, positions);
            GL11.glTexCoordPointer(2, 0, uv);
            GL11.glDrawArrays(org.lwjgl.opengl.GL11.GL_QUADS, 0, numVertices);
        } finally {
            GL11.glPopClientAttrib();
        }
        int last = colors.limit() - 4;
        GL11.glColor4ub(colors.get(last), colors.get(last + 1), colors.get(last + 2), colors.get(last + 3));
    }

    static native void nativeRenderImmediateQuads(ByteBuffer colors, FloatBuffer positions,
                                                 FloatBuffer texCoords, int numVertices);
}
