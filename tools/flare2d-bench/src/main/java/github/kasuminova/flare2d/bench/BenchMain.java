package github.kasuminova.flare2d.bench;

import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.backend.LwjglNativeBufferAllocator;
import github.kasuminova.flare2d.host.FlareGlHost;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Flare2D 离线真实 OpenGL 基准工具入口。
 */
public final class BenchMain {

    private BenchMain() {
    }

    public static void main(final String[] args) throws IOException {
        final BenchConfig cfg = BenchConfig.parse(args);
        LwjglNativeBufferAllocator.install();

        final List<BenchStats> allResults = new ArrayList<>();
        String envLine;

        try (GlBenchContext ctx = GlBenchContext.create(cfg);
             GpuTimerRing timer = new GpuTimerRing(ctx.glCapabilities(), cfg.measureFrames())) {

            try (FlareGlHost probeHost = ctx.createHost(false, false)) {
                final GlCapabilitiesProfile profile = probeHost.capabilities();
                envLine = ctx.describeEnvironment(profile);
            }
            System.out.println("=== Flare2D Offline GL Benchmark ===");
            System.out.println(envLine);
            System.out.printf(Locale.ROOT,
                    "Config: suite=%s warmup=%d frames=%d draws/f=%d overdraw=%dx swap=%s noPersistent=%s ringMb=%s gpuTimer=%s%n%n",
                    cfg.suite(), cfg.warmupFrames(), cfg.measureFrames(), cfg.drawsPerFrame(),
                    cfg.overdrawFactor(), cfg.swapPerFrame(), cfg.disablePersistent(),
                    cfg.ringBufferMb() > 0 ? cfg.ringBufferMb() + "MiB" : "default(24MiB)",
                    timer.isSupported());

            if (cfg.includesSuite("multitex")) {
                final List<BenchStats> rows = MultiTexMatrixSuite.run(ctx, timer, cfg);
                allResults.addAll(rows);
                printTable("Suite 1: Multi-Texture & Combat Mix Matrix", rows);
            }
            if (cfg.includesSuite("upload")) {
                final List<BenchStats> rows = UploadModeSuite.run(ctx, timer, cfg);
                allResults.addAll(rows);
                printTable("Suite 2: Streaming Buffer Upload & 120-Frame Integrity Matrix", rows);
            }
            if (cfg.includesSuite("legacy")) {
                final List<BenchStats> rows = LegacyPathSuite.run(ctx, timer, cfg);
                allResults.addAll(rows);
                printTable("Suite 3: Legacy Fixed-Function Path & Domain Switch Matrix", rows);
            }
            if (cfg.includesSuite("prices")) {
                final List<BenchStats> rows = GlCostTableSuite.run(ctx, timer, cfg);
                allResults.addAll(rows);
                printTable("Suite 4: GL Driver Per-Call Cost Table (2000 calls/round)", rows);
            }
        }

        final Path jsonOutput = cfg.jsonOutput();
        if (jsonOutput != null) {
            writeJson(jsonOutput, envLine, cfg, allResults);
            System.out.println("JSON 报告已写入: " + jsonOutput.toAbsolutePath());
        }
    }

    private static void printTable(final String title, final List<BenchStats> rows) {
        System.out.println("--- " + title + " ---");
        System.out.printf(Locale.ROOT,
                "%-32s %8s %8s %8s %8s %8s %7s %6s %7s %-10s %s%n",
                "Case", "CPU avg", "CPU P95", "GPU avg", "GPU P95", "us/b", "Batches", "Ratio", "UpMB/f", "Verify", "Breaks / Note");
        System.out.println("-".repeat(138));
        for (final BenchStats r : rows) {
            final String details = (!"-".equals(r.breaksSummary()) && !r.breaksSummary().isEmpty())
                    ? r.breaksSummary() + " | " + r.note()
                    : r.note();
            System.out.printf(Locale.ROOT,
                    "%-32s %7.2fms %7.2fms %8s %8s %7.2f %7.0f %5.2fx %6.2fM %-10s %s%n",
                    r.caseName(),
                    r.cpuAvgMs(),
                    r.cpuP95Ms(),
                    formatMs(r.gpuAvgMs()),
                    formatMs(r.gpuP95Ms()),
                    Double.isNaN(r.cpuUsPerBatch()) ? 0.0 : r.cpuUsPerBatch(),
                    r.batchesPerFrame(),
                    r.batchRatio(),
                    r.uploadMbPerFrame(),
                    r.verifyStatus(),
                    details);
        }
        System.out.println();
    }

    private static String formatMs(final double ms) {
        return Double.isNaN(ms) ? "N/A" : String.format(Locale.ROOT, "%6.2fms", ms);
    }

    private static void writeJson(final Path output,
                                  final String envLine,
                                  final BenchConfig cfg,
                                  final List<BenchStats> rows)
            throws IOException {
        final Path parent = output.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        final StringBuilder sb = new StringBuilder(4096);
        sb.append("{\n");
        sb.append("  \"environment\": \"").append(escapeJson(envLine)).append("\",\n");
        sb.append("  \"config\": {\"width\": ").append(cfg.width())
                .append(", \"height\": ").append(cfg.height())
                .append(", \"warmup\": ").append(cfg.warmupFrames())
                .append(", \"frames\": ").append(cfg.measureFrames())
                .append(", \"drawsPerFrame\": ").append(cfg.drawsPerFrame())
                .append(", \"overdraw\": ").append(cfg.overdrawFactor())
                .append(", \"disablePersistent\": ").append(cfg.disablePersistent())
                .append(", \"ringBufferMb\": ").append(cfg.ringBufferMb())
                .append("},\n");
        sb.append("  \"results\": [\n");
        for (int i = 0; i < rows.size(); i++) {
            final BenchStats r = rows.get(i);
            sb.append("    {")
                    .append("\"suite\":\"").append(escapeJson(r.suite())).append("\",")
                    .append("\"case\":\"").append(escapeJson(r.caseName())).append("\",")
                    .append("\"frames\":").append(r.frames()).append(",")
                    .append("\"cpuAvgMs\":").append(fmtNum(r.cpuAvgMs())).append(",")
                    .append("\"cpuP50Ms\":").append(fmtNum(r.cpuP50Ms())).append(",")
                    .append("\"cpuP95Ms\":").append(fmtNum(r.cpuP95Ms())).append(",")
                    .append("\"gpuAvgMs\":").append(fmtNum(r.gpuAvgMs())).append(",")
                    .append("\"gpuP50Ms\":").append(fmtNum(r.gpuP50Ms())).append(",")
                    .append("\"gpuP95Ms\":").append(fmtNum(r.gpuP95Ms())).append(",")
                    .append("\"cpuUsPerBatch\":").append(fmtNum(r.cpuUsPerBatch())).append(",")
                    .append("\"drawsPerFrame\":").append(fmtNum(r.drawsPerFrame())).append(",")
                    .append("\"batchesPerFrame\":").append(fmtNum(r.batchesPerFrame())).append(",")
                    .append("\"batchRatio\":").append(fmtNum(r.batchRatio())).append(",")
                    .append("\"uploadMbPerFrame\":").append(fmtNum(r.uploadMbPerFrame())).append(",")
                    .append("\"breaks\":\"").append(escapeJson(r.breaksSummary())).append("\",")
                    .append("\"verify\":\"").append(escapeJson(r.verifyStatus())).append("\",")
                    .append("\"note\":\"").append(escapeJson(r.note())).append("\"")
                    .append("}");
            if (i + 1 < rows.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ]\n}\n");
        Files.writeString(output, sb.toString(), StandardCharsets.UTF_8);
    }

    private static String fmtNum(final double v) {
        return Double.isNaN(v) || Double.isInfinite(v) ? "null" : String.format(Locale.ROOT, "%.4f", v);
    }

    private static String escapeJson(final String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }

}
