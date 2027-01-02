package github.kasuminova.flare2d.bench;

import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.host.ReplaySession;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferLease;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import github.kasuminova.ssoptimizer.util.buffer.LittleEndianBytes;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * 兼容固定管线绘制路径对比（glBegin/glEnd vs 私有 VAO vs ClientArrays），
 * 分别测纯固定管线与「穿插现代着色器」两种场景，量化驱动域切换开销。
 */
public final class LegacyPathSuite {

    private static final int LEGACY_DRAWS_PER_FRAME = 1200;
    private static final int MODERN_INTERLEAVE_STEP = 10; // 每 10 次固定管线绘制穿插 1 次现代着色器绘制

    private LegacyPathSuite() {
    }

    public static List<BenchStats> run(final GlBenchContext ctx, final GpuTimerRing timer, final BenchConfig cfg) {
        final List<BenchStats> results = new ArrayList<>();
        final int[] textures = BenchShaders.createTexturePool(8, 128);
        try {
            results.add(runPath(ctx, timer, cfg, textures, Mode.IMMEDIATE, false));
            results.add(runPath(ctx, timer, cfg, textures, Mode.PRIVATE_VAO, false));
            results.add(runPath(ctx, timer, cfg, textures, Mode.CLIENT_ARRAYS, false));

            results.add(runPath(ctx, timer, cfg, textures, Mode.IMMEDIATE, true));
            results.add(runPath(ctx, timer, cfg, textures, Mode.PRIVATE_VAO, true));
            results.add(runPath(ctx, timer, cfg, textures, Mode.CLIENT_ARRAYS, true));
        } finally {
            BenchShaders.deleteTextures(textures);
        }
        return results;
    }

    private enum Mode {

        IMMEDIATE("immediate-glBegin"),
        PRIVATE_VAO("private-vao-baseVertex"),
        CLIENT_ARRAYS("client-arrays-vao0");

        final String label;

        Mode(final String label) {
            this.label = label;
        }

    }

    private static BenchStats runPath(final GlBenchContext ctx,
                                      final GpuTimerRing timer,
                                      final BenchConfig cfg,
                                      final int[] textures,
                                      final Mode mode,
                                      final boolean interleaveModern) {
        final String caseName = (interleaveModern ? "mixed-modern/" : "pure-legacy/") + mode.label;
        final int vertsPerBatch = 4;
        final int totalVerts = LEGACY_DRAWS_PER_FRAME * vertsPerBatch;
        final int posBytes = totalVerts * 12;
        final int uvBytes = totalVerts * 8;
        final int colBytes = totalVerts * 4;
        final int vboTotalBytes = posBytes + uvBytes + colBytes;

        final int vbo = GL15.glGenBuffers();
        final int ebo = GL15.glGenBuffers();
        final int vao = GL30.glGenVertexArrays();

        try (FlareGlHost host = ctx.createHost(cfg.disablePersistent(), false);
             DirectBufferLease posLease = DirectBufferPool.global().borrow(posBytes);
             DirectBufferLease uvLease = DirectBufferPool.global().borrow(uvBytes);
             DirectBufferLease colLease = DirectBufferPool.global().borrow(colBytes);
             DirectBufferLease idxLease = DirectBufferPool.global().borrow(6 * 2)) {

            final RenderPipeline modernPipe = BenchShaders.registerSingleTextured(host, "legacy-interleave-modern");
            final CommandEncoder modernEnc = host.createEncoder();
            final byte[] modernQuad = buildModernQuad(ctx.width(), ctx.height());

            final ByteBuffer posBuf = posLease.buffer();
            final ByteBuffer uvBuf = uvLease.buffer();
            final ByteBuffer colBuf = colLease.buffer();
            fillSeparateArrays(posBuf, uvBuf, colBuf, LEGACY_DRAWS_PER_FRAME, ctx.width(), ctx.height());

            final ByteBuffer idxBuf = idxLease.buffer();
            idxBuf.clear();
            idxBuf.putShort((short) 0).putShort((short) 1).putShort((short) 2)
                    .putShort((short) 0).putShort((short) 2).putShort((short) 3);
            idxBuf.flip();

            // 预配置私有 VAO（分离 VBO 属性指针与共享 EBO）
            GL30.glBindVertexArray(vao);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, vboTotalBytes, GL15.GL_STREAM_DRAW);
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ebo);
            GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, idxBuf, GL15.GL_STATIC_DRAW);
            GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
            GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
            GL11.glVertexPointer(3, GL11.GL_FLOAT, 0, 0L);
            GL11.glTexCoordPointer(2, GL11.GL_FLOAT, 0, posBytes);
            GL11.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, 0, posBytes + uvBytes);
            GL30.glBindVertexArray(0);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);

            for (int f = 0; f < cfg.warmupFrames(); f++) {
                executeFrame(ctx, host, modernPipe, modernEnc, modernQuad, textures, mode, interleaveModern,
                        vao, vbo, vboTotalBytes, posBuf, uvBuf, colBuf);
                ctx.finishFrame();
            }
            ctx.drainGpu();

            final int totalFrames = cfg.measureFrames();
            final long[] cpuSamples = new long[totalFrames];
            timer.reset(totalFrames);

            for (int f = 0; f < totalFrames; f++) {
                ctx.bindCanvasAndClear();
                timer.beginFrame();
                final long t0 = System.nanoTime();
                executeFrameBody(host, modernPipe, modernEnc, modernQuad, textures, mode, interleaveModern,
                        vao, vbo, vboTotalBytes, posBuf, uvBuf, colBuf);
                final long t1 = System.nanoTime();
                timer.endFrame();
                ctx.finishFrame();
                cpuSamples[f] = t1 - t0;
            }
            final long[] gpuSamples = timer.finishAndCollect();
            ctx.drainGpu();

            final int totalDraws = LEGACY_DRAWS_PER_FRAME
                    + (interleaveModern ? LEGACY_DRAWS_PER_FRAME / MODERN_INTERLEAVE_STEP : 0);
            return BenchStats.fromSamples(
                    "legacy",
                    caseName,
                    cpuSamples,
                    gpuSamples,
                    totalDraws,
                    totalDraws,
                    mode == Mode.PRIVATE_VAO ? vboTotalBytes / (1024.0 * 1024.0) : 0.0,
                    "-",
                    "PASS",
                    interleaveModern ? "every 10 legacy draws + 1 modern draw" : "legacy only"
            );
        } finally {
            GL20.glUseProgram(0);
            GL30.glBindVertexArray(0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0);
            GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);
            GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            GL11.glDisableClientState(GL11.GL_COLOR_ARRAY);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL30.glDeleteVertexArrays(vao);
            GL15.glDeleteBuffers(vbo);
            GL15.glDeleteBuffers(ebo);
        }
    }

    private static void executeFrame(final GlBenchContext ctx,
                                     final FlareGlHost host,
                                     final RenderPipeline modernPipe,
                                     final CommandEncoder modernEnc,
                                     final byte[] modernQuad,
                                     final int[] textures,
                                     final Mode mode,
                                     final boolean interleaveModern,
                                     final int vao,
                                     final int vbo,
                                     final int vboTotalBytes,
                                     final ByteBuffer posBuf,
                                     final ByteBuffer uvBuf,
                                     final ByteBuffer colBuf) {
        ctx.bindCanvasAndClear();
        executeFrameBody(host, modernPipe, modernEnc, modernQuad, textures, mode, interleaveModern,
                vao, vbo, vboTotalBytes, posBuf, uvBuf, colBuf);
    }

    private static void executeFrameBody(final FlareGlHost host,
                                         final RenderPipeline modernPipe,
                                         final CommandEncoder modernEnc,
                                         final byte[] modernQuad,
                                         final int[] textures,
                                         final Mode mode,
                                         final boolean interleaveModern,
                                         final int vao,
                                         final int vbo,
                                         final int vboTotalBytes,
                                         final ByteBuffer posBuf,
                                         final ByteBuffer uvBuf,
                                         final ByteBuffer colBuf) {
        final ReplaySession session = host.replaySession();
        GL11.glEnable(GL11.GL_TEXTURE_2D);

        if (mode == Mode.PRIVATE_VAO) {
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, vboTotalBytes, GL15.GL_STREAM_DRAW);
            final ByteBuffer mapped = GL30.glMapBufferRange(
                    GL15.GL_ARRAY_BUFFER, 0L, vboTotalBytes,
                    GL30.GL_MAP_WRITE_BIT | GL30.GL_MAP_UNSYNCHRONIZED_BIT
            );
            if (mapped != null) {
                mapped.put(0, posBuf, 0, posBuf.limit());
                mapped.put(posBuf.limit(), uvBuf, 0, uvBuf.limit());
                mapped.put(posBuf.limit() + uvBuf.limit(), colBuf, 0, colBuf.limit());
                GL15.glUnmapBuffer(GL15.GL_ARRAY_BUFFER);
            }
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        }

        for (int i = 0; i < LEGACY_DRAWS_PER_FRAME; i++) {
            final int tex = textures[i & 7];
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
            GL11.glPushMatrix();
            GL11.glTranslatef(0.5f, 0.5f, 0f);

            switch (mode) {
                case IMMEDIATE -> emitImmediateQuad(posBuf, uvBuf, colBuf, i * 4);
                case PRIVATE_VAO -> {
                    GL30.glBindVertexArray(vao);
                    GL32.glDrawElementsBaseVertex(GL11.GL_TRIANGLES, 6, GL11.GL_UNSIGNED_SHORT, 0L, i * 4);
                    GL30.glBindVertexArray(0);
                }
                case CLIENT_ARRAYS -> {
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                    GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
                    GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
                    GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
                    GL11.glVertexPointer(3, GL11.GL_FLOAT, 0, posBuf);
                    GL11.glTexCoordPointer(2, GL11.GL_FLOAT, 0, uvBuf);
                    GL11.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, 0, colBuf);
                    GL11.glDrawArrays(GL11.GL_QUADS, i * 4, 4);
                }
            }
            GL11.glPopMatrix();

            if (interleaveModern && (i % MODERN_INTERLEAVE_STEP == MODERN_INTERLEAVE_STEP - 1)) {
                if (mode == Mode.CLIENT_ARRAYS) {
                    GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);
                    GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
                    GL11.glDisableClientState(GL11.GL_COLOR_ARRAY);
                }
                modernEnc.drawQuads(modernPipe, BlendMode.ALPHA, tex, modernQuad, 0, modernQuad.length, 1);
                final CommandSegment seg = modernEnc.seal();
                session.executeSegment(seg);
                session.ensureLegacy();
                session.resetSubmissionStats();
                modernEnc.reset();
                GL11.glEnable(GL11.GL_TEXTURE_2D);
            }
        }
        if (mode == Mode.CLIENT_ARRAYS) {
            GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);
            GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            GL11.glDisableClientState(GL11.GL_COLOR_ARRAY);
        }
    }

    private static void emitImmediateQuad(final ByteBuffer pos,
                                          final ByteBuffer uv,
                                          final ByteBuffer col,
                                          final int firstVertex) {
        GL11.glBegin(GL11.GL_QUADS);
        for (int k = 0; k < 4; k++) {
            final int v = firstVertex + k;
            final int cOff = v * 4;
            GL11.glColor4ub(col.get(cOff), col.get(cOff + 1), col.get(cOff + 2), col.get(cOff + 3));
            final int uOff = v * 8;
            GL11.glTexCoord2f(uv.getFloat(uOff), uv.getFloat(uOff + 4));
            final int pOff = v * 12;
            GL11.glVertex3f(pos.getFloat(pOff), pos.getFloat(pOff + 4), pos.getFloat(pOff + 8));
        }
        GL11.glEnd();
    }

    private static void fillSeparateArrays(final ByteBuffer pos,
                                           final ByteBuffer uv,
                                           final ByteBuffer col,
                                           final int quadCount,
                                           final int width,
                                           final int height) {
        pos.clear();
        uv.clear();
        col.clear();
        final float side = 40f;
        final int maxX = Math.max(1, (int) (width - side));
        final int maxY = Math.max(1, (int) (height - side));
        for (int i = 0; i < quadCount; i++) {
            final float x0 = (i * 59) % maxX;
            final float y0 = (i * 113) % maxY;
            final float x1 = x0 + side;
            final float y1 = y0 + side;
            pos.putFloat(x0).putFloat(y0).putFloat(0f);
            pos.putFloat(x1).putFloat(y0).putFloat(0f);
            pos.putFloat(x1).putFloat(y1).putFloat(0f);
            pos.putFloat(x0).putFloat(y1).putFloat(0f);

            uv.putFloat(0f).putFloat(0f);
            uv.putFloat(1f).putFloat(0f);
            uv.putFloat(1f).putFloat(1f);
            uv.putFloat(0f).putFloat(1f);

            for (int k = 0; k < 4; k++) {
                col.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) 96);
            }
        }
        pos.flip();
        uv.flip();
        col.flip();
    }

    private static byte[] buildModernQuad(final int width, final int height) {
        final byte[] out = new byte[4 * BenchShaders.STRIDE_20B];
        final int abgr = BenchShaders.packAbgr(255, 255, 255, 96);
        final float x0 = width * 0.25f;
        final float y0 = height * 0.25f;
        final float x1 = x0 + 64f;
        final float y1 = y0 + 64f;
        putV(out, 0, x0, y0, 0f, 0f, abgr);
        putV(out, 20, x1, y0, 1f, 0f, abgr);
        putV(out, 40, x1, y1, 1f, 1f, abgr);
        putV(out, 60, x0, y1, 0f, 1f, abgr);
        return out;
    }

    private static void putV(final byte[] dst, final int off, final float x, final float y, final float u, final float v, final int abgr) {
        LittleEndianBytes.putFloat(dst, off, x);
        LittleEndianBytes.putFloat(dst, off + 4, y);
        LittleEndianBytes.putFloat(dst, off + 8, u);
        LittleEndianBytes.putFloat(dst, off + 12, v);
        LittleEndianBytes.putInt(dst, off + 16, abgr);
    }

}
