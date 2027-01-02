package github.kasuminova.sectorbench.metrics;

import github.kasuminova.sectorbench.config.BenchmarkConfig;
import github.kasuminova.sectorbench.config.BenchmarkMode;

import java.util.ArrayList;
import java.util.List;

public final class LoadSchedule {

    public enum Phase {
        WARMUP,
        SAMPLING,
        FINISHED
    }

    public record StageSpec(int stageIndex, String label, int targetDp, double startSec, double endSec) {
    }

    public record State(
            Phase phase,
            int stageIndex,
            String stageLabel,
            int targetDp,
            double elapsedSec,
            double totalSec,
            double remainingSec,
            double progressRatio
    ) {
    }

    private final BenchmarkMode   mode;
    private final double          totalDurationSec;
    private final double          warmupDurationSec;
    private final List<StageSpec> stages;

    public LoadSchedule(BenchmarkMode mode, BenchmarkConfig config) {
        this.mode = mode;
        this.stages = new ArrayList<>();
        if (mode.isSteppedLoad()) {
            this.totalDurationSec = config.stepTotalSeconds();
            this.warmupDurationSec = config.stepWarmupSeconds();
            buildSteppedStages(config);
        } else {
            this.warmupDurationSec = config.standardWarmupSeconds();
            this.totalDurationSec = config.standardWarmupSeconds() + config.standardSampleSeconds();
            int targetDp = config.standardBattleSize();
            this.stages.add(new StageSpec(0, targetDp + " DP", targetDp, 0.0, this.totalDurationSec));
        }
    }

    private void buildSteppedStages(BenchmarkConfig config) {
        int interval = config.stepIntervalSeconds();
        int initialDp = config.stepInitialDp();
        int increment = config.stepIncrementDp();
        int maxDp = config.stepMaxDp();
        int total = config.stepTotalSeconds();

        int dp = initialDp;
        int idx = 0;
        double start = 0.0;
        while (start < total) {
            double end = Math.min(total, start + interval);
            if (dp >= maxDp) {
                end = total;
            }
            this.stages.add(new StageSpec(idx, dp + " DP", dp, start, end));
            if (dp >= maxDp) {
                break;
            }
            dp = Math.min(maxDp, dp + increment);
            idx++;
            start = end;
        }
    }

    public BenchmarkMode mode() {
        return mode;
    }

    public double totalDurationSec() {
        return totalDurationSec;
    }

    public double warmupDurationSec() {
        return warmupDurationSec;
    }

    public List<StageSpec> stages() {
        return List.copyOf(stages);
    }

    public State evaluate(double rawElapsedSec) {
        double elapsed = Math.max(0.0, rawElapsedSec);
        if (elapsed >= totalDurationSec) {
            StageSpec last = stages.get(stages.size() - 1);
            return new State(Phase.FINISHED, last.stageIndex(), last.label(), last.targetDp(),
                    totalDurationSec, totalDurationSec, 0.0, 1.0);
        }

        StageSpec current = resolveStage(elapsed);
        Phase phase = elapsed < warmupDurationSec ? Phase.WARMUP : Phase.SAMPLING;
        double remaining = Math.max(0.0, totalDurationSec - elapsed);
        double progress = totalDurationSec > 0.0 ? Math.min(1.0, elapsed / totalDurationSec) : 1.0;
        return new State(phase, current.stageIndex(), current.label(), current.targetDp(),
                elapsed, totalDurationSec, remaining, progress);
    }

    private StageSpec resolveStage(double elapsedSec) {
        if (!mode.isSteppedLoad()) {
            return stages.get(0);
        }
        for (StageSpec stage : stages) {
            if (elapsedSec < stage.endSec()) {
                return stage;
            }
        }
        return stages.get(stages.size() - 1);
    }

}
