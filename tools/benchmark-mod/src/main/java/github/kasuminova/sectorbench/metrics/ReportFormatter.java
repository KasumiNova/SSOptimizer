package github.kasuminova.sectorbench.metrics;

import github.kasuminova.sectorbench.config.BenchmarkConfig;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class ReportFormatter {

    private ReportFormatter() {
    }

    public static JSONObject toJson(BenchmarkReport report) throws JSONException {
        JSONObject root = new JSONObject();
        root.put("schemaVersion", BenchmarkReport.SCHEMA_VERSION);
        root.put("reportId", report.reportId());
        root.put("timestamp", report.timestampIso());
        root.put("missionId", report.mode().missionId());
        root.put("modeName", report.mode().displayName());
        root.put("moddedRoster", report.mode().isModdedRoster());
        root.put("steppedLoad", report.mode().isSteppedLoad());
        root.put("rosterPoolSize", report.rosterPoolSize());
        root.put("totalWallSeconds", round2(report.totalWallSeconds()));

        root.put("config", configToJson(report.config()));
        root.put("environment", envToJson(report.environment()));
        root.put("validity", validityToJson(report.validity()));
        root.put("overallFrames", frameStatsToJson(report.overallFrames()));
        root.put("resources", resourcesToJson(report.resources()));
        root.put("overallEntities", entitiesToJson(report.overallEntities()));

        JSONArray stagesArr = new JSONArray();
        for (BenchmarkReport.StageSummary stage : report.stages()) {
            JSONObject s = new JSONObject();
            s.put("stageIndex", stage.stageIndex());
            s.put("label", stage.label());
            s.put("targetDp", stage.targetDp());
            s.put("frames", frameStatsToJson(stage.frameStats()));
            s.put("entities", entitiesToJson(stage.entities()));
            s.put("gcTimeMs", stage.gcTimeMs());
            s.put("peakHeapUsedMb", round1(stage.peakHeapUsedMb()));
            stagesArr.put(s);
        }
        root.put("stages", stagesArr);

        JSONArray timelineArr = new JSONArray();
        for (BenchmarkReport.SecondSample sample : report.timeline()) {
            JSONObject t = new JSONObject();
            t.put("sec", sample.elapsedSec());
            t.put("phase", sample.phase());
            t.put("stageIndex", sample.stageIndex());
            t.put("stageLabel", sample.stageLabel());
            t.put("targetDp", sample.targetDp());
            t.put("activeDp", sample.activeDp());
            t.put("fps", round2(sample.fps()));
            t.put("p99FrameMs", round2(sample.p99FrameMs()));
            t.put("simSpeedPct", round1(sample.simSpeedPct()));
            t.put("heapUsedMb", round1(sample.heapUsedMb()));
            t.put("gcDeltaMs", sample.gcDeltaMs());
            t.put("shipsAlive", sample.shipsAlive());
            t.put("fighters", sample.fighters());
            t.put("wrecks", sample.wrecks());
            t.put("projectiles", sample.projectiles());
            t.put("missiles", sample.missiles());
            t.put("beams", sample.beams());
            timelineArr.put(t);
        }
        root.put("timeline", timelineArr);
        return root;
    }

    public static String toTextSummary(BenchmarkReport report) {
        StringBuilder sb = new StringBuilder(2048);
        BenchmarkReport.EnvironmentSnapshot env = report.environment();
        FrameSampleRecorder.FrameStats overall = report.overallFrames();
        BenchmarkReport.ResourceSummary res = report.resources();
        BenchmarkReport.EntitySummary ent = report.overallEntities();

        sb.append("================================================================\n");
        sb.append(String.format(Locale.ROOT, "SectorBench 基准测试报告 | %s (%s)\n",
                report.mode().displayName(), report.mode().missionId()));
        sb.append(String.format(Locale.ROOT, "时间: %s | 编号: %s | 总耗时: %.1fs | 候选船池: %d\n",
                report.timestampIso(), report.reportId(), report.totalWallSeconds(), report.rosterPoolSize()));
        sb.append("================================================================\n\n");

        List<String> warnings = collectWarnings(report.validity());
        if (!warnings.isEmpty()) {
            sb.append("[有效性提醒]\n");
            for (String w : warnings) {
                sb.append("  ! ").append(w).append('\n');
            }
            sb.append('\n');
        }

        sb.append("[稳态总览]\n");
        sb.append(String.format(Locale.ROOT,
                "  平均帧率: %.1f FPS | 中位帧率: %.1f FPS | 1%% Low: %.1f FPS | 0.1%% Low: %.1f FPS\n",
                overall.avgFps(), overall.medianFps(), overall.low1PercentFps(), overall.low01PercentFps()));
        sb.append(String.format(Locale.ROOT,
                "  帧时间: Avg %.2fms | P50 %.2fms | P95 %.2fms | P99 %.2fms | Max %.2fms\n",
                overall.avgFrameMs(), overall.p50FrameMs(), overall.p95FrameMs(), overall.p99FrameMs(), overall.maxFrameMs()));
        sb.append(String.format(Locale.ROOT,
                "  帧时间抖动: Stdev %.2fms | 相邻帧差 P95 %.2fms | >33ms 帧: %d | >50ms 帧: %d\n",
                overall.stdevFrameMs(), overall.consecutiveDeltaP95Ms(), overall.framesOver33Ms(), overall.framesOver50Ms()));
        sb.append(String.format(Locale.ROOT,
                "  游戏仿真速度: %.1f%% (有效帧数: %d, 稳态时长: %.1fs)\n\n",
                overall.simSpeedPct(), overall.frameCount(), overall.wallSeconds()));

        if (report.stages().size() > 1) {
            sb.append("[分阶梯压测明细]\n");
            sb.append(String.format(Locale.ROOT,
                    "  %-8s | %-7s | %-7s | %-8s | %-8s | %-7s | %-9s | %-8s\n",
                    "阶梯", "Avg FPS", "1% Low", "P99(ms)", "SimSpd%", "实测DP", "均值舰/机", "GC(ms)"));
            sb.append("  ---------+---------+---------+----------+----------+---------+-----------+---------\n");
            for (BenchmarkReport.StageSummary st : report.stages()) {
                FrameSampleRecorder.FrameStats fs = st.frameStats();
                BenchmarkReport.EntitySummary se = st.entities();
                sb.append(String.format(Locale.ROOT,
                        "  %-8s | %7.1f | %7.1f | %8.2f | %7.1f%% | %7.0f | %4.0f/%-4.0f | %7d\n",
                        st.label(),
                        fs.avgFps(),
                        fs.low1PercentFps(),
                        fs.p99FrameMs(),
                        fs.simSpeedPct(),
                        se.avgActiveDp(),
                        se.avgShipsAlive(),
                        se.avgFighters(),
                        st.gcTimeMs()));
            }
            sb.append('\n');
        }

        sb.append("[战场负载与资源统计]\n");
        sb.append(String.format(Locale.ROOT,
                "  在场 DP: 均值 %.0f / 峰值 %d | 舰船: %.0f (峰 %d) | 战机: %.0f (峰 %d)\n",
                ent.avgActiveDp(), ent.peakActiveDp(),
                ent.avgShipsAlive(), ent.peakShipsAlive(),
                ent.avgFighters(), ent.peakFighters()));
        sb.append(String.format(Locale.ROOT,
                "  弹丸: %.0f (峰 %d) | 导弹: %.0f (峰 %d) | 光束: %.0f (峰 %d) | 残骸: %.0f (峰 %d)\n",
                ent.avgProjectiles(), ent.peakProjectiles(),
                ent.avgMissiles(), ent.peakMissiles(),
                ent.avgBeams(), ent.peakBeams(),
                ent.avgWrecks(), ent.peakWrecks()));
        sb.append(String.format(Locale.ROOT,
                "  Java 堆内存: 均值 %.0f MB / 峰值 %.0f MB (上限 %d MB) | 非堆峰值: %.0f MB\n",
                res.avgHeapUsedMb(), res.peakHeapUsedMb(), env.heapMaxMb(), res.peakNonHeapMb()));
        boolean hasConcurrentCycles = res.gcCycleCountDelta() > 0L || res.gcCycleTimeMsDelta() > 0L
                || res.gcBeans().stream().anyMatch(b -> b.kind() == BenchmarkReport.GcBeanKind.CYCLE);
        sb.append(String.format(Locale.ROOT,
                hasConcurrentCycles
                        ? "  GC 统计 (%s): STW 停顿次数 %d | 累计停顿 %d ms | 单秒最大 %d ms | 主线程 CPU 占比: %.1f%%\n"
                        : "  GC 统计 (%s): 次数 %d | 累计停顿 %d ms | 单秒最大 %d ms | 主线程 CPU 占比: %.1f%%\n",
                String.join(", ", env.gcNames()), res.gcCountDelta(), res.gcTimeMsDelta(),
                res.maxSecondGcTimeMs(), res.mainThreadCpuRatioPct()));
        if (hasConcurrentCycles) {
            sb.append(String.format(Locale.ROOT,
                    "  并发 GC 周期: 次数 %d | 累计耗时 %d ms\n",
                    res.gcCycleCountDelta(), res.gcCycleTimeMsDelta()));
        }
        if (env.vram().metricKind() == BenchmarkReport.VramMetricKind.USED) {
            sb.append(String.format(Locale.ROOT,
                    "  驱动显存 (%s): 总量 %s | 开局已用 %s | 结束已用 %s\n",
                    env.vram().provider(), formatVramMb(env.vram().totalMb()),
                    formatVramMb(env.vram().startValueMb()), formatVramMb(env.vram().endValueMb())));
        } else if (env.vram().metricKind() == BenchmarkReport.VramMetricKind.FREE) {
            sb.append(String.format(Locale.ROOT,
                    "  驱动显存 (%s): 开局剩余可用 %s | 结束剩余可用 %s\n",
                    env.vram().provider(), formatVramMb(env.vram().startValueMb()), formatVramMb(env.vram().endValueMb())));
        } else {
            sb.append("  驱动显存: N/A (当前 OpenGL 驱动未暴露 NVX/ATI 显存查询扩展)\n");
        }
        sb.append('\n');

        sb.append("[运行环境指纹]\n");
        sb.append(String.format(Locale.ROOT,
                "  游戏版本: %s | 显卡: %s (%s)\n",
                env.gameVersion(), env.glRenderer(), env.glVersion()));
        sb.append(String.format(Locale.ROOT,
                "  分辨率: %dx%d (UI %.0fx%.0f, 缩放 %.2fx) | 相机视野宽度: %.0f | VSync: %s | 上限FPS: %d\n",
                env.screenWidthPx(), env.screenHeightPx(), env.screenWidthUi(), env.screenHeightUi(),
                env.uiScale(), report.config().effectiveCameraWidth(),
                env.vsyncSetting() ? "开启" : "关闭", env.configuredMaxFps()));
        sb.append(String.format(Locale.ROOT,
                "  系统: %s (%s, %d 逻辑核心) | JVM: %s (%s)\n",
                env.osName(), env.osArch(), env.logicalProcessors(), env.javaVersion(), env.vmName()));
        sb.append(String.format(Locale.ROOT,
                "  已启用模组: %d 个 | GraphicsLib: %s | 模组集合指纹: %s\n",
                env.enabledModCount(), env.graphicsLibEnabled() ? "已启用" : "未启用", env.modListSha256()));
        sb.append("================================================================\n");
        return sb.toString();
    }

    public static List<String> collectWarnings(BenchmarkReport.ValidityFlags v) {
        List<String> list = new ArrayList<>();
        if (v.vsyncEnabled()) {
            list.add("游戏设置开启了垂直同步 (VSync)，高帧率可能被刷新率截断");
        }
        if (v.fpsCapDetected()) {
            list.add("检测到帧率长期贴近上限锁帧，成绩可能未反映真实性能上限");
        }
        if (v.pausedDuringSample()) {
            list.add("稳态采样期间发生过手动暂停");
        }
        if (v.cameraModified()) {
            list.add("采样期间手动调整了相机视野或解除了镜头锁定");
        }
        if (v.timeAccelUsed()) {
            list.add("采样期间使用了加速时间倍率");
        }
        if (v.abortedEarly()) {
            list.add("测试被手动提前结束，仅基于已采集阶段生成报告");
        }
        return list;
    }

    private static JSONObject configToJson(BenchmarkConfig c) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("standardBattleSize", c.standardBattleSize());
        o.put("standardWarmupSeconds", c.standardWarmupSeconds());
        o.put("standardSampleSeconds", c.standardSampleSeconds());
        o.put("stepInitialDp", c.stepInitialDp());
        o.put("stepIncrementDp", c.stepIncrementDp());
        o.put("stepMaxDp", c.stepMaxDp());
        o.put("stepIntervalSeconds", c.stepIntervalSeconds());
        o.put("stepTotalSeconds", c.stepTotalSeconds());
        o.put("stepWarmupSeconds", c.stepWarmupSeconds());
        o.put("capitalDpWeight", c.capitalDpWeight());
        o.put("cruiserDpWeight", c.cruiserDpWeight());
        o.put("destroyerDpWeight", c.destroyerDpWeight());
        o.put("frigateDpWeight", c.frigateDpWeight());
        o.put("cameraViewportWidth", round1(c.cameraViewportWidth()));
        o.put("cameraScale", round2(c.cameraScale()));
        o.put("effectiveCameraWidth", round1(c.effectiveCameraWidth()));
        o.put("mapWidth", round1(c.mapWidth()));
        o.put("mapHeight", round1(c.mapHeight()));
        o.put("maxModdedFleetPoints", c.maxModdedFleetPoints());
        o.put("rosterSeed", c.rosterSeed());
        o.put("wreckRetentionRatio", round2(c.wreckRetentionRatio()));
        return o;
    }

    private static JSONObject envToJson(BenchmarkReport.EnvironmentSnapshot e) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("gameVersion", e.gameVersion());
        o.put("osName", e.osName());
        o.put("osArch", e.osArch());
        o.put("logicalProcessors", e.logicalProcessors());
        o.put("javaVersion", e.javaVersion());
        o.put("javaVendor", e.javaVendor());
        o.put("vmName", e.vmName());
        o.put("jvmFlags", new JSONArray(e.jvmFlags()));
        o.put("gcNames", new JSONArray(e.gcNames()));
        o.put("heapMaxMb", e.heapMaxMb());
        o.put("screenWidthPx", e.screenWidthPx());
        o.put("screenHeightPx", e.screenHeightPx());
        o.put("screenWidthUi", round1(e.screenWidthUi()));
        o.put("screenHeightUi", round1(e.screenHeightUi()));
        o.put("uiScale", round2(e.uiScale()));
        o.put("configuredBattleSize", e.configuredBattleSize());
        o.put("vsyncSetting", e.vsyncSetting());
        o.put("configuredMaxFps", e.configuredMaxFps());
        o.put("graphicsLibEnabled", e.graphicsLibEnabled());
        o.put("glVendor", e.glVendor());
        o.put("glRenderer", e.glRenderer());
        o.put("glVersion", e.glVersion());

        JSONObject vram = new JSONObject();
        vram.put("provider", e.vram().provider());
        vram.put("metricKind", e.vram().metricKind().name());
        vram.put("totalMb", e.vram().totalMb());
        vram.put("startValueMb", e.vram().startValueMb());
        vram.put("endValueMb", e.vram().endValueMb());
        o.put("vram", vram);

        o.put("enabledModCount", e.enabledModCount());
        o.put("modListSha256", e.modListSha256());
        JSONArray mods = new JSONArray();
        for (BenchmarkReport.ModEntry m : e.enabledMods()) {
            JSONObject mo = new JSONObject();
            mo.put("id", m.id());
            mo.put("name", m.name());
            mo.put("version", m.version());
            mo.put("utility", m.utility());
            mods.put(mo);
        }
        o.put("enabledMods", mods);
        return o;
    }

    private static JSONObject validityToJson(BenchmarkReport.ValidityFlags v) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("vsyncEnabled", v.vsyncEnabled());
        o.put("fpsCapDetected", v.fpsCapDetected());
        o.put("pausedDuringSample", v.pausedDuringSample());
        o.put("cameraModified", v.cameraModified());
        o.put("timeAccelUsed", v.timeAccelUsed());
        o.put("abortedEarly", v.abortedEarly());
        o.put("warnings", new JSONArray(collectWarnings(v)));
        return o;
    }

    private static JSONObject frameStatsToJson(FrameSampleRecorder.FrameStats f) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("frameCount", f.frameCount());
        o.put("wallSeconds", round2(f.wallSeconds()));
        o.put("simSeconds", round2(f.simSeconds()));
        o.put("avgFps", round2(f.avgFps()));
        o.put("medianFps", round2(f.medianFps()));
        o.put("low1PercentFps", round2(f.low1PercentFps()));
        o.put("low01PercentFps", round2(f.low01PercentFps()));
        o.put("avgFrameMs", round3(f.avgFrameMs()));
        o.put("p50FrameMs", round3(f.p50FrameMs()));
        o.put("p95FrameMs", round3(f.p95FrameMs()));
        o.put("p99FrameMs", round3(f.p99FrameMs()));
        o.put("maxFrameMs", round3(f.maxFrameMs()));
        o.put("stdevFrameMs", round3(f.stdevFrameMs()));
        o.put("consecutiveDeltaP95Ms", round3(f.consecutiveDeltaP95Ms()));
        o.put("framesOver33Ms", f.framesOver33Ms());
        o.put("framesOver50Ms", f.framesOver50Ms());
        o.put("simSpeedPct", round1(f.simSpeedPct()));
        return o;
    }

    private static JSONObject resourcesToJson(BenchmarkReport.ResourceSummary r) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("gcCountDelta", r.gcCountDelta());
        o.put("gcTimeMsDelta", r.gcTimeMsDelta());
        o.put("gcCycleCountDelta", r.gcCycleCountDelta());
        o.put("gcCycleTimeMsDelta", r.gcCycleTimeMsDelta());
        JSONArray gcBeans = new JSONArray();
        for (BenchmarkReport.GcBeanDelta b : r.gcBeans()) {
            JSONObject bo = new JSONObject();
            bo.put("name", b.name());
            bo.put("kind", b.kind().name());
            bo.put("countDelta", b.countDelta());
            bo.put("timeMsDelta", b.timeMsDelta());
            gcBeans.put(bo);
        }
        o.put("gcBeans", gcBeans);
        o.put("maxSecondGcTimeMs", r.maxSecondGcTimeMs());
        o.put("avgHeapUsedMb", round1(r.avgHeapUsedMb()));
        o.put("peakHeapUsedMb", round1(r.peakHeapUsedMb()));
        o.put("peakNonHeapMb", round1(r.peakNonHeapMb()));
        o.put("mainThreadCpuRatioPct", round1(r.mainThreadCpuRatioPct()));
        return o;
    }

    private static JSONObject entitiesToJson(BenchmarkReport.EntitySummary e) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("avgActiveDp", round1(e.avgActiveDp()));
        o.put("peakActiveDp", e.peakActiveDp());
        o.put("avgShipsAlive", round1(e.avgShipsAlive()));
        o.put("peakShipsAlive", e.peakShipsAlive());
        o.put("avgFighters", round1(e.avgFighters()));
        o.put("peakFighters", e.peakFighters());
        o.put("avgProjectiles", round1(e.avgProjectiles()));
        o.put("peakProjectiles", e.peakProjectiles());
        o.put("avgMissiles", round1(e.avgMissiles()));
        o.put("peakMissiles", e.peakMissiles());
        o.put("avgBeams", round1(e.avgBeams()));
        o.put("peakBeams", e.peakBeams());
        o.put("avgWrecks", round1(e.avgWrecks()));
        o.put("peakWrecks", e.peakWrecks());
        return o;
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }

    private static String formatVramMb(long mb) {
        return mb >= 0L ? mb + " MB" : "N/A";
    }

}
