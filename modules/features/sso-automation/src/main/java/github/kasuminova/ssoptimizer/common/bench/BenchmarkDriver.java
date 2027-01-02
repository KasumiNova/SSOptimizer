package github.kasuminova.ssoptimizer.common.bench;

import com.fs.starfarer.loading.SpecStore;
import com.fs.starfarer.title.MissionDefinition;
import com.fs.starfarer.title.MissionSpec;
import com.fs.starfarer.title.TitleScreenState;
import github.kasuminova.ssoptimizer.common.profiler.SsoProfiler;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class BenchmarkDriver {

    private static final Logger LOGGER = Logger.getLogger(BenchmarkDriver.class);

    private static final int INITIAL_FRAME_CAPACITY = 16_384;

    private static volatile @Nullable BenchmarkConfig config;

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

    private static long    nextScreenshotMs;
    private static int     screenshotIndex;
    private static boolean profilerStarted;

    private static @Nullable BenchmarkProfiler profiler;

    private static final List<String> screenshots = new ArrayList<>();

    private BenchmarkDriver() {
    }

    public static boolean isEnabled() {
        return config().enabled();
    }

    public static void tryLaunchFromTitleScreen(final @Nullable Object titleScreenState) {
        final BenchmarkConfig cfg = config();
        if (!cfg.enabled() || missionLaunched) {
            return;
        }
        if (!(titleScreenState instanceof TitleScreenState title)) {
            return;
        }

        if (!titleReadyRecorded) {
            titleReadyRecorded = true;
            emitEvent(cfg, "TITLE_READY", System.currentTimeMillis(), System.nanoTime());
            if (cfg.startupOnly()) {
                missionLaunched = true;
                writeSummary(cfg, 0.0, FrameTimeStats.EMPTY, true);
                LOGGER.info("[SSO-Bench] startup-only benchmark completed");
                if (cfg.exitWhenDone()) {
                    exitBenchmarkProcess();
                }
                return;
            }
        }

        for (MissionSpec spec : SpecStore.getMissionSpecs()) {
            if (!cfg.missionId().equals(spec.getId())) {
                continue;
            }
            title.missionAccepted(new MissionDefinition(spec));
            missionLaunched = true;
            LOGGER.info("[SSO-Bench] launched mission: " + cfg.missionId()
                    + " duration=" + cfg.durationSec() + "s warmup=" + cfg.warmupSec() + "s"
                    + " output=" + cfg.outputDir().toAbsolutePath());
            return;
        }

        final long now = System.currentTimeMillis();
        if (now - lastMissingLogMs > 10_000L) {
            lastMissingLogMs = now;
            LOGGER.warn("[SSO-Bench] mission not found in SpecStore: " + cfg.missionId()
                    + " (available: " + SpecStore.getMissionSpecs().size() + ")");
        }
    }

    public static void onCombatFrameEnd() {
        final BenchmarkConfig cfg = config();
        if (!cfg.enabled() || !missionLaunched || cfg.startupOnly()) {
            return;
        }

        final long nowMs = System.currentTimeMillis();
        final long nowNs = System.nanoTime();
        if (!combatActive) {
            combatActive = true;
            combatStartNs = nowNs;
            lastFrameNs = nowNs;
            nextScreenshotMs = nowMs;
            emitEvent(cfg, "COMBAT_ENTER", nowMs, nowNs);
            if (cfg.profilerEnabled() && cfg.durationSec() > cfg.warmupSec()) {
                profiler = BenchmarkProfiler.create(cfg.outputDir());
            }
            LOGGER.info("[SSO-Bench] combat entered, sampling for " + cfg.durationSec() + "s");
            return;
        }

        totalFrames++;
        final double dtMs = (nowNs - lastFrameNs) / 1_000_000.0;
        lastFrameNs = nowNs;

        if (cfg.screenshotIntervalSec() > 0 && nowMs >= nextScreenshotMs) {
            nextScreenshotMs = nowMs + cfg.screenshotIntervalSec() * 1000L;
            captureScreenshot(cfg);
        }

        final double elapsedSec = (nowNs - combatStartNs) / 1_000_000_000.0;
        if (!measureActive && elapsedSec >= cfg.warmupSec()) {
            measureActive = true;
            measureStartNs = nowNs;
            emitEvent(cfg, "COMBAT_MEASURE_START", nowMs, nowNs);
            if (VideoFrameRecorder.isEnabled()) {
                VideoFrameRecorder.startRecording();
            }
            final BenchmarkProfiler activeProfiler = profiler;
            if (!profilerStarted && activeProfiler != null) {
                profilerStarted = activeProfiler.start(cfg.profilerEvent());
            }
        } else if (measureActive) {
            recordFrameTime(dtMs);
        }

        if (elapsedSec >= cfg.durationSec()) {
            finish(cfg, nowMs, nowNs);
        }
    }

    private static void recordFrameTime(final double dtMs) {
        if (measuredFrameCount == measuredFrameTimesMs.length) {
            measuredFrameTimesMs = Arrays.copyOf(measuredFrameTimesMs, measuredFrameTimesMs.length * 2);
        }
        measuredFrameTimesMs[measuredFrameCount++] = dtMs;
    }

    private static void captureScreenshot(final BenchmarkConfig cfg) {
        screenshotIndex++;
        try {
            final Path path = cfg.outputDir().resolve("frames")
                    .resolve(String.format("frame-%03d.png", screenshotIndex));
            FramebufferCapture.captureToPng(path);
            screenshots.add(path.toAbsolutePath().toString());
            LOGGER.info("[SSO-Bench] screenshot captured: " + path.toAbsolutePath());
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[SSO-Bench] screenshot failed", e);
        }
    }

    private static void finish(final BenchmarkConfig cfg, final long nowMs, final long nowNs) {
        if (VideoFrameRecorder.isEnabled()) {
            VideoFrameRecorder.finishAndWait();
        }
        final BenchmarkProfiler activeProfiler = profiler;
        if (profilerStarted && activeProfiler != null) {
            activeProfiler.stopAndDump();
        }
        if (cfg.screenshotIntervalSec() > 0) {
            captureScreenshot(cfg);
        }

        final double totalElapsedSec = (nowNs - combatStartNs) / 1_000_000_000.0;
        final double measuredSec = measureActive ? (nowNs - measureStartNs) / 1_000_000_000.0 : totalElapsedSec;
        final FrameTimeStats stats = FrameTimeStats.compute(measuredFrameTimesMs, measuredFrameCount, measuredSec);

        emitEvent(cfg, "COMBAT_END", nowMs, nowNs);
        writeFrameTimesCsv(cfg);
        writeSummary(cfg, totalElapsedSec, stats, false);
        LOGGER.info(String.format(Locale.ROOT,
                "[SSO-Bench] completed: totalFrames=%d measuredFrames=%d avgFps=%.2f p1Low=%.2f p01Low=%.2f elapsed=%.1fs",
                totalFrames, stats.frameCount(), stats.avgFps(), stats.p1LowFps(), stats.p01LowFps(), totalElapsedSec));

        if (cfg.exitWhenDone()) {
            exitBenchmarkProcess();
        }
        resetState();
    }

    private static void exitBenchmarkProcess() {
        // 先完成视频封尾与 JFR 导出，避免 5 秒退出看门狗触发 halt(0) 截断 MP4 或录制文件。
        if (VideoFrameRecorder.isEnabled()) {
            VideoFrameRecorder.finishAndWait();
        }
        SsoProfiler.onExitGame();
        final Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(5_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            LOGGER.warn("[SSO-Bench] JVM shutdown exceeded 5s, halting process");
            Runtime.getRuntime().halt(0);
        }, "SSOptimizer-Bench-ExitWatchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        System.exit(0);
    }

    private static void emitEvent(final BenchmarkConfig cfg, final String event, final long wallMs, final long monoNs) {
        final long pid = ProcessHandle.current().pid();
        final String line = String.format(Locale.ROOT,
                "{\"event\":\"%s\",\"pid\":%d,\"wallMs\":%d,\"monoNs\":%d}",
                event, pid, wallMs, monoNs);
        LOGGER.info("[BENCH_EVENT] " + line);
        try {
            Files.createDirectories(cfg.outputDir());
            Files.writeString(cfg.outputDir().resolve("events.jsonl"),
                    line + System.lineSeparator(),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            LOGGER.warn("[SSO-Bench] failed to write event: " + event, e);
        }
    }

    private static void writeFrameTimesCsv(final BenchmarkConfig cfg) {
        if (measuredFrameCount <= 0) {
            return;
        }
        try {
            Files.createDirectories(cfg.outputDir());
            try (BufferedWriter writer = Files.newBufferedWriter(
                    cfg.outputDir().resolve("frametimes.csv"), StandardCharsets.UTF_8)) {
                writer.write("frame,dt_ms\n");
                for (int i = 0; i < measuredFrameCount; i++) {
                    writer.write(String.format(Locale.ROOT, "%d,%.4f%n", i + 1, measuredFrameTimesMs[i]));
                }
            }
        } catch (IOException e) {
            LOGGER.warn("[SSO-Bench] failed to write frametimes.csv", e);
        }
    }

    private static void writeSummary(final BenchmarkConfig cfg,
                                     final double totalElapsedSec,
                                     final FrameTimeStats stats,
                                     final boolean startupOnly) {
        final StringBuilder json = new StringBuilder("{\n");
        json.append("  \"mission\": \"").append(escapeJson(cfg.missionId())).append("\",\n");
        json.append("  \"startupOnly\": ").append(startupOnly).append(",\n");
        json.append("  \"pid\": ").append(ProcessHandle.current().pid()).append(",\n");
        json.append(String.format(Locale.ROOT, "  \"durationSec\": %.3f,\n", totalElapsedSec));
        json.append("  \"warmupSec\": ").append(cfg.warmupSec()).append(",\n");
        json.append(String.format(Locale.ROOT, "  \"measuredSec\": %.3f,\n", stats.totalSec()));
        json.append("  \"totalFrames\": ").append(totalFrames).append(",\n");
        json.append("  \"frames\": ").append(stats.frameCount()).append(",\n");
        json.append(String.format(Locale.ROOT, "  \"avgFps\": %.2f,\n", stats.avgFps()));
        json.append(String.format(Locale.ROOT, "  \"medianFps\": %.2f,\n", stats.medianFps()));
        json.append(String.format(Locale.ROOT, "  \"p1LowFps\": %.2f,\n", stats.p1LowFps()));
        json.append(String.format(Locale.ROOT, "  \"p01LowFps\": %.2f,\n", stats.p01LowFps()));
        json.append(String.format(Locale.ROOT, "  \"avgFrameMs\": %.3f,\n", stats.avgFrameMs()));
        json.append(String.format(Locale.ROOT, "  \"p50FrameMs\": %.3f,\n", stats.p50FrameMs()));
        json.append(String.format(Locale.ROOT, "  \"p95FrameMs\": %.3f,\n", stats.p95FrameMs()));
        json.append(String.format(Locale.ROOT, "  \"p99FrameMs\": %.3f,\n", stats.p99FrameMs()));
        json.append(String.format(Locale.ROOT, "  \"maxFrameMs\": %.3f,\n", stats.maxFrameMs()));
        json.append("  \"profilerJfr\": ").append(profilerStarted && profiler != null
                ? "\"" + escapeJson(cfg.outputDir().resolve("bench-profile.jfr").toAbsolutePath().toString()) + "\""
                : "null").append(",\n");
        json.append("  \"profilerCollapsed\": ").append(profilerStarted && profiler != null
                ? "\"" + escapeJson(cfg.outputDir().resolve("bench-profile.collapsed.txt").toAbsolutePath().toString()) + "\""
                : "null").append(",\n");
        json.append("  \"screenshots\": [");
        for (int i = 0; i < screenshots.size(); i++) {
            json.append(i == 0 ? "" : ", ").append('\"').append(escapeJson(screenshots.get(i))).append('\"');
        }
        json.append("]\n}\n");
        try {
            Files.createDirectories(cfg.outputDir());
            Files.writeString(cfg.outputDir().resolve("bench-summary.json"), json.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("[SSO-Bench] failed to write bench summary", e);
        }
    }

    private static String escapeJson(final @Nullable String text) {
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

    private static BenchmarkConfig config() {
        BenchmarkConfig cached = config;
        if (cached == null) {
            cached = BenchmarkConfig.fromSystemProperties();
            config = cached;
        }
        return cached;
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
        nextScreenshotMs = 0;
        screenshotIndex = 0;
        screenshots.clear();
        profiler = null;
        profilerStarted = false;
    }

    public static void resetForTests() {
        config = null;
        resetState();
    }

}
