package github.kasuminova.sectorbench.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.BaseEveryFrameCombatPlugin;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.api.input.InputEventAPI;
import github.kasuminova.sectorbench.config.BenchmarkConfig;
import github.kasuminova.sectorbench.config.BenchmarkMode;
import github.kasuminova.sectorbench.metrics.BenchmarkReport;
import github.kasuminova.sectorbench.metrics.EntityStatsAccumulator;
import github.kasuminova.sectorbench.metrics.FrameSampleRecorder;
import github.kasuminova.sectorbench.metrics.LoadSchedule;
import github.kasuminova.sectorbench.metrics.ReportFormatter;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.input.Keyboard;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class BenchmarkCombatPlugin extends BaseEveryFrameCombatPlugin {

    private static final Logger LOG = Global.getLogger(BenchmarkCombatPlugin.class);

    private static final float CAMERA_ZOOM_STEP = 1.15f;

    private final BenchmarkMode       mode;
    private final BenchmarkConfig     config;
    private final LoadSchedule        schedule;
    private final FleetSpawner        spawner;
    private final EnvironmentProbe    probe;
    private final BenchmarkHudOverlay hud;

    private final FrameSampleRecorder          overallFrames;
    private final FrameSampleRecorder          secondFrames;
    private final EntityStatsAccumulator       overallEntities = new EntityStatsAccumulator();
    private final List<FrameSampleRecorder>    stageFrames;
    private final List<EntityStatsAccumulator> stageEntities;

    private final long[]   stageGcTimeMs;
    private final double[] stagePeakHeapMb;

    private final List<BenchmarkReport.SecondSample> timeline = new ArrayList<>();

    private final float minCameraWidth;
    private final float maxCameraWidth;

    private @Nullable CombatEngineAPI engine;

    private long   lastFrameNanos;
    private double wallElapsedSec;
    private double secondAccumSec;
    private double secondSimAccumSec;
    private int    emittedSeconds;

    private boolean samplingStarted;
    private int     activeSamplingStage = -1;
    private long    samplingStartGcCount;
    private long    samplingStartGcTimeMs;
    private long    samplingStartGcCycleCount;
    private long    samplingStartGcCycleTimeMs;
    private long    stageStartGcTimeMs;
    private long    lastSecondGcTimeMs;
    private long    maxSecondGcTimeMs;

    private Map<String, long[]> samplingStartGcBeans = Map.of();

    private long   cpuSegmentStartNanos = -1L;
    private long   accumulatedCpuNanos;
    private double samplingWallSec;
    private double heapSumMb;
    private int    heapSampleCount;
    private double peakHeapMb;
    private double peakNonHeapMb;

    private boolean cameraLocked = true;
    private float   currentCameraWidth;
    private boolean pausedDuringSample;
    private boolean cameraModified;
    private boolean timeAccelUsed;
    private boolean abortedEarly;

    private volatile boolean pendingFinalize;
    private volatile boolean endVramCaptured;

    private int     finalizeWaitFrames;
    private boolean finalized;
    private String  exportedBaseName = "";

    private double lastSecondFps;
    private double lastSecondP99Ms;
    private double lastSecondSimSpeed = 100.0;

    public BenchmarkCombatPlugin(BenchmarkMode mode, BenchmarkConfig config, RosterPools pools) {
        this.mode = mode;
        this.config = config;
        this.schedule = new LoadSchedule(mode, config);
        this.spawner = new FleetSpawner(pools, config);
        this.probe = new EnvironmentProbe();
        this.hud = new BenchmarkHudOverlay();
        this.currentCameraWidth = config.effectiveCameraWidth();
        this.minCameraWidth = Math.min(2500f, this.currentCameraWidth * 0.5f);
        this.maxCameraWidth = Math.max(30000f, this.currentCameraWidth * 1.5f);

        this.overallFrames = new FrameSampleRecorder(32768);
        this.secondFrames = new FrameSampleRecorder(256);

        int stageCount = schedule.stages().size();
        this.stageFrames = new ArrayList<>(stageCount);
        this.stageEntities = new ArrayList<>(stageCount);
        this.stageGcTimeMs = new long[stageCount];
        this.stagePeakHeapMb = new double[stageCount];
        for (int i = 0; i < stageCount; i++) {
            stageFrames.add(new FrameSampleRecorder(8192));
            stageEntities.add(new EntityStatsAccumulator());
        }
    }

    @Override
    public void init(CombatEngineAPI engine) {
        this.engine = engine;
        engine.setDoNotEndCombat(true);
        engine.getContext().setStandoffRange(Math.min(7000f, config.mapHeight() * 0.5f));
        engine.getContext().setInitialDeploymentBurnDuration(0.4f);
        engine.getContext().setNormalDeploymentBurnDuration(0.4f);

        int maxTargetDp = mode.isSteppedLoad() ? config.stepMaxDp() : config.standardBattleSize();
        spawner.configureFleetManagers(engine, maxTargetDp);

        applyLockedCamera(engine.getViewport());
        lastSecondGcTimeMs = probe.totalGcTimeMs();
        LOG.info(String.format(Locale.ROOT,
                "[SectorBench] 启动战役 %s (%s) | 船池 %d | 相机宽度 %.0f | 总时长 %.0fs",
                mode.displayName(), mode.missionId(), spawner.rosterPoolSize(),
                currentCameraWidth, schedule.totalDurationSec()));
    }

    @Override
    public void advance(float amount, @Nullable List<InputEventAPI> events) {
        CombatEngineAPI activeEngine = this.engine;
        if (activeEngine == null) {
            return;
        }
        handleHotkeys(activeEngine, events);

        if (finalized) {
            return;
        }
        if (pendingFinalize) {
            finalizeWaitFrames++;
            if (endVramCaptured || finalizeWaitFrames >= 3) {
                finalizeBenchmark();
            }
            return;
        }

        if (activeEngine.isPaused()) {
            LoadSchedule.State pausedState = schedule.evaluate(wallElapsedSec);
            if (pausedState.phase() == LoadSchedule.Phase.SAMPLING) {
                pausedDuringSample = true;
                pauseCpuClock();
            }
            lastFrameNanos = 0L;
            return;
        }

        long nowNanos = System.nanoTime();
        if (lastFrameNanos == 0L) {
            lastFrameNanos = nowNanos;
            if (samplingStarted) {
                resumeCpuClock();
            }
            spawner.update(activeEngine, schedule.evaluate(wallElapsedSec).targetDp(), amount);
            return;
        }

        double frameMs = (nowNanos - lastFrameNanos) / 1_000_000.0;
        lastFrameNanos = nowNanos;
        if (frameMs <= 0.0) {
            return;
        }

        LoadSchedule.State prevState = schedule.evaluate(wallElapsedSec);
        double frameSec = frameMs / 1000.0;
        wallElapsedSec += frameSec;
        LoadSchedule.State nextState = schedule.evaluate(wallElapsedSec);

        if (cameraLocked) {
            applyLockedCamera(activeEngine.getViewport());
        }

        boolean enteringSampling = !samplingStarted && nextState.phase() == LoadSchedule.Phase.SAMPLING;
        if (enteringSampling) {
            beginSamplingWindow(nextState.stageIndex());
        }

        // 跨越阶梯或结束边界的当帧归属其起始状态，避免第 300 秒末帧与末秒样本被丢弃。
        LoadSchedule.State attributionState = prevState.phase() == LoadSchedule.Phase.SAMPLING
                ? prevState
                : nextState;

        if (attributionState.phase() == LoadSchedule.Phase.SAMPLING) {
            if (!samplingStarted) {
                beginSamplingWindow(attributionState.stageIndex());
            }
            samplingWallSec += frameSec;
            overallFrames.record(frameMs, amount);
            stageFrames.get(attributionState.stageIndex()).record(frameMs, amount);
            if (activeEngine.isInFastTimeAdvance() || activeEngine.getTimeMult().getModifiedValue() > 1.05f) {
                timeAccelUsed = true;
            }
        }

        secondAccumSec += frameSec;
        secondSimAccumSec += amount;
        secondFrames.record(frameMs, amount);

        boolean stageChanged = prevState.phase() == LoadSchedule.Phase.SAMPLING
                && nextState.phase() == LoadSchedule.Phase.SAMPLING
                && nextState.stageIndex() != prevState.stageIndex();
        boolean reachedEnd = nextState.phase() == LoadSchedule.Phase.FINISHED;
        boolean emitSecond = secondAccumSec >= 1.0 || stageChanged || reachedEnd;

        FleetSpawner.BattlefieldCounts counts = spawner.update(activeEngine, nextState.targetDp(), amount);

        if (emitSecond && secondFrames.count() > 0) {
            recordSecondSample(attributionState, nextState, counts);
            secondAccumSec = 0.0;
            secondSimAccumSec = 0.0;
        }

        if (stageChanged) {
            closeCurrentStageGc(nextState.stageIndex());
        }

        if (reachedEnd) {
            pauseCpuClock();
            pendingFinalize = true;
        }
    }

    @Override
    public void renderInUICoords(ViewportAPI viewport) {
        probe.captureGlOnFirstRender();
        if (pendingFinalize && !endVramCaptured) {
            probe.captureEndVram();
            endVramCaptured = true;
        }
        hud.render();
    }

    private void beginSamplingWindow(int stageIndex) {
        samplingStarted = true;
        activeSamplingStage = stageIndex;
        samplingStartGcCount = probe.totalGcCount();
        samplingStartGcTimeMs = probe.totalGcTimeMs();
        samplingStartGcCycleCount = probe.totalGcCycleCount();
        samplingStartGcCycleTimeMs = probe.totalGcCycleTimeMs();
        samplingStartGcBeans = probe.captureGcBeanCounters();
        stageStartGcTimeMs = samplingStartGcTimeMs;
        lastSecondGcTimeMs = samplingStartGcTimeMs;
        resumeCpuClock();
        secondFrames.reset();
        secondAccumSec = 0.0;
        secondSimAccumSec = 0.0;
    }

    private void closeCurrentStageGc(int nextStageIndex) {
        long nowGc = probe.totalGcTimeMs();
        if (activeSamplingStage >= 0 && activeSamplingStage < stageGcTimeMs.length) {
            stageGcTimeMs[activeSamplingStage] += Math.max(0L, nowGc - stageStartGcTimeMs);
        }
        stageStartGcTimeMs = nowGc;
        activeSamplingStage = nextStageIndex;
    }

    private void pauseCpuClock() {
        if (cpuSegmentStartNanos >= 0L) {
            long nowCpu = probe.currentThreadCpuTimeNanos();
            if (nowCpu >= cpuSegmentStartNanos) {
                accumulatedCpuNanos += (nowCpu - cpuSegmentStartNanos);
            }
            cpuSegmentStartNanos = -1L;
        }
    }

    private void resumeCpuClock() {
        if (cpuSegmentStartNanos < 0L) {
            cpuSegmentStartNanos = probe.currentThreadCpuTimeNanos();
        }
    }

    private void handleHotkeys(CombatEngineAPI activeEngine, @Nullable List<InputEventAPI> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        for (InputEventAPI event : events) {
            if (event.isConsumed() || !event.isKeyDownEvent()) {
                continue;
            }
            int key = event.getEventValue();
            if (key == Keyboard.KEY_LBRACKET && cameraLocked) {
                currentCameraWidth = Math.max(minCameraWidth, currentCameraWidth / CAMERA_ZOOM_STEP);
                applyLockedCamera(activeEngine.getViewport());
                markCameraModifiedIfSampling();
                event.consume();
            } else if (key == Keyboard.KEY_RBRACKET && cameraLocked) {
                currentCameraWidth = Math.min(maxCameraWidth, currentCameraWidth * CAMERA_ZOOM_STEP);
                applyLockedCamera(activeEngine.getViewport());
                markCameraModifiedIfSampling();
                event.consume();
            } else if (key == Keyboard.KEY_C) {
                cameraLocked = !cameraLocked;
                activeEngine.getViewport().setExternalControl(cameraLocked);
                if (cameraLocked) {
                    applyLockedCamera(activeEngine.getViewport());
                }
                markCameraModifiedIfSampling();
                event.consume();
            } else if (key == Keyboard.KEY_F9 && !pendingFinalize && !finalized) {
                abortedEarly = true;
                pauseCpuClock();
                pendingFinalize = true;
                event.consume();
            }
        }
    }

    private void markCameraModifiedIfSampling() {
        if (schedule.evaluate(wallElapsedSec).phase() == LoadSchedule.Phase.SAMPLING) {
            cameraModified = true;
        }
    }

    private void applyLockedCamera(ViewportAPI viewport) {
        float screenW = Math.max(1f, Global.getSettings().getScreenWidthPixels());
        float screenH = Math.max(1f, Global.getSettings().getScreenHeightPixels());
        float ratio = screenW / screenH;
        float viewW = currentCameraWidth;
        float viewH = viewW / ratio;
        viewport.setExternalControl(true);
        viewport.set(-viewW * 0.5f, -viewH * 0.5f, viewW, viewH);
    }

    private void recordSecondSample(LoadSchedule.State attributionState,
                                    LoadSchedule.State displayState,
                                    FleetSpawner.BattlefieldCounts counts) {
        emittedSeconds++;
        FrameSampleRecorder.FrameStats secStats = secondFrames.summarize();
        double fps = secStats.frameCount() > 0 ? secStats.avgFps() : lastSecondFps;
        double simSpeed = secondAccumSec > 0.0 ? (secondSimAccumSec / secondAccumSec) * 100.0 : 100.0;
        lastSecondFps = fps;
        lastSecondP99Ms = secStats.p99FrameMs();
        lastSecondSimSpeed = simSpeed;

        double heapMb = probe.heapUsedMb();
        double nonHeapMb = probe.nonHeapUsedMb();
        long nowGcTimeMs = probe.totalGcTimeMs();
        long gcDeltaMs = Math.max(0L, nowGcTimeMs - lastSecondGcTimeMs);
        lastSecondGcTimeMs = nowGcTimeMs;

        timeline.add(new BenchmarkReport.SecondSample(
                emittedSeconds,
                attributionState.phase().name(),
                attributionState.stageIndex(),
                attributionState.stageLabel(),
                attributionState.targetDp(),
                counts.activeDp(),
                fps,
                secStats.p99FrameMs(),
                simSpeed,
                heapMb,
                gcDeltaMs,
                counts.shipsAlive(),
                counts.fighters(),
                counts.wrecks(),
                counts.projectiles(),
                counts.missiles(),
                counts.beams()));

        if (attributionState.phase() == LoadSchedule.Phase.SAMPLING) {
            int idx = attributionState.stageIndex();
            overallEntities.add(counts.activeDp(), counts.shipsAlive(), counts.fighters(),
                    counts.projectiles(), counts.missiles(), counts.beams(), counts.wrecks());
            stageEntities.get(idx).add(counts.activeDp(), counts.shipsAlive(), counts.fighters(),
                    counts.projectiles(), counts.missiles(), counts.beams(), counts.wrecks());
            stagePeakHeapMb[idx] = Math.max(stagePeakHeapMb[idx], heapMb);

            heapSumMb += heapMb;
            heapSampleCount++;
            peakHeapMb = Math.max(peakHeapMb, heapMb);
            peakNonHeapMb = Math.max(peakNonHeapMb, nonHeapMb);
            maxSecondGcTimeMs = Math.max(maxSecondGcTimeMs, gcDeltaMs);
        }

        secondFrames.reset();

        if (emittedSeconds % 10 == 0) {
            LOG.info(String.format(Locale.ROOT,
                    "[SectorBench] t=%ds | %s (%s) | FPS=%.1f | P99=%.1fms | Sim=%.0f%% | DP=%d/%d | 舰=%d 机=%d 弹=%d | 堆=%.0fMB GC+%dms",
                    emittedSeconds, attributionState.phase(), attributionState.stageLabel(),
                    fps, secStats.p99FrameMs(), simSpeed,
                    counts.activeDp(), attributionState.targetDp(),
                    counts.shipsAlive(), counts.fighters(), counts.projectiles(), heapMb, gcDeltaMs));
        }

        updateHudRunning(displayState, counts, heapMb, nowGcTimeMs - samplingStartGcTimeMs);
    }

    private void updateHudRunning(LoadSchedule.State state, FleetSpawner.BattlefieldCounts counts, double heapMb, long gcTimeMs) {
        String title = String.format(Locale.ROOT, "SectorBench | %s (%s)", mode.displayName(), state.stageLabel());
        String phaseName = state.phase() == LoadSchedule.Phase.WARMUP ? "预热中" : "稳态采样";
        String stageHint = schedule.stages().size() > 1
                ? String.format(Locale.ROOT, " [%d/%d]", state.stageIndex() + 1, schedule.stages().size())
                : "";
        String phaseText = String.format(Locale.ROOT,
                "阶段: %s%s | 剩余 %s | %.0f%%",
                phaseName, stageHint, formatTime(state.remainingSec()), state.progressRatio() * 100.0);

        String fpsText = overallFrames.count() > 0
                ? String.format(Locale.ROOT,
                        "实时 %.1f FPS | 稳态均 %.1f | 本秒 P99 %.1fms | 仿真 %.0f%%",
                        lastSecondFps, overallFrames.currentAvgFps(), lastSecondP99Ms, lastSecondSimSpeed)
                : String.format(Locale.ROOT,
                        "实时 %.1f FPS | 预热等待接火 | 仿真 %.0f%%",
                        lastSecondFps, lastSecondSimSpeed);

        String dpText = String.format(Locale.ROOT,
                "规模: 目标 %d DP | 当前 %d (绿 %d%s / 红 %d%s)",
                state.targetDp(), counts.activeDp(),
                counts.playerDp(), counts.playerSurge() ? "[反扑]" : "",
                counts.enemyDp(), counts.enemySurge() ? "[反扑]" : "");

        String entityText = String.format(Locale.ROOT,
                "舰 %d (主%d 巡%d 驱%d 护%d) | 机 %d | 弹 %d | 导 %d",
                counts.shipsAlive(), counts.capitalsAlive(), counts.cruisersAlive(),
                counts.destroyersAlive(), counts.frigatesAlive(),
                counts.fighters(), counts.projectiles(), counts.missiles());

        long shownGc = samplingStarted ? Math.max(0L, gcTimeMs) : 0L;
        String resourceText = String.format(Locale.ROOT,
                "堆 %.0f MB | 采样 GC %d ms | 视野 %.0f%s",
                heapMb, shownGc, currentCameraWidth, cameraLocked ? "" : " (自由)");

        boolean vsync = probe.isVsyncEnabled();
        String footerText;
        boolean warn = false;
        if (vsync) {
            footerText = "提示: 检测到开启 VSync，建议关闭以测真实帧率上限 (F9 提前导出)";
            warn = true;
        } else if (cameraModified || pausedDuringSample || timeAccelUsed) {
            footerText = "提示: 检测到手动暂停/调镜头/加速，报告将自动标注干扰项";
            warn = true;
        } else {
            footerText = "快捷键: [ / ] 调视野  C 切换自由镜头  F9 提前结束并导出";
        }

        hud.updateLines(state.phase(), (float) state.progressRatio(),
                title, phaseText, fpsText, dpText, entityText, resourceText, footerText, warn, false);
    }

    private void finalizeBenchmark() {
        finalized = true;
        pauseCpuClock();
        if (samplingStarted) {
            closeCurrentStageGc(-1);
        }

        FrameSampleRecorder.FrameStats overall = overallFrames.summarize();
        BenchmarkReport.EnvironmentSnapshot env = probe.buildSnapshot();

        long endGcCount = probe.totalGcCount();
        long endGcTime = probe.totalGcTimeMs();
        long endGcCycleCount = probe.totalGcCycleCount();
        long endGcCycleTime = probe.totalGcCycleTimeMs();
        long gcCountDelta = samplingStarted ? Math.max(0L, endGcCount - samplingStartGcCount) : 0L;
        long gcTimeDelta = samplingStarted ? Math.max(0L, endGcTime - samplingStartGcTimeMs) : 0L;
        long gcCycleCountDelta = samplingStarted ? Math.max(0L, endGcCycleCount - samplingStartGcCycleCount) : 0L;
        long gcCycleTimeDelta = samplingStarted ? Math.max(0L, endGcCycleTime - samplingStartGcCycleTimeMs) : 0L;
        List<BenchmarkReport.GcBeanDelta> gcBeanDeltas = samplingStarted
                ? probe.computeGcBeanDeltas(samplingStartGcBeans, probe.captureGcBeanCounters())
                : List.of();

        double avgHeapMb;
        if (heapSampleCount > 0) {
            avgHeapMb = heapSumMb / heapSampleCount;
        } else {
            avgHeapMb = probe.heapUsedMb();
            peakHeapMb = avgHeapMb;
            peakNonHeapMb = probe.nonHeapUsedMb();
        }

        double cpuRatioPct = 0.0;
        if (samplingStarted && accumulatedCpuNanos > 0L && samplingWallSec > 0.1) {
            cpuRatioPct = (accumulatedCpuNanos / 1_000_000_000.0) / samplingWallSec * 100.0;
        }

        BenchmarkReport.ResourceSummary resources = new BenchmarkReport.ResourceSummary(
                gcCountDelta, gcTimeDelta, maxSecondGcTimeMs, avgHeapMb, peakHeapMb, peakNonHeapMb,
                cpuRatioPct, gcCycleCountDelta, gcCycleTimeDelta, gcBeanDeltas);

        List<BenchmarkReport.StageSummary> stageSummaries = new ArrayList<>();
        for (LoadSchedule.StageSpec spec : schedule.stages()) {
            int idx = spec.stageIndex();
            stageSummaries.add(new BenchmarkReport.StageSummary(
                    idx,
                    spec.label(),
                    spec.targetDp(),
                    stageFrames.get(idx).summarize(),
                    stageEntities.get(idx).summarize(),
                    stageGcTimeMs[idx],
                    stagePeakHeapMb[idx]));
        }

        int capTarget = env.configuredMaxFps() > 0 ? env.configuredMaxFps() : 60;
        boolean fpsCapDetected = overallFrames.detectFpsCap(capTarget);
        BenchmarkReport.ValidityFlags validity = new BenchmarkReport.ValidityFlags(
                env.vsyncSetting(),
                fpsCapDetected,
                pausedDuringSample,
                cameraModified,
                timeAccelUsed,
                abortedEarly);

        Date now = new Date();
        String timestampIso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).format(now);
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(now);
        String reportId = mode.missionId() + "_" + stamp;

        BenchmarkReport report = BenchmarkReport.builder()
                .timestampIso(timestampIso)
                .reportId(reportId)
                .mode(mode)
                .config(config)
                .rosterPoolSize(spawner.rosterPoolSize())
                .totalWallSeconds(wallElapsedSec)
                .environment(env)
                .validity(validity)
                .overallFrames(overall)
                .resources(resources)
                .overallEntities(overallEntities.summarize())
                .stages(stageSummaries)
                .timeline(timeline)
                .build();

        String textSummary = ReportFormatter.toTextSummary(report);
        LOG.info("\n" + textSummary);

        if (config.exportReportToCommon()) {
            exportedBaseName = config.reportFilePrefix() + "_" + reportId;
            try {
                // 使用同步写入，避免后台写线程与紧随其后的 writeTextFileToCommon 并发修改原版 common 文件缓存映射
                Global.getSettings().writeJSONToCommon(exportedBaseName + ".json", ReportFormatter.toJson(report), false);
                Global.getSettings().writeTextFileToCommon(exportedBaseName + ".txt", textSummary);
                LOG.info("[SectorBench] 报告已保存至 saves/common/" + exportedBaseName + ".json 与 .txt");
            } catch (Exception e) {
                LOG.error("[SectorBench] 导出报告到 saves/common/ 失败", e);
                exportedBaseName = "导出失败，请查看 starsector.log";
            }
        }

        String title = String.format(Locale.ROOT, "SectorBench | %s [已完成]", mode.displayName());
        String phaseText = String.format(Locale.ROOT,
                "总耗时 %.1fs | 稳态有效帧 %d | 仿真速度 %.1f%%",
                wallElapsedSec, overall.frameCount(), overall.simSpeedPct());
        String fpsText = String.format(Locale.ROOT,
                "平均 %.1f FPS | 1%% Low %.1f | 0.1%% Low %.1f | P99 %.2fms",
                overall.avgFps(), overall.low1PercentFps(), overall.low01PercentFps(), overall.p99FrameMs());
        BenchmarkReport.EntitySummary ent = report.overallEntities();
        String dpText = String.format(Locale.ROOT,
                "均值 DP %.0f (峰 %d) | 均值舰 %.0f (峰 %d) | 战机 %.0f (峰 %d)",
                ent.avgActiveDp(), ent.peakActiveDp(), ent.avgShipsAlive(), ent.peakShipsAlive(),
                ent.avgFighters(), ent.peakFighters());
        String entityText = String.format(Locale.ROOT,
                "弹丸 %.0f (峰 %d) | 导弹 %.0f (峰 %d) | 光束 %.0f (峰 %d)",
                ent.avgProjectiles(), ent.peakProjectiles(), ent.avgMissiles(), ent.peakMissiles(),
                ent.avgBeams(), ent.peakBeams());
        String resourceText = String.format(Locale.ROOT,
                "堆峰值 %.0f MB | GC %d 次 / %d ms | 模组 %d 个 (%s)",
                peakHeapMb, gcCountDelta, gcTimeDelta, env.enabledModCount(), env.modListSha256());
        String footerText = config.exportReportToCommon()
                ? "已导出 saves/common/" + exportedBaseName + ".json/.txt"
                : "完整结果已写入 starsector.log";

        hud.updateLines(LoadSchedule.Phase.FINISHED, 1f,
                title, phaseText, fpsText, dpText, entityText, resourceText, footerText, false, true);

        try {
            Global.getSoundPlayer().playUISound("cr_playership_critical", 1f, 1.4f);
        } catch (RuntimeException e) {
            LOG.warn("[SectorBench] 播放结束提示音失败", e);
        }
    }

    private static String formatTime(double seconds) {
        int total = Math.max(0, (int) Math.ceil(seconds));
        int min = total / 60;
        int sec = total % 60;
        return String.format(Locale.ROOT, "%02d:%02d", min, sec);
    }

}
