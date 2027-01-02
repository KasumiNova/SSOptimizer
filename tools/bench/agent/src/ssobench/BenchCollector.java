package ssobench;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Locale;

/**
 * 原版与 FastRender 基准采样收集器，输出与 SSO BenchmarkDriver 相同格式的事件与帧时间统计。
 */
public final class BenchCollector {

    private static final int INITIAL_FRAME_CAPACITY = 16_384;

    private static final boolean ENABLED        = Boolean.parseBoolean(System.getProperty("bench.enabled", "false"));
    private static final String  MISSION_ID     = System.getProperty("bench.mission", "gl_benchmark").trim();
    private static final int     DURATION_SEC   = parseInt("bench.durationSec", 80);
    private static final int     WARMUP_SEC     = parseInt("bench.warmupSec", 20);
    private static final boolean STARTUP_ONLY   = Boolean.parseBoolean(System.getProperty("bench.startupOnly", "false"));
    private static final boolean EXIT_WHEN_DONE = Boolean.parseBoolean(System.getProperty("bench.exit", "true"));
    private static final String  RESOLUTION     = System.getProperty("bench.res", "1920x1080").trim();
    private static final boolean FULLSCREEN     = Boolean.parseBoolean(System.getProperty("bench.fullscreen", "false"));
    private static final boolean SOUND          = Boolean.parseBoolean(System.getProperty("bench.sound", "false"));
    private static final Path    OUTPUT_DIR     = resolveOutputDir();

    private static volatile boolean titleReadyRecorded;
    private static volatile boolean missionLaunched;
    private static volatile long    lastMissingLogMs;

    private static boolean  combatActive;
    private static boolean  measureActive;
    private static long     combatStartNs;
    private static long     measureStartNs;
    private static long     lastFrameNs;
    private static long     totalFrames;
    private static double[] measuredFrameTimesMs = new double[INITIAL_FRAME_CAPACITY];
    private static int      measuredFrameCount;

    private BenchCollector() {
    }

    public static boolean isEnabled() {
        return ENABLED;
    }

    public static boolean shouldDirectStart(final String configuredResolution) {
        if (!ENABLED) {
            return false;
        }
        return parseResolution(configuredResolution) != null;
    }

    public static boolean startFullscreen() {
        return FULLSCREEN;
    }

    public static boolean startSound() {
        return SOUND;
    }

    public static String startWidth(final String configuredResolution) {
        final String[] parts = parseResolution(configuredResolution);
        return parts != null ? parts[0] : "1920";
    }

    public static String startHeight(final String configuredResolution) {
        final String[] parts = parseResolution(configuredResolution);
        return parts != null ? parts[1] : "1080";
    }

    /**
     * 在主菜单帧尾调用。返回需要启动的任务 ID，若不需要启动（未启用、仅启动模式或已启动）则返回 {@code null}。
     */
    public static String pollMissionToLaunch() {
        if (!ENABLED || missionLaunched) {
            return null;
        }
        if (!titleReadyRecorded) {
            titleReadyRecorded = true;
            emitEvent("TITLE_READY", System.currentTimeMillis(), System.nanoTime());
            if (STARTUP_ONLY) {
                missionLaunched = true;
                writeSummary(0.0, 0.0, true);
                System.out.println("[BenchAgent] startup-only benchmark completed");
                if (EXIT_WHEN_DONE) {
                    System.exit(0);
                }
                return null;
            }
        }
        return MISSION_ID;
    }

    public static void markMissionLaunched() {
        missionLaunched = true;
        System.out.println("[BenchAgent] launched mission: " + MISSION_ID
                + " duration=" + DURATION_SEC + "s warmup=" + WARMUP_SEC + "s"
                + " output=" + OUTPUT_DIR.toAbsolutePath());
    }

    public static void reportMissionMissing(final int availableCount) {
        final long now = System.currentTimeMillis();
        if (now - lastMissingLogMs > 10_000L) {
            lastMissingLogMs = now;
            System.err.println("[BenchAgent] mission not found in SpecStore: " + MISSION_ID
                    + " (available=" + availableCount + ")");
        }
    }

    public static void onCombatFrameEnd() {
        if (!ENABLED || !missionLaunched || STARTUP_ONLY) {
            return;
        }
        final long nowMs = System.currentTimeMillis();
        final long nowNs = System.nanoTime();
        if (!combatActive) {
            combatActive = true;
            combatStartNs = nowNs;
            lastFrameNs = nowNs;
            emitEvent("COMBAT_ENTER", nowMs, nowNs);
            System.out.println("[BenchAgent] combat entered, sampling for " + DURATION_SEC + "s");
            return;
        }

        totalFrames++;
        final double dtMs = (nowNs - lastFrameNs) / 1_000_000.0;
        lastFrameNs = nowNs;

        final double elapsedSec = (nowNs - combatStartNs) / 1_000_000_000.0;
        if (!measureActive && elapsedSec >= WARMUP_SEC) {
            measureActive = true;
            measureStartNs = nowNs;
            emitEvent("COMBAT_MEASURE_START", nowMs, nowNs);
        } else if (measureActive) {
            if (measuredFrameCount == measuredFrameTimesMs.length) {
                measuredFrameTimesMs = Arrays.copyOf(measuredFrameTimesMs, measuredFrameTimesMs.length * 2);
            }
            measuredFrameTimesMs[measuredFrameCount++] = dtMs;
        }

        if (elapsedSec >= DURATION_SEC) {
            final double measuredSec = measureActive ? (nowNs - measureStartNs) / 1_000_000_000.0 : elapsedSec;
            emitEvent("COMBAT_END", nowMs, nowNs);
            writeFrameTimesCsv();
            writeSummary(elapsedSec, measuredSec, false);
            if (EXIT_WHEN_DONE) {
                System.exit(0);
            }
            resetState();
        }
    }

    private static void resetState() {
        titleReadyRecorded = false;
        missionLaunched = false;
        lastMissingLogMs = 0;
        combatActive = false;
        measureActive = false;
        combatStartNs = 0;
        measureStartNs = 0;
        lastFrameNs = 0;
        totalFrames = 0;
        measuredFrameCount = 0;
    }

    private static void emitEvent(final String event, final long wallMs, final long monoNs) {
        final long pid = ProcessHandle.current().pid();
        final String line = String.format(Locale.ROOT,
                "{\"event\":\"%s\",\"pid\":%d,\"wallMs\":%d,\"monoNs\":%d}",
                escapeJson(event), pid, wallMs, monoNs);
        System.out.println("[BENCH_EVENT] " + line);
        System.out.flush();
        try {
            Files.createDirectories(OUTPUT_DIR);
            Files.writeString(OUTPUT_DIR.resolve("events.jsonl"),
                    line + System.lineSeparator(),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println("[BenchAgent] failed to write event " + event + ": " + e);
        }
    }

    private static void writeFrameTimesCsv() {
        if (measuredFrameCount <= 0) {
            return;
        }
        try {
            Files.createDirectories(OUTPUT_DIR);
            try (BufferedWriter writer = Files.newBufferedWriter(
                    OUTPUT_DIR.resolve("frametimes.csv"), StandardCharsets.UTF_8)) {
                writer.write("frame,dt_ms\n");
                for (int i = 0; i < measuredFrameCount; i++) {
                    writer.write(String.format(Locale.ROOT, "%d,%.4f%n", i + 1, measuredFrameTimesMs[i]));
                }
            }
        } catch (IOException e) {
            System.err.println("[BenchAgent] failed to write frametimes.csv: " + e);
        }
    }

    private static void writeSummary(final double totalElapsedSec, final double measuredSec, final boolean startupOnly) {
        double avgFps = 0.0;
        double medianFps = 0.0;
        double p1LowFps = 0.0;
        double p01LowFps = 0.0;
        double avgFrameMs = 0.0;
        double p50Ms = 0.0;
        double p95Ms = 0.0;
        double p99Ms = 0.0;
        double maxMs = 0.0;

        if (!startupOnly && measuredFrameCount > 0 && measuredSec > 0.0) {
            final double[] sorted = Arrays.copyOf(measuredFrameTimesMs, measuredFrameCount);
            Arrays.sort(sorted);
            double sum = 0.0;
            for (double v : sorted) {
                sum += v;
            }
            avgFrameMs = sum / measuredFrameCount;
            avgFps = measuredFrameCount / measuredSec;
            p50Ms = percentile(sorted, 0.50);
            p95Ms = percentile(sorted, 0.95);
            p99Ms = percentile(sorted, 0.99);
            maxMs = sorted[measuredFrameCount - 1];
            medianFps = p50Ms > 0.0 ? 1000.0 / p50Ms : 0.0;
            p1LowFps = tailLowFps(sorted, 0.01);
            p01LowFps = tailLowFps(sorted, 0.001);
        }

        final String json = String.format(Locale.ROOT,
                "{\n"
                        + "  \"mission\": \"%s\",\n"
                        + "  \"startupOnly\": %s,\n"
                        + "  \"pid\": %d,\n"
                        + "  \"durationSec\": %.3f,\n"
                        + "  \"warmupSec\": %d,\n"
                        + "  \"measuredSec\": %.3f,\n"
                        + "  \"totalFrames\": %d,\n"
                        + "  \"frames\": %d,\n"
                        + "  \"avgFps\": %.2f,\n"
                        + "  \"medianFps\": %.2f,\n"
                        + "  \"p1LowFps\": %.2f,\n"
                        + "  \"p01LowFps\": %.2f,\n"
                        + "  \"avgFrameMs\": %.3f,\n"
                        + "  \"p50FrameMs\": %.3f,\n"
                        + "  \"p95FrameMs\": %.3f,\n"
                        + "  \"p99FrameMs\": %.3f,\n"
                        + "  \"maxFrameMs\": %.3f\n"
                        + "}\n",
                escapeJson(MISSION_ID), startupOnly, ProcessHandle.current().pid(),
                totalElapsedSec, WARMUP_SEC, measuredSec, totalFrames, measuredFrameCount,
                avgFps, medianFps, p1LowFps, p01LowFps, avgFrameMs, p50Ms, p95Ms, p99Ms, maxMs);

        try {
            Files.createDirectories(OUTPUT_DIR);
            Files.writeString(OUTPUT_DIR.resolve("bench-summary.json"), json, StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("[BenchAgent] failed to write bench-summary.json: " + e);
        }
    }

    private static String escapeJson(final String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        final StringBuilder escaped = new StringBuilder(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            switch (c) {
                case '\\' -> escaped.append("\\\\");
                case '"' -> escaped.append("\\\"");
                case '\b' -> escaped.append("\\b");
                case '\f' -> escaped.append("\\f");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (c < 0x20) {
                        escaped.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        escaped.append(c);
                    }
                }
            }
        }
        return escaped.toString();
    }

    private static double percentile(final double[] sorted, final double p) {
        final int idx = Math.min(sorted.length - 1, Math.max(0, (int) Math.ceil(sorted.length * p) - 1));
        return sorted[idx];
    }

    private static double tailLowFps(final double[] sorted, final double fraction) {
        final int tailCount = Math.max(1, (int) Math.ceil(sorted.length * fraction));
        double sumMs = 0.0;
        for (int i = sorted.length - tailCount; i < sorted.length; i++) {
            sumMs += sorted[i];
        }
        final double meanSlowMs = sumMs / tailCount;
        return meanSlowMs > 0.0 ? 1000.0 / meanSlowMs : 0.0;
    }

    private static String[] parseResolution(final String configuredResolution) {
        final String candidate = !RESOLUTION.isEmpty() ? RESOLUTION : configuredResolution;
        if (candidate == null || candidate.isBlank()) {
            return null;
        }
        final String[] parts = candidate.toLowerCase(Locale.ROOT).split("x", 2);
        if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            return null;
        }
        return new String[] {parts[0].trim(), parts[1].trim()};
    }

    private static Path resolveOutputDir() {
        final String explicit = System.getProperty("bench.outputDir", "").trim();
        return explicit.isEmpty()
                ? Path.of(System.getProperty("user.dir", "."), "bench-output")
                : Path.of(explicit);
    }

    private static int parseInt(final String prop, final int defaultValue) {
        final String value = System.getProperty(prop, "").trim();
        if (value.isEmpty()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            System.err.println("[BenchAgent] invalid integer for " + prop + "=" + value + ", using default " + defaultValue);
            return defaultValue;
        }
    }

}
