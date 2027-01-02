package github.kasuminova.sectorbench.metrics;

import github.kasuminova.sectorbench.config.BenchmarkConfig;
import github.kasuminova.sectorbench.config.BenchmarkMode;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReportFormatterTest {

    private static BenchmarkReport.EnvironmentSnapshot sampleEnv(
            List<String> gcNames,
            BenchmarkReport.VramReading vram,
            boolean vsyncSetting) {
        return BenchmarkReport.EnvironmentSnapshot.builder()
                .gameVersion("0.98a-RC8")
                .osName("Linux")
                .osArch("amd64")
                .logicalProcessors(16)
                .javaVersion("25.0.5")
                .javaVendor("Azul")
                .vmName("OpenJDK")
                .jvmFlags(List.of("-Xmx12g", "-XX:+UseZGC"))
                .gcNames(gcNames)
                .heapMaxMb(12288L)
                .screenPixels(2560, 1440)
                .screenUi(2560f, 1440f, 1.0f)
                .configuredBattleSize(400)
                .vsyncSetting(vsyncSetting)
                .configuredMaxFps(60)
                .graphicsLibEnabled(true)
                .glInfo("AMD", "Radeon RX 9070 XT", "4.6 Mesa")
                .vram(vram)
                .mods("abcd1234ef567890",
                        List.of(new BenchmarkReport.ModEntry("sectorbench", "SectorBench", "1.0.0", true)))
                .build();
    }

    @Test
    void serializesSteppedReportAndConcurrentCycleSchema() throws Exception {
        FrameSampleRecorder.FrameStats s1 = new FrameSampleRecorder.FrameStats(
                2400, 40.0, 40.0, 60.0, 60.0, 52.0, 48.0,
                16.67, 16.67, 18.0, 19.5, 22.0, 1.1, 0.8, 0, 0, 100.0);
        FrameSampleRecorder.FrameStats s2 = new FrameSampleRecorder.FrameStats(
                1800, 60.0, 60.0, 30.0, 30.0, 22.0, 19.0,
                33.33, 33.33, 41.0, 46.0, 55.0, 4.2, 3.1, 900, 12, 100.0);
        BenchmarkReport.EntitySummary ent = new BenchmarkReport.EntitySummary(
                980.0, 1600, 42.0, 68, 120.0, 210, 500.0, 920, 35.0, 80, 18.0, 32, 6.0, 15);
        BenchmarkReport.ResourceSummary res = new BenchmarkReport.ResourceSummary(
                5L, 28L, 12L, 3200.0, 4100.0, 280.0, 82.5,
                12L, 850L, List.of(
                        new BenchmarkReport.GcBeanDelta("ZGC Pauses", BenchmarkReport.GcBeanKind.PAUSE, 5L, 28L),
                        new BenchmarkReport.GcBeanDelta("ZGC Minor Cycles", BenchmarkReport.GcBeanKind.CYCLE, 12L, 850L)));
        BenchmarkReport.ValidityFlags validity = new BenchmarkReport.ValidityFlags(
                true, true, false, false, false, false);

        BenchmarkReport report = BenchmarkReport.builder()
                .timestampIso("2026-12-23T02:00:00")
                .reportId("sb_vanilla_step_20261223_020000")
                .mode(BenchmarkMode.VANILLA_STEP)
                .config(BenchmarkConfig.defaults())
                .rosterPoolSize(55)
                .totalWallSeconds(300.0)
                .environment(sampleEnv(
                        List.of("ZGC Pauses", "ZGC Minor Cycles"),
                        new BenchmarkReport.VramReading(
                                "GL_ATI_meminfo", BenchmarkReport.VramMetricKind.FREE, -1L, -1L, 11800L),
                        true))
                .validity(validity)
                .overallFrames(s2)
                .resources(res)
                .overallEntities(ent)
                .stages(List.of(
                        new BenchmarkReport.StageSummary(0, "400 DP", 400, s1, ent, 8L, 3100.0),
                        new BenchmarkReport.StageSummary(1, "800 DP", 800, s2, ent, 20L, 4100.0)))
                .timeline(List.of(
                        new BenchmarkReport.SecondSample(21, "SAMPLING", 0, "400 DP", 400, 398,
                                60.0, 18.2, 100.0, 3050.0, 2L, 20, 45, 2, 180, 12, 6)))
                .build();

        JSONObject json = ReportFormatter.toJson(report);
        assertEquals(BenchmarkReport.SCHEMA_VERSION, json.getInt("schemaVersion"));
        assertEquals("sb_vanilla_step", json.getString("missionId"));
        assertEquals(2, json.getJSONArray("stages").length());
        assertEquals("FREE", json.getJSONObject("environment").getJSONObject("vram").getString("metricKind"));
        assertEquals(2, json.getJSONObject("validity").getJSONArray("warnings").length());
        assertEquals(1, json.getJSONArray("timeline").length());

        JSONObject resources = json.getJSONObject("resources");
        assertEquals(12L, resources.getLong("gcCycleCountDelta"));
        assertEquals(850L, resources.getLong("gcCycleTimeMsDelta"));
        JSONArray gcBeans = resources.getJSONArray("gcBeans");
        assertEquals(2, gcBeans.length());
        assertEquals("PAUSE", gcBeans.getJSONObject(0).getString("kind"));
        assertEquals("CYCLE", gcBeans.getJSONObject(1).getString("kind"));

        String text = ReportFormatter.toTextSummary(report);
        assertFalse(text.contains("-1 MB"));
        assertTrue(text.contains("N/A"));
        assertTrue(text.contains("11800 MB"));
        assertTrue(text.contains("850 ms"));
    }

    @Test
    void classifiesConcurrentGcCycleBeansAcrossZgcShenandoahAndG1() {
        assertEquals(BenchmarkReport.GcBeanKind.CYCLE, BenchmarkReport.GcBeanKind.classify("ZGC Minor Cycles"));
        assertEquals(BenchmarkReport.GcBeanKind.CYCLE, BenchmarkReport.GcBeanKind.classify("ZGC Major Cycles"));
        assertEquals(BenchmarkReport.GcBeanKind.CYCLE, BenchmarkReport.GcBeanKind.classify("Shenandoah Cycles"));
        assertEquals(BenchmarkReport.GcBeanKind.CYCLE, BenchmarkReport.GcBeanKind.classify("G1 Concurrent GC"));
        assertEquals(BenchmarkReport.GcBeanKind.PAUSE, BenchmarkReport.GcBeanKind.classify("ZGC Pauses"));
        assertEquals(BenchmarkReport.GcBeanKind.PAUSE, BenchmarkReport.GcBeanKind.classify("G1 Young Generation"));
        assertEquals(BenchmarkReport.GcBeanKind.PAUSE, BenchmarkReport.GcBeanKind.classify("G1 Old Generation"));
        assertEquals(BenchmarkReport.GcBeanKind.PAUSE, BenchmarkReport.GcBeanKind.classify(null));
    }

}
