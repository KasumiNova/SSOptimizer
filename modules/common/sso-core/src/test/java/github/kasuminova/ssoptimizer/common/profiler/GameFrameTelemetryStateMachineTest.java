package github.kasuminova.ssoptimizer.common.profiler;

import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 锁定 {@link GameFrameTelemetry} 的路径脱敏规则、逻辑帧与战斗推进量累加状态机、
 * 每帧等待原因合并逻辑，以及 {@link ProfilerRecorder} 在不同档位下的 JFR 真实事件输出。
 */
final class GameFrameTelemetryStateMachineTest {

    @AfterEach
    void tearDown() {
        GameFrameTelemetry.resetForTesting();
    }

    @Test
    void sanitizeJarNamesStripsDirectoriesOnUnixAndWindows() {
        final String result = GameFrameTelemetry.sanitizeJarNames(List.of(
                "/home/user/Games/mods/MagicLib/jars/MagicLib.jar",
                "C:\\Games\\Starsector\\mods\\GraphicsLib\\jars\\GraphicsLib.jar",
                "plain.jar",
                "   "
        ));
        assertEquals("MagicLib.jar,GraphicsLib.jar,plain.jar", result);
    }

    @Test
    void extractPluginPackagePrefixKeepsTwoSegments() {
        assertEquals("org.magiclib", GameFrameTelemetry.extractPluginPackagePrefix("org.magiclib.MagicModPlugin"));
        assertEquals("com.fs", GameFrameTelemetry.extractPluginPackagePrefix("com.fs.starfarer.combat.CombatEngine"));
        assertEquals("single", GameFrameTelemetry.extractPluginPackagePrefix("single.Plugin"));
        assertEquals("", GameFrameTelemetry.extractPluginPackagePrefix("NoPackagePlugin"));
    }

    @Test
    void framePresetEmitsSessionEnvironmentPhaseFrameWaitTotalAndPausedSimDeltaRule(@TempDir final Path tempDir) throws Exception {
        final ProfilerSettings settings = ProfilerSettings.fromConfig(
                SsoConfigData.defaults().with(SsoConfigSchema.PROFILER_INTERVAL_MS, 5)
                        .with(SsoConfigSchema.PROFILER_COMPRESSION, "none"));
        final ProfilerRecorder recorder = new ProfilerRecorder(
                Clock.fixed(Instant.parse("2026-12-27T12:00:00Z"), ZoneOffset.UTC),
                System::nanoTime,
                () -> tempDir,
                () -> settings
        );
        GameFrameTelemetry.updateDriverInfo("AMD", "RX 7900 XT", "4.6", "TIER1");
        recorder.onEnterState(GameFlowPhase.COMBAT);

        final ProfilerRecorder.ActionResult started = recorder.startManual(settings);
        assertTrue(started.success(), started.message());

        final long frame1 = GameFrameTelemetry.beginFrame();
        GameFrameTelemetry.recordCombatSimAdvance(0.010f, false, 1.0f);
        GameFrameTelemetry.recordCombatSimAdvance(0.006f, false, 1.0f);
        final SsoJfrEvents.SsoWorkEvent work = GameFrameTelemetry.beginWork("ADVANCE");
        GameFrameTelemetry.recordWaitTotal("FRAME", frame1, Thread.currentThread().threadId(), "BACKPRESSURE", 2_000_000L);
        GameFrameTelemetry.recordWaitTotal("FRAME", frame1, Thread.currentThread().threadId(), "BACKPRESSURE", 3_000_000L);
        GameFrameTelemetry.recordWaitTotal("FRAME", frame1, Thread.currentThread().threadId(), "FRAME_LIMIT", 1_000_000L);
        GameFrameTelemetry.endWork(work, GameFrameTelemetry.MISSING_ID);
        GameFrameTelemetry.endFrame("COMPLETE");

        // 暂停帧不得累加 simDeltaNs。
        final long frame2 = GameFrameTelemetry.beginFrame();
        GameFrameTelemetry.recordCombatSimAdvance(0.016f, true, 1.0f);
        GameFrameTelemetry.endFrame("COMPLETE");

        final ProfilerRecorder.ActionResult stopped = recorder.stopAndExport();
        assertTrue(stopped.success(), stopped.message());

        final Map<String, Integer> counts = new HashMap<>();
        final List<RecordedEvent> frames = new ArrayList<>();
        final Map<String, Long> waitTotals = new HashMap<>();
        final Map<String, Integer> waitCounts = new HashMap<>();
        boolean sawSession = false;
        boolean sawEnv = false;

        try (RecordingFile rf = new RecordingFile(stopped.exportedFile())) {
            while (rf.hasMoreEvents()) {
                final RecordedEvent ev = rf.readEvent();
                final String name = ev.getEventType().getName();
                counts.merge(name, 1, Integer::sum);
                if ("sso.Session".equals(name)) {
                    sawSession = true;
                    assertEquals("frame", ev.getString("preset"));
                    assertEquals(GameFrameTelemetry.EVENT_SCHEMA_VERSION, ev.getInt("schemaVersion"));
                } else if ("sso.Environment".equals(name)) {
                    sawEnv = true;
                    assertEquals("RX 7900 XT", ev.getString("glRenderer"));
                    assertEquals("TIER1", ev.getString("flareTier"));
                } else if ("sso.Frame".equals(name)) {
                    frames.add(ev);
                } else if ("sso.WaitTotal".equals(name)) {
                    final String reason = ev.getString("reason");
                    waitTotals.put(reason, ev.getLong("exclusiveNs"));
                    waitCounts.put(reason, ev.getInt("count"));
                }
            }
        }

        assertTrue(sawSession, "FRAME 档位必须写出 sso.Session");
        assertTrue(sawEnv, "FRAME 档位必须写出 sso.Environment");
        assertEquals(2, frames.size(), "应精确记录 2 帧 sso.Frame");

        final RecordedEvent f1 = frames.stream().filter(e -> e.getLong("frameId") == frame1).findFirst().orElseThrow();
        assertFalse(f1.getBoolean("paused"));
        assertEquals(16_000_000L, f1.getLong("simDeltaNs"), 1000L);
        assertEquals("COMPLETE", f1.getString("status"));

        final RecordedEvent f2 = frames.stream().filter(e -> e.getLong("frameId") == frame2).findFirst().orElseThrow();
        assertTrue(f2.getBoolean("paused"));
        assertEquals(0L, f2.getLong("simDeltaNs"));

        assertEquals(5_000_000L, waitTotals.get("BACKPRESSURE"));
        assertEquals(2, waitCounts.get("BACKPRESSURE"));
        assertEquals(1_000_000L, waitTotals.get("FRAME_LIMIT"));
        assertEquals(1, waitCounts.get("FRAME_LIMIT"));
        assertTrue(counts.getOrDefault("sso.Work", 0) >= 1);
    }
}
