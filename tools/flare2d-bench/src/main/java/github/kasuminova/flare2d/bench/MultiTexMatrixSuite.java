package github.kasuminova.flare2d.bench;

import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.host.FlareReplayStatsSnapshot;
import github.kasuminova.flare2d.host.ReplaySession;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.util.buffer.LittleEndianBytes;

import java.util.ArrayList;
import java.util.List;

/**
 * 多纹理槽位（单纹理 20B / 4 槽 / 8 槽 / 16 槽 / Tier 2A）与真实战斗混合断批矩阵。
 */
public final class MultiTexMatrixSuite {

    private static final int TEXTURE_COUNT      = 32;
    private static final int TEXTURE_SIZE       = 256;
    private static final int SEGMENTS_PER_FRAME = 64;

    private MultiTexMatrixSuite() {
    }

    public static List<BenchStats> run(final GlBenchContext ctx, final GpuTimerRing timer, final BenchConfig cfg) {
        final List<BenchStats> results = new ArrayList<>();
        final int[] textures = BenchShaders.createTexturePool(TEXTURE_COUNT, TEXTURE_SIZE);
        try {
            final float quadSide = computeQuadSide(ctx.width(), ctx.height(), cfg.drawsPerFrame(), cfg.overdrawFactor());

            // 场景 A：连续纹理绘制（无管线/状态穿插，测试多纹理合批上限与着色器填充率代价）
            results.add(runCase(ctx, timer, cfg, textures, quadSide, "pure-tex/single-20B-T1", 1, false, false));
            results.add(runCase(ctx, timer, cfg, textures, quadSide, "pure-tex/multi-4slot-24B-T1", 4, false, false));
            results.add(runCase(ctx, timer, cfg, textures, quadSide, "pure-tex/multi-8slot-24B-T1", 8, false, false));
            results.add(runCase(ctx, timer, cfg, textures, quadSide, "pure-tex/multi-16slot-24B-T1", 16, false, false));
            results.add(runCase(ctx, timer, cfg, textures, quadSide, "pure-tex/multi-16slot-24B-T2A", 16, true, false));

            // 场景 B：模拟真实 102 模组战斗的混合断批比例（约 34% pipeline 切换、15% blend 切换、38% 纹理切换）
            results.add(runCase(ctx, timer, cfg, textures, quadSide, "combat-mix/single-20B-T1", 1, false, true));
            results.add(runCase(ctx, timer, cfg, textures, quadSide, "combat-mix/multi-4slot-24B-T1", 4, false, true));
            results.add(runCase(ctx, timer, cfg, textures, quadSide, "combat-mix/multi-8slot-24B-T1", 8, false, true));
            results.add(runCase(ctx, timer, cfg, textures, quadSide, "combat-mix/multi-16slot-24B-T1", 16, false, true));
            results.add(runCase(ctx, timer, cfg, textures, quadSide, "combat-mix/multi-16slot-24B-T2A", 16, true, true));
        } finally {
            BenchShaders.deleteTextures(textures);
        }
        return results;
    }

    private static BenchStats runCase(final GlBenchContext ctx,
                                      final GpuTimerRing timer,
                                      final BenchConfig cfg,
                                      final int[] textures,
                                      final float quadSide,
                                      final String caseName,
                                      final int slots,
                                      final boolean tier2Fallback,
                                      final boolean combatMix) {
        try (FlareGlHost host = ctx.createHost(cfg.disablePersistent(), tier2Fallback)) {
            final RenderPipeline texPipe = slots == 1
                    ? BenchShaders.registerSingleTextured(host, "bench-tex-single")
                    : BenchShaders.registerMultiTextured(host, "bench-tex-multi-" + slots, slots);
            final RenderPipeline solidPipe = BenchShaders.registerSolid(host, "bench-solid");

            final int texStride = slots == 1 ? BenchShaders.STRIDE_20B : BenchShaders.STRIDE_24B;
            final DrawPlan plan = buildDrawPlan(cfg.drawsPerFrame(), textures, ctx.width(), ctx.height(), quadSide, texStride, combatMix);

            final List<CommandEncoder> encoders = new ArrayList<>(SEGMENTS_PER_FRAME);
            for (int i = 0; i < SEGMENTS_PER_FRAME; i++) {
                encoders.add(host.createEncoder());
            }

            final ReplaySession session = host.replaySession();
            final List<CommandSegment> frameSegments = new ArrayList<>(SEGMENTS_PER_FRAME);

            // 预热
            for (int f = 0; f < cfg.warmupFrames(); f++) {
                encodePlan(plan, encoders, frameSegments, texPipe, solidPipe);
                ctx.bindCanvasAndClear();
                session.executeSegments(frameSegments);
                session.ensureLegacy();
                session.resetSubmissionStats();
                ctx.finishFrame();
                resetEncoders(encoders);
            }
            ctx.drainGpu();

            // 正式采样
            final int totalFrames = cfg.measureFrames();
            final long[] cpuSamples = new long[totalFrames];
            timer.reset(totalFrames);

            long sumDraws = 0L;
            long sumBatches = 0L;
            long sumUploadBytes = 0L;
            long sumBreakPipe = 0L;
            long sumBreakState = 0L;
            long sumBreakTex = 0L;
            long sumBreakCap = 0L;
            long sumBreakLegacy = 0L;

            for (int f = 0; f < totalFrames; f++) {
                encodePlan(plan, encoders, frameSegments, texPipe, solidPipe);
                ctx.bindCanvasAndClear();

                timer.beginFrame();
                final long t0 = System.nanoTime();
                session.executeSegments(frameSegments);
                session.ensureLegacy();
                final long t1 = System.nanoTime();
                timer.endFrame();

                ctx.finishFrame();
                cpuSamples[f] = t1 - t0;

                final FlareReplayStatsSnapshot snap = session.drainSubmissionStats();
                sumDraws += snap.draws();
                sumBatches += snap.batches();
                sumUploadBytes += snap.uploadedBytes();
                sumBreakPipe += snap.breakPipeline();
                sumBreakState += snap.breakState();
                sumBreakTex += snap.breakTexture();
                sumBreakCap += snap.breakCapacity();
                sumBreakLegacy += snap.breakLegacy();

                resetEncoders(encoders);
            }
            final long[] gpuSamples = timer.finishAndCollect();
            ctx.drainGpu();

            final String verify = verifyTextureSlots(ctx, host, texPipe, textures, texStride);
            final String breaks = formatAverageBreaks(
                    totalFrames, sumBreakPipe, sumBreakState, sumBreakTex, sumBreakCap, sumBreakLegacy
            );
            final String note = String.format(
                    "quad=%.0fpx overdraw=%dx tier=%s persist=%s",
                    quadSide,
                    cfg.overdrawFactor(),
                    host.activeTierLabel(),
                    host.streamingBuffer().isPersistent()
            );
            return BenchStats.fromSamples(
                    "multitex",
                    caseName,
                    cpuSamples,
                    gpuSamples,
                    (double) sumDraws / totalFrames,
                    (double) sumBatches / totalFrames,
                    (sumUploadBytes / (1024.0 * 1024.0)) / totalFrames,
                    breaks,
                    verify,
                    note
            );
        }
    }

    private static String verifyTextureSlots(final GlBenchContext ctx,
                                             final FlareGlHost host,
                                             final RenderPipeline texPipe,
                                             final int[] textures,
                                             final int stride) {
        final int checkCount = Math.min(20, textures.length);
        final int cellSize = 16;
        final CommandEncoder enc = host.createEncoder();
        final byte[] quad = new byte[stride * 4];
        final int white = BenchShaders.packAbgr(255, 255, 255, 255);

        ctx.bindCanvasAndClear();
        for (int i = 0; i < checkCount; i++) {
            final float x0 = i * cellSize;
            final float y0 = 16f;
            writeTexturedQuad(quad, 0, stride, x0, y0, x0 + cellSize, y0 + cellSize, white);
            enc.drawQuads(texPipe, BlendMode.DISABLED, textures[i], quad, 0, quad.length, 1);
        }
        final CommandSegment seg = enc.seal();
        host.replaySession().executeSegment(seg);
        host.replaySession().ensureLegacy();
        host.replaySession().resetSubmissionStats();
        ctx.drainGpu();

        for (int i = 0; i < checkCount; i++) {
            final int actual = ctx.readRgbaPixel(i * cellSize + cellSize / 2, 16 + cellSize / 2);
            final int expected = BenchShaders.expectedTextureRgba(i);
            if (!rgbaClose(actual, expected, 2)) {
                return String.format("FAIL(tex#%d exp=0x%08X got=0x%08X)", i, expected, actual);
            }
        }
        return "PASS";
    }

    private static boolean rgbaClose(final int a, final int b, final int tol) {
        return Math.abs(((a >>> 24) & 0xFF) - ((b >>> 24) & 0xFF)) <= tol
                && Math.abs(((a >>> 16) & 0xFF) - ((b >>> 16) & 0xFF)) <= tol
                && Math.abs(((a >>> 8) & 0xFF) - ((b >>> 8) & 0xFF)) <= tol
                && Math.abs((a & 0xFF) - (b & 0xFF)) <= tol;
    }

    private static void encodePlan(final DrawPlan plan,
                                   final List<CommandEncoder> encoders,
                                   final List<CommandSegment> outSegments,
                                   final RenderPipeline texPipe,
                                   final RenderPipeline solidPipe) {
        outSegments.clear();
        final int count = plan.drawCount;
        final int perSeg = Math.max(1, (count + encoders.size() - 1) / encoders.size());
        int segIdx = 0;
        CommandEncoder enc = encoders.get(0);
        int inSeg = 0;

        for (int i = 0; i < count; i++) {
            if (inSeg >= perSeg && segIdx + 1 < encoders.size()) {
                outSegments.add(enc.seal());
                segIdx++;
                enc = encoders.get(segIdx);
                inSeg = 0;
            }
            final BlendMode blend = plan.additive[i] ? BlendMode.ADDITIVE : BlendMode.ALPHA;
            if (plan.isSolid[i]) {
                enc.drawQuads(solidPipe, blend, 0, plan.solidVertices, plan.byteOffset[i], plan.solidQuadBytes, 1);
            } else {
                enc.drawQuads(texPipe, blend, plan.textureIds[i], plan.texVertices, plan.byteOffset[i], plan.texQuadBytes, 1);
            }
            inSeg++;
        }
        outSegments.add(enc.seal());
    }

    private static void resetEncoders(final List<CommandEncoder> encoders) {
        for (final CommandEncoder encoder : encoders) {
            encoder.reset();
        }
    }

    private static float computeQuadSide(final int width, final int height, final int drawsPerFrame, final int overdraw) {
        final double totalArea = (double) width * height * overdraw;
        final double perQuadArea = totalArea / Math.max(1, drawsPerFrame);
        return (float) Math.max(8.0, Math.min(Math.min(width, height) * 0.6, Math.sqrt(perQuadArea)));
    }

    private static DrawPlan buildDrawPlan(final int drawsPerFrame,
                                          final int[] textures,
                                          final int width,
                                          final int height,
                                          final float quadSide,
                                          final int texStride,
                                          final boolean combatMix) {
        final int texQuadBytes = texStride * 4;
        final int solidQuadBytes = BenchShaders.STRIDE_SOLID_12B * 4;
        final byte[] texVertices = new byte[drawsPerFrame * texQuadBytes];
        final byte[] solidVertices = new byte[drawsPerFrame * solidQuadBytes];
        final boolean[] isSolid = new boolean[drawsPerFrame];
        final boolean[] additive = new boolean[drawsPerFrame];
        final int[] textureIds = new int[drawsPerFrame];
        final int[] byteOffset = new int[drawsPerFrame];

        final int color = BenchShaders.packAbgr(255, 255, 255, 96);
        final float maxX = Math.max(1f, width - quadSide);
        final float maxY = Math.max(1f, height - quadSide);

        int texCursor = 0;
        int solidCursor = 0;
        int state = 0x5A17_9C31;
        for (int i = 0; i < drawsPerFrame; i++) {
            state ^= state << 13;
            state ^= state >>> 17;
            state ^= state << 5;
            final float rx = ((state & 0xFFFF) / 65535.0f) * maxX;
            final float ry = (((state >>> 16) & 0xFFFF) / 65535.0f) * maxY;

            // 模拟战斗真实断批节奏（每 6 个条目含 4 个纹理绘制 + 2 个纯色绘制，约 1266 次/帧 pipe 断批与 600 次/帧 blend 断批）
            final int phase = i % 6;
            final boolean solid = combatMix && (phase >= 4);
            final boolean add = combatMix && ((i / 6) % 2 == 1);
            isSolid[i] = solid;
            additive[i] = add;

            if (solid) {
                byteOffset[i] = solidCursor;
                writeSolidQuad(solidVertices, solidCursor, rx, ry, rx + quadSide, ry + quadSide, color);
                solidCursor += solidQuadBytes;
            } else {
                // 在 32 张纹理间切换，模拟舰船/武器/粒子贴图高频切纹理
                final int texIndex = (i + ((state >>> 8) & 0x7)) % textures.length;
                textureIds[i] = textures[texIndex];
                byteOffset[i] = texCursor;
                writeTexturedQuad(texVertices, texCursor, texStride, rx, ry, rx + quadSide, ry + quadSide, color);
                texCursor += texQuadBytes;
            }
        }
        return new DrawPlan(drawsPerFrame, texVertices, solidVertices, texQuadBytes, solidQuadBytes, isSolid, additive, textureIds, byteOffset);
    }

    private static void writeTexturedQuad(final byte[] dst,
                                          final int base,
                                          final int stride,
                                          final float x0,
                                          final float y0,
                                          final float x1,
                                          final float y1,
                                          final int abgr) {
        writeTexturedVertex(dst, base, stride, x0, y0, 0f, 0f, abgr);
        writeTexturedVertex(dst, base + stride, stride, x1, y0, 1f, 0f, abgr);
        writeTexturedVertex(dst, base + stride * 2, stride, x1, y1, 1f, 1f, abgr);
        writeTexturedVertex(dst, base + stride * 3, stride, x0, y1, 0f, 1f, abgr);
    }

    private static void writeTexturedVertex(final byte[] dst,
                                            final int off,
                                            final int stride,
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
        if (stride == BenchShaders.STRIDE_24B) {
            LittleEndianBytes.putFloat(dst, off + 20, 0.0f);
        }
    }

    private static void writeSolidQuad(final byte[] dst,
                                       final int base,
                                       final float x0,
                                       final float y0,
                                       final float x1,
                                       final float y1,
                                       final int abgr) {
        writeSolidVertex(dst, base, x0, y0, abgr);
        writeSolidVertex(dst, base + 12, x1, y0, abgr);
        writeSolidVertex(dst, base + 24, x1, y1, abgr);
        writeSolidVertex(dst, base + 36, x0, y1, abgr);
    }

    private static void writeSolidVertex(final byte[] dst, final int off, final float x, final float y, final int abgr) {
        LittleEndianBytes.putFloat(dst, off, x);
        LittleEndianBytes.putFloat(dst, off + 4, y);
        LittleEndianBytes.putInt(dst, off + 8, abgr);
    }

    private static String formatAverageBreaks(final int frames,
                                              final long pipe,
                                              final long state,
                                              final long tex,
                                              final long cap,
                                              final long legacy) {
        final StringBuilder sb = new StringBuilder(64);
        appendAvg(sb, "tex", tex, frames);
        appendAvg(sb, "pipe", pipe, frames);
        appendAvg(sb, "state", state, frames);
        appendAvg(sb, "cap", cap, frames);
        appendAvg(sb, "leg", legacy, frames);
        return sb.isEmpty() ? "-" : sb.toString();
    }

    private static void appendAvg(final StringBuilder sb, final String key, final long total, final int frames) {
        if (total <= 0L) {
            return;
        }
        if (!sb.isEmpty()) {
            sb.append(' ');
        }
        sb.append(key).append('=').append(Math.round((double) total / frames));
    }

    private record DrawPlan(
            int drawCount,
            byte[] texVertices,
            byte[] solidVertices,
            int texQuadBytes,
            int solidQuadBytes,
            boolean[] isSolid,
            boolean[] additive,
            int[] textureIds,
            int[] byteOffset
    ) {
    }

}
