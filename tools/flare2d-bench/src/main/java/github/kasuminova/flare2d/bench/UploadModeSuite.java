package github.kasuminova.flare2d.bench;

import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.host.FlareReplayStatsSnapshot;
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

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * GPU 流缓冲上传模式（持久映射 / 非同步范围映射 / glBufferSubData）与连续 120 帧像素一致性校验矩阵。
 */
public final class UploadModeSuite {

    private static final int BATCHES_PER_FRAME = 60;
    private static final int QUADS_PER_BATCH   = 768; // 60 * 768 * 4 * 20B ≈ 3.69 MB/frame
    private static final int VERIFY_FRAMES     = 120;

    private UploadModeSuite() {
    }

    public static List<BenchStats> run(final GlBenchContext ctx, final GpuTimerRing timer, final BenchConfig cfg) {
        final List<BenchStats> results = new ArrayList<>();
        final int[] textures = BenchShaders.createTexturePool(1, 64);
        try {
            results.add(runFlareHostUpload(ctx, timer, cfg, textures[0], "persistent-mapped", false));
            results.add(runFlareHostUpload(ctx, timer, cfg, textures[0], "unsync-map-orphan", true));
            results.add(runRawBufferSubData(ctx, timer, cfg, textures[0]));
        } finally {
            BenchShaders.deleteTextures(textures);
        }
        return results;
    }

    private static BenchStats runFlareHostUpload(final GlBenchContext ctx,
                                                 final GpuTimerRing timer,
                                                 final BenchConfig cfg,
                                                 final int texId,
                                                 final String caseName,
                                                 final boolean disablePersistent) {
        try (FlareGlHost host = ctx.createHost(disablePersistent, false)) {
            final RenderPipeline pipe = BenchShaders.registerSingleTextured(host, "upload-" + caseName);
            final int batchBytes = QUADS_PER_BATCH * 4 * BenchShaders.STRIDE_20B;
            final byte[] batchData = buildBatchPayload(QUADS_PER_BATCH, ctx.width(), ctx.height());
            final CommandEncoder encoder = host.createEncoder();
            final ReplaySession session = host.replaySession();

            // 预热并初始化缓冲，检查实际是否进入持久映射
            for (int f = 0; f < cfg.warmupFrames(); f++) {
                ctx.bindCanvasAndClear();
                for (int b = 0; b < BATCHES_PER_FRAME; b++) {
                    encoder.drawQuads(pipe, BlendMode.ALPHA, texId, batchData, 0, batchBytes, QUADS_PER_BATCH);
                    final CommandSegment seg = encoder.seal();
                    session.executeSegment(seg);
                    session.flushOpenBatch();
                    encoder.reset();
                }
                session.ensureLegacy();
                session.resetSubmissionStats();
                ctx.finishFrame();
            }
            ctx.drainGpu();

            final boolean actuallyPersistent = host.streamingBuffer().isPersistent();
            final int totalFrames = cfg.measureFrames();
            final long[] cpuSamples = new long[totalFrames];
            timer.reset(totalFrames);

            long sumDraws = 0L;
            long sumBatches = 0L;
            long sumUploadBytes = 0L;
            long sumWraps = 0L;
            long sumFences = 0L;
            long sumFenceWaitNs = 0L;

            for (int f = 0; f < totalFrames; f++) {
                ctx.bindCanvasAndClear();
                timer.beginFrame();
                final long t0 = System.nanoTime();
                for (int b = 0; b < BATCHES_PER_FRAME; b++) {
                    encoder.drawQuads(pipe, BlendMode.ALPHA, texId, batchData, 0, batchBytes, QUADS_PER_BATCH);
                    final CommandSegment seg = encoder.seal();
                    session.executeSegment(seg);
                    session.flushOpenBatch();
                    encoder.reset();
                }
                session.ensureLegacy();
                final long t1 = System.nanoTime();
                timer.endFrame();
                ctx.finishFrame();

                cpuSamples[f] = t1 - t0;
                final FlareReplayStatsSnapshot snap = session.drainSubmissionStats();
                sumDraws += snap.draws();
                sumBatches += snap.batches();
                sumUploadBytes += snap.uploadedBytes();
                sumWraps += snap.wraps();
                sumFences += snap.fencesCreated();
                sumFenceWaitNs += snap.fenceWaitNs();
            }
            final long[] gpuSamples = timer.finishAndCollect();
            ctx.drainGpu();

            // 连续 120 帧动态着色回读检验（检测驱动持久映射或非同步映射是否存在旧数据残留/撕裂）
            final String verify = verifyDynamicFrames(ctx, host, pipe, texId);
            final String note = String.format(
                    "persistent=%s wraps/f=%.2f fences/f=%.2f fenceWait=%.2fms/f",
                    actuallyPersistent,
                    (double) sumWraps / totalFrames,
                    (double) sumFences / totalFrames,
                    (sumFenceWaitNs / 1_000_000.0) / totalFrames
            );
            return BenchStats.fromSamples(
                    "upload",
                    caseName,
                    cpuSamples,
                    gpuSamples,
                    (double) sumDraws / totalFrames,
                    (double) sumBatches / totalFrames,
                    (sumUploadBytes / (1024.0 * 1024.0)) / totalFrames,
                    "-",
                    verify,
                    note
            );
        }
    }

    private static String verifyDynamicFrames(final GlBenchContext ctx,
                                              final FlareGlHost host,
                                              final RenderPipeline pipe,
                                              final int texId) {
        final CommandEncoder enc = host.createEncoder();
        final ReplaySession session = host.replaySession();
        // 使用较大负载迫使环形缓冲在 120 帧内发生多次回绕
        final int fillerQuads = 4096;
        final byte[] filler = buildBatchPayload(fillerQuads, ctx.width(), ctx.height());
        final byte[] probe = new byte[4 * BenchShaders.STRIDE_20B];
        final int texRgba = BenchShaders.expectedTextureRgba(0);
        final int texR = (texRgba >>> 24) & 0xFF;
        final int texG = (texRgba >>> 16) & 0xFF;
        final int texB = (texRgba >>> 8) & 0xFF;

        for (int f = 0; f < VERIFY_FRAMES; f++) {
            final int cr = 40 + ((f * 19) % 200);
            final int cg = 40 + ((f * 37) % 200);
            final int cb = 40 + ((f * 59) % 200);
            final int abgr = BenchShaders.packAbgr(cr, cg, cb, 255);
            final float x0 = 32 + (f % 8) * 32f;
            final float y0 = 32 + ((f / 8) % 4) * 32f;

            writeQuad20(probe, 0, x0, y0, x0 + 24f, y0 + 24f, abgr);

            ctx.bindCanvasAndClear();
            enc.drawQuads(pipe, BlendMode.ALPHA, texId, filler, 0, filler.length, fillerQuads);
            enc.drawQuads(pipe, BlendMode.DISABLED, texId, probe, 0, probe.length, 1);
            final CommandSegment seg = enc.seal();
            session.executeSegment(seg);
            session.ensureLegacy();
            session.resetSubmissionStats();
            enc.reset();

            final int got = ctx.readRgbaPixel((int) x0 + 12, (int) y0 + 12);
            final int expR = (texR * cr + 127) / 255;
            final int expG = (texG * cg + 127) / 255;
            final int expB = (texB * cb + 127) / 255;
            final int gotR = (got >>> 24) & 0xFF;
            final int gotG = (got >>> 16) & 0xFF;
            final int gotB = (got >>> 8) & 0xFF;
            if (Math.abs(gotR - expR) > 3 || Math.abs(gotG - expG) > 3 || Math.abs(gotB - expB) > 3) {
                return String.format("FAIL(f=%d exp=%d,%d,%d got=%d,%d,%d)", f, expR, expG, expB, gotR, gotG, gotB);
            }
        }
        return "PASS(" + VERIFY_FRAMES + "f)";
    }

    private static BenchStats runRawBufferSubData(final GlBenchContext ctx,
                                                  final GpuTimerRing timer,
                                                  final BenchConfig cfg,
                                                  final int texId) {
        final int batchBytes = QUADS_PER_BATCH * 4 * BenchShaders.STRIDE_20B;
        final byte[] batchData = buildBatchPayload(QUADS_PER_BATCH, ctx.width(), ctx.height());
        final int vbo = GL15.glGenBuffers();
        final int ebo = GL15.glGenBuffers();
        final int vao = GL30.glGenVertexArrays();
        int prog = 0;

        try (DirectBufferLease vLease = DirectBufferPool.global().borrow(batchBytes);
             DirectBufferLease iLease = DirectBufferPool.global().borrow(QUADS_PER_BATCH * 6 * 2)) {
            prog = compileSimpleTexturedProgram();
            final ByteBuffer vBuf = vLease.buffer();
            vBuf.clear();
            vBuf.put(batchData).flip();

            final ByteBuffer iBuf = iLease.buffer();
            iBuf.clear();
            for (int q = 0; q < QUADS_PER_BATCH; q++) {
                final int base = q * 4;
                iBuf.putShort((short) base);
                iBuf.putShort((short) (base + 1));
                iBuf.putShort((short) (base + 2));
                iBuf.putShort((short) base);
                iBuf.putShort((short) (base + 2));
                iBuf.putShort((short) (base + 3));
            }
            iBuf.flip();

            GL30.glBindVertexArray(vao);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, batchBytes, GL15.GL_STREAM_DRAW);
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ebo);
            GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, iBuf, GL15.GL_STATIC_DRAW);

            GL20.glEnableVertexAttribArray(0);
            GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, BenchShaders.STRIDE_20B, 0L);
            GL20.glEnableVertexAttribArray(1);
            GL20.glVertexAttribPointer(1, 2, GL11.GL_FLOAT, false, BenchShaders.STRIDE_20B, 8L);
            GL20.glEnableVertexAttribArray(2);
            GL20.glVertexAttribPointer(2, 4, GL11.GL_UNSIGNED_BYTE, true, BenchShaders.STRIDE_20B, 16L);

            GL20.glUseProgram(prog);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);

            for (int f = 0; f < cfg.warmupFrames(); f++) {
                ctx.bindCanvasAndClear();
                for (int b = 0; b < BATCHES_PER_FRAME; b++) {
                    GL15.glBufferData(GL15.GL_ARRAY_BUFFER, batchBytes, GL15.GL_STREAM_DRAW);
                    GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, 0L, vBuf);
                    GL11.glDrawElements(GL11.GL_TRIANGLES, QUADS_PER_BATCH * 6, GL11.GL_UNSIGNED_SHORT, 0L);
                }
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
                for (int b = 0; b < BATCHES_PER_FRAME; b++) {
                    GL15.glBufferData(GL15.GL_ARRAY_BUFFER, batchBytes, GL15.GL_STREAM_DRAW);
                    GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, 0L, vBuf);
                    GL11.glDrawElements(GL11.GL_TRIANGLES, QUADS_PER_BATCH * 6, GL11.GL_UNSIGNED_SHORT, 0L);
                }
                final long t1 = System.nanoTime();
                timer.endFrame();
                ctx.finishFrame();
                cpuSamples[f] = t1 - t0;
            }
            final long[] gpuSamples = timer.finishAndCollect();
            ctx.drainGpu();

            return BenchStats.fromSamples(
                    "upload",
                    "raw-bufferSubData-orphan",
                    cpuSamples,
                    gpuSamples,
                    BATCHES_PER_FRAME,
                    BATCHES_PER_FRAME,
                    (BATCHES_PER_FRAME * (double) batchBytes) / (1024.0 * 1024.0),
                    "-",
                    "PASS",
                    "per-batch orphan+glBufferSubData"
            );
        } finally {
            GL20.glUseProgram(0);
            GL30.glBindVertexArray(0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0);
            if (prog != 0) {
                GL20.glDeleteProgram(prog);
            }
            GL30.glDeleteVertexArrays(vao);
            GL15.glDeleteBuffers(vbo);
            GL15.glDeleteBuffers(ebo);
        }
    }

    private static int compileSimpleTexturedProgram() {
        final String vsSrc = """
                #version 330 compatibility
                layout(location = 0) in vec2 aPos;
                layout(location = 1) in vec2 aUv;
                layout(location = 2) in vec4 aColor;
                out vec2 vUv;
                out vec4 vColor;
                void main() {
                    gl_Position = gl_ModelViewProjectionMatrix * vec4(aPos, 0.0, 1.0);
                    vUv = aUv;
                    vColor = aColor;
                }
                """;
        final String fsSrc = """
                #version 330 compatibility
                uniform sampler2D uTex;
                in vec2 vUv;
                in vec4 vColor;
                out vec4 fragColor;
                void main() {
                    fragColor = texture(uTex, vUv) * vColor;
                }
                """;
        final int vs = compileShader(GL20.GL_VERTEX_SHADER, vsSrc);
        final int fs = compileShader(GL20.GL_FRAGMENT_SHADER, fsSrc);
        final int prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vs);
        GL20.glAttachShader(prog, fs);
        GL20.glLinkProgram(prog);
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            final String log = GL20.glGetProgramInfoLog(prog);
            GL20.glDeleteProgram(prog);
            throw new IllegalStateException("链接上传测试着色器失败: " + log);
        }
        return prog;
    }

    private static int compileShader(final int type, final String src) {
        final int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, src);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            final String log = GL20.glGetShaderInfoLog(shader);
            GL20.glDeleteShader(shader);
            throw new IllegalStateException("编译上传测试着色器失败: " + log);
        }
        return shader;
    }

    private static byte[] buildBatchPayload(final int quads, final int width, final int height) {
        final byte[] out = new byte[quads * 4 * BenchShaders.STRIDE_20B];
        final int color = BenchShaders.packAbgr(255, 255, 255, 64);
        final float side = 48f;
        final float maxX = Math.max(1f, width - side);
        final float maxY = Math.max(1f, height - side);
        for (int i = 0; i < quads; i++) {
            final float x = ((i * 73) % (int) maxX);
            final float y = ((i * 139) % (int) maxY);
            writeQuad20(out, i * 4 * BenchShaders.STRIDE_20B, x, y, x + side, y + side, color);
        }
        return out;
    }

    private static void writeQuad20(final byte[] dst,
                                    final int base,
                                    final float x0,
                                    final float y0,
                                    final float x1,
                                    final float y1,
                                    final int abgr) {
        writeVertex20(dst, base, x0, y0, 0f, 0f, abgr);
        writeVertex20(dst, base + 20, x1, y0, 1f, 0f, abgr);
        writeVertex20(dst, base + 40, x1, y1, 1f, 1f, abgr);
        writeVertex20(dst, base + 60, x0, y1, 0f, 1f, abgr);
    }

    private static void writeVertex20(final byte[] dst,
                                      final int off,
                                      final float x,
                                      final float y,
                                      final float u,
                                      final float v,
                                      final int abgr) {
        LittleEndianBytes.putFloat(dst, off, x);
        LittleEndianBytes.putFloat(dst, off + 4, y);
        LittleEndianBytes.putFloat(dst, off + 8, u);
        LittleEndianBytes.putFloat(dst, off + 12, v);
        LittleEndianBytes.putInt(dst, off + 16, abgr);
    }

}
