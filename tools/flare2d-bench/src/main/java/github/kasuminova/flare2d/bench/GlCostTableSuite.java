package github.kasuminova.flare2d.bench;

import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferLease;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import github.kasuminova.ssoptimizer.util.buffer.LittleEndianBytes;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * 单次 OpenGL 调用与 CPU 补槽操作的微秒单价测量表，用 1×1 像素小图元剥离填充率干扰。
 */
public final class GlCostTableSuite {
    private static final int CALLS_PER_SAMPLE = 2000;
    private static final int SAMPLE_ROUNDS = 40;

    private GlCostTableSuite() {
    }

    public static List<BenchStats> run(final GlBenchContext ctx, final GpuTimerRing timer, final BenchConfig cfg) {
        final List<BenchStats> results = new ArrayList<>();
        final int[] textures = BenchShaders.createTexturePool(16, 64);

        try (FlareGlHost host = ctx.createHost(true, false)) {
            final RenderPipeline pSingle = BenchShaders.registerSingleTextured(host, "price-single");
            final RenderPipeline p4 = BenchShaders.registerMultiTextured(host, "price-multi4", 4);
            final RenderPipeline p8 = BenchShaders.registerMultiTextured(host, "price-multi8", 8);
            final RenderPipeline p16 = BenchShaders.registerMultiTextured(host, "price-multi16", 16);
            final RenderPipeline pSolid = BenchShaders.registerSolid(host, "price-solid");

            // 预热编译管线并在 VBO 中为 24B / 20B / 12B 三种布局分别写入独立对齐的 1×1 四边形
            final int vbo = GL15.glGenBuffers();
            final int ebo = host.sharedQuadEbo(16);
            final int offset24 = 0;
            final int offset20 = 4 * BenchShaders.STRIDE_24B; // 96B（4 字节对齐）
            final int offset12 = offset20 + 4 * BenchShaders.STRIDE_20B; // 176B
            final int totalVboBytes = offset12 + 4 * BenchShaders.STRIDE_SOLID_12B; // 224B
            try (DirectBufferLease vLease = DirectBufferPool.global().borrow(totalVboBytes)) {
                final ByteBuffer vb = vLease.buffer();
                vb.clear();
                putTinyQuad24(vb);
                putTinyQuad20(vb);
                putTinyQuad12(vb);
                vb.flip();

                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
                GL15.glBufferData(GL15.GL_ARRAY_BUFFER, vb, GL15.GL_STATIC_DRAW);

                host.replaySession().preparePipeline(pSingle, vbo, offset20);
                host.replaySession().preparePipeline(p4, vbo, offset24);
                host.replaySession().preparePipeline(p8, vbo, offset24);
                host.replaySession().preparePipeline(p16, vbo, offset24);
                host.replaySession().preparePipeline(pSolid, vbo, offset12);

                for (int unit = 0; unit < 16; unit++) {
                    GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, textures[unit]);
                }
                GL13.glActiveTexture(GL13.GL_TEXTURE0);

                // 绑定 EBO 到各管线 VAO
                for (final RenderPipeline p : new RenderPipeline[]{pSingle, p4, p8, p16, pSolid}) {
                    GL30.glBindVertexArray(p.vaoId());
                    GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ebo);
                }

                results.add(measureOp(ctx, timer, "drawElemBaseVertex(single-tex)", () -> {
                    GL20.glUseProgram(pSingle.programId());
                    GL30.glBindVertexArray(pSingle.vaoId());
                }, () -> GL32.glDrawElementsBaseVertex(GL11.GL_TRIANGLES, 6, GL11.GL_UNSIGNED_SHORT, 0L, 0)));

                results.add(measureOp(ctx, timer, "drawElemBaseVertex(4-slot)", () -> {
                    GL20.glUseProgram(p4.programId());
                    GL30.glBindVertexArray(p4.vaoId());
                }, () -> GL32.glDrawElementsBaseVertex(GL11.GL_TRIANGLES, 6, GL11.GL_UNSIGNED_SHORT, 0L, 0)));

                results.add(measureOp(ctx, timer, "drawElemBaseVertex(8-slot)", () -> {
                    GL20.glUseProgram(p8.programId());
                    GL30.glBindVertexArray(p8.vaoId());
                }, () -> GL32.glDrawElementsBaseVertex(GL11.GL_TRIANGLES, 6, GL11.GL_UNSIGNED_SHORT, 0L, 0)));

                results.add(measureOp(ctx, timer, "drawElemBaseVertex(16-slot)", () -> {
                    GL20.glUseProgram(p16.programId());
                    GL30.glBindVertexArray(p16.vaoId());
                }, () -> GL32.glDrawElementsBaseVertex(GL11.GL_TRIANGLES, 6, GL11.GL_UNSIGNED_SHORT, 0L, 0)));

                results.add(measureProgramSwitchDraw(ctx, timer, "progSwitch+draw(single-tex)", pSingle, pSolid));
                results.add(measureProgramSwitchDraw(ctx, timer, "progSwitch+draw(4-slot)", p4, pSolid));
                results.add(measureProgramSwitchDraw(ctx, timer, "progSwitch+draw(8-slot)", p8, pSolid));
                results.add(measureProgramSwitchDraw(ctx, timer, "progSwitch+draw(16-slot)", p16, pSolid));

                final int progA = pSingle.programId();
                final int progB = pSolid.programId();
                results.add(measureIndexedOp(ctx, timer, "glUseProgram(2-prog toggle)", () -> {},
                        i -> GL20.glUseProgram((i & 1) == 0 ? progA : progB)));

                results.add(measureIndexedOp(ctx, timer, "glBindTexture(unit0 toggle)",
                        () -> GL13.glActiveTexture(GL13.GL_TEXTURE0),
                        i -> GL11.glBindTexture(GL11.GL_TEXTURE_2D, textures[i & 15])));

                results.add(measureIndexedOp(ctx, timer, "glActiveTex+glBindTex(8 units)", () -> {}, i -> {
                    final int u = i & 7;
                    GL13.glActiveTexture(GL13.GL_TEXTURE0 + u);
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, textures[(i + u) & 15]);
                }));

                results.add(measureIndexedOp(ctx, timer, "glBlendFuncSeparate(ALPHA/ADD)", () -> {}, i -> {
                    if ((i & 1) == 0) {
                        GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
                    } else {
                        GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE,
                                GL11.GL_SRC_ALPHA, GL11.GL_ONE);
                    }
                }));

                final int vaoA = pSingle.vaoId();
                final int vaoB = pSolid.vaoId();
                results.add(measureIndexedOp(ctx, timer, "glBindVertexArray(2-VAO toggle)", () -> {},
                        i -> GL30.glBindVertexArray((i & 1) == 0 ? vaoA : vaoB)));

                // 测试 64KB 非同步 map+unmap 单次成本
                final int mapVbo = GL15.glGenBuffers();
                final int mapRingBytes = 4 * 1024 * 1024;
                final int mapChunk = 64 * 1024;
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, mapVbo);
                GL15.glBufferData(GL15.GL_ARRAY_BUFFER, mapRingBytes, GL15.GL_STREAM_DRAW);
                try {
                    results.add(measureIndexedOp(ctx, timer, "mapBufferRange(UNSYNC 64KB)",
                            () -> GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, mapVbo),
                            i -> {
                                final int off = (i * mapChunk) & (mapRingBytes - 1);
                                if (off == 0) {
                                    GL15.glBufferData(GL15.GL_ARRAY_BUFFER, mapRingBytes, GL15.GL_STREAM_DRAW);
                                }
                                final ByteBuffer m = GL30.glMapBufferRange(
                                        GL15.GL_ARRAY_BUFFER, off, mapChunk,
                                        GL30.GL_MAP_WRITE_BIT | GL30.GL_MAP_UNSYNCHRONIZED_BIT
                                );
                                if (m != null) {
                                    GL15.glUnmapBuffer(GL15.GL_ARRAY_BUFFER);
                                }
                            }));
                } finally {
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                    GL15.glDeleteBuffers(mapVbo);
                }

                results.add(measureOp(ctx, timer, "glBegin/glEnd(1 tiny quad)", () -> {
                    GL20.glUseProgram(0);
                    GL30.glBindVertexArray(0);
                    GL13.glActiveTexture(GL13.GL_TEXTURE0);
                    GL11.glEnable(GL11.GL_TEXTURE_2D);
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, textures[0]);
                }, () -> {
                    GL11.glBegin(GL11.GL_QUADS);
                    GL11.glTexCoord2f(0f, 0f);
                    GL11.glVertex2f(1f, 1f);
                    GL11.glTexCoord2f(1f, 0f);
                    GL11.glVertex2f(2f, 1f);
                    GL11.glTexCoord2f(1f, 1f);
                    GL11.glVertex2f(2f, 2f);
                    GL11.glTexCoord2f(0f, 1f);
                    GL11.glVertex2f(1f, 2f);
                    GL11.glEnd();
                }));

                // 纯 CPU：扫描 3.52 MiB（153,600 个 24B 顶点）做 patchVertexTexSlot 的热缓存每帧下限成本
                results.add(measureCpuPatchTexSlot());
            } finally {
                GL20.glUseProgram(0);
                GL30.glBindVertexArray(0);
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                for (int unit = 0; unit < 16; unit++) {
                    GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
                    GL11.glDisable(GL11.GL_TEXTURE_2D);
                }
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
                host.replaySession().ensureLegacy();
                GL15.glDeleteBuffers(vbo);
            }
        } finally {
            BenchShaders.deleteTextures(textures);
        }
        return results;
    }

    private static BenchStats measureProgramSwitchDraw(final GlBenchContext ctx,
                                                       final GpuTimerRing timer,
                                                       final String name,
                                                       final RenderPipeline textured,
                                                       final RenderPipeline solid) {
        final int progA = textured.programId();
        final int vaoA = textured.vaoId();
        final int progB = solid.programId();
        final int vaoB = solid.vaoId();
        return measureIndexedOp(ctx, timer, name, () -> {}, i -> {
            if ((i & 1) == 0) {
                GL20.glUseProgram(progA);
                GL30.glBindVertexArray(vaoA);
            } else {
                GL20.glUseProgram(progB);
                GL30.glBindVertexArray(vaoB);
            }
            GL32.glDrawElementsBaseVertex(GL11.GL_TRIANGLES, 6, GL11.GL_UNSIGNED_SHORT, 0L, 0);
        });
    }

    private static BenchStats measureOp(final GlBenchContext ctx,
                                        final GpuTimerRing timer,
                                        final String name,
                                        final Runnable setup,
                                        final Runnable op) {
        return measureIndexedOp(ctx, timer, name, setup, ignored -> op.run());
    }

    @FunctionalInterface
    private interface IntOp {
        void run(int i);
    }

    private static BenchStats measureIndexedOp(final GlBenchContext ctx,
                                               final GpuTimerRing timer,
                                               final String name,
                                               final Runnable setup,
                                               final IntOp op) {
        ctx.bindCanvasAndClear();
        setup.run();
        for (int w = 0; w < 5; w++) {
            for (int i = 0; i < CALLS_PER_SAMPLE; i++) {
                op.run(i);
            }
        }
        ctx.drainGpu();

        final long[] cpuSamples = new long[SAMPLE_ROUNDS];
        timer.reset(SAMPLE_ROUNDS);
        for (int r = 0; r < SAMPLE_ROUNDS; r++) {
            timer.beginFrame();
            final long t0 = System.nanoTime();
            for (int i = 0; i < CALLS_PER_SAMPLE; i++) {
                op.run(i);
            }
            final long t1 = System.nanoTime();
            timer.endFrame();
            cpuSamples[r] = t1 - t0;
        }
        final long[] gpuSamples = timer.finishAndCollect();
        ctx.drainGpu();

        return BenchStats.fromSamples(
                "prices",
                name,
                cpuSamples,
                gpuSamples,
                CALLS_PER_SAMPLE,
                CALLS_PER_SAMPLE,
                0.0,
                "-",
                "PASS",
                CALLS_PER_SAMPLE + " calls/round"
        );
    }

    private static BenchStats measureCpuPatchTexSlot() {
        final int verts = 153_600; // 3.68 MB @ 24B
        final int bytes = verts * BenchShaders.STRIDE_24B;
        final byte[] buf = new byte[bytes];
        for (int w = 0; w < 10; w++) {
            patchLoop(buf, bytes, (float) (w & 15));
        }
        final long[] samples = new long[SAMPLE_ROUNDS];
        int sink = 0;
        for (int r = 0; r < SAMPLE_ROUNDS; r++) {
            final long t0 = System.nanoTime();
            patchLoop(buf, bytes, (float) (r & 15));
            final long t1 = System.nanoTime();
            samples[r] = t1 - t0;
            sink ^= buf[(r * 97) % bytes];
        }
        return BenchStats.fromSamples(
                "prices",
                "CPU patchVertexTexSlot(3.52MiB)",
                samples,
                new long[0],
                verts,
                1,
                bytes / (1024.0 * 1024.0),
                "-",
                "PASS",
                "153.6k verts (sink=" + (sink & 1) + ")"
        );
    }

    private static void patchLoop(final byte[] staging, final int byteLength, final float slot) {
        for (int pos = 20; pos < byteLength; pos += 24) {
            LittleEndianBytes.putFloat(staging, pos, slot);
        }
    }

    private static void putTinyQuad24(final ByteBuffer vb) {
        final int white = BenchShaders.packAbgr(255, 255, 255, 255);
        putTinyV24(vb, 1f, 1f, 0f, 0f, white);
        putTinyV24(vb, 2f, 1f, 1f, 0f, white);
        putTinyV24(vb, 2f, 2f, 1f, 1f, white);
        putTinyV24(vb, 1f, 2f, 0f, 1f, white);
    }

    private static void putTinyV24(final ByteBuffer vb, final float x, final float y, final float u, final float v, final int abgr) {
        vb.putFloat(x).putFloat(y).putFloat(u).putFloat(v).putInt(abgr).putFloat(0f);
    }

    private static void putTinyQuad20(final ByteBuffer vb) {
        final int white = BenchShaders.packAbgr(255, 255, 255, 255);
        putTinyV20(vb, 1f, 1f, 0f, 0f, white);
        putTinyV20(vb, 2f, 1f, 1f, 0f, white);
        putTinyV20(vb, 2f, 2f, 1f, 1f, white);
        putTinyV20(vb, 1f, 2f, 0f, 1f, white);
    }

    private static void putTinyV20(final ByteBuffer vb, final float x, final float y, final float u, final float v, final int abgr) {
        vb.putFloat(x).putFloat(y).putFloat(u).putFloat(v).putInt(abgr);
    }

    private static void putTinyQuad12(final ByteBuffer vb) {
        final int white = BenchShaders.packAbgr(255, 255, 255, 255);
        vb.putFloat(1f).putFloat(1f).putInt(white);
        vb.putFloat(2f).putFloat(1f).putInt(white);
        vb.putFloat(2f).putFloat(2f).putInt(white);
        vb.putFloat(1f).putFloat(2f).putInt(white);
    }
}
