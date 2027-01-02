package github.kasuminova.sectorbench.metrics;

import github.kasuminova.sectorbench.config.BenchmarkConfig;
import github.kasuminova.sectorbench.config.BenchmarkMode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LoadScheduleTest {

    @Test
    void steppedScheduleAdvancesEveryMinuteAndHoldsCapUntilFiveMinutes() {
        BenchmarkConfig config = BenchmarkConfig.defaults();
        LoadSchedule schedule = new LoadSchedule(BenchmarkMode.VANILLA_STEP, config);

        List<LoadSchedule.StageSpec> stages = schedule.stages();
        assertEquals(4, stages.size());
        assertEquals(400, stages.get(0).targetDp());
        assertEquals(800, stages.get(1).targetDp());
        assertEquals(1200, stages.get(2).targetDp());
        assertEquals(1600, stages.get(3).targetDp());
        assertEquals(180.0, stages.get(3).startSec(), 1e-6);
        assertEquals(300.0, stages.get(3).endSec(), 1e-6);

        LoadSchedule.State atStart = schedule.evaluate(5.0);
        assertEquals(LoadSchedule.Phase.WARMUP, atStart.phase());
        assertEquals(0, atStart.stageIndex());
        assertEquals(400, atStart.targetDp());

        LoadSchedule.State atFirstSample = schedule.evaluate(25.0);
        assertEquals(LoadSchedule.Phase.SAMPLING, atFirstSample.phase());
        assertEquals(0, atFirstSample.stageIndex());
        assertEquals(400, atFirstSample.targetDp());

        LoadSchedule.State atSecondMinute = schedule.evaluate(60.0);
        assertEquals(LoadSchedule.Phase.SAMPLING, atSecondMinute.phase());
        assertEquals(1, atSecondMinute.stageIndex());
        assertEquals(800, atSecondMinute.targetDp());

        LoadSchedule.State atThirdMinute = schedule.evaluate(125.0);
        assertEquals(2, atThirdMinute.stageIndex());
        assertEquals(1200, atThirdMinute.targetDp());

        LoadSchedule.State atFourthMinute = schedule.evaluate(180.0);
        assertEquals(3, atFourthMinute.stageIndex());
        assertEquals(1600, atFourthMinute.targetDp());

        LoadSchedule.State atFifthMinute = schedule.evaluate(295.0);
        assertEquals(LoadSchedule.Phase.SAMPLING, atFifthMinute.phase());
        assertEquals(3, atFifthMinute.stageIndex());
        assertEquals(1600, atFifthMinute.targetDp());

        LoadSchedule.State atEnd = schedule.evaluate(300.0);
        assertEquals(LoadSchedule.Phase.FINISHED, atEnd.phase());
        assertEquals(0.0, atEnd.remainingSec(), 1e-6);
        assertEquals(1.0, atEnd.progressRatio(), 1e-6);
    }

    @Test
    void standardScheduleSeparatesWarmupSamplingAndFinish() {
        BenchmarkConfig config = BenchmarkConfig.builder()
                .standardBattleSize(1000)
                .standardWarmupSeconds(30)
                .standardSampleSeconds(150)
                .build();
        LoadSchedule schedule = new LoadSchedule(BenchmarkMode.MODDED_STANDARD, config);

        assertEquals(1, schedule.stages().size());
        assertEquals(180.0, schedule.totalDurationSec(), 1e-6);

        LoadSchedule.State negative = schedule.evaluate(-10.0);
        assertEquals(LoadSchedule.Phase.WARMUP, negative.phase());
        assertEquals(1000, negative.targetDp());

        LoadSchedule.State mid = schedule.evaluate(90.0);
        assertEquals(LoadSchedule.Phase.SAMPLING, mid.phase());
        assertEquals(0.5, mid.progressRatio(), 1e-6);

        LoadSchedule.State done = schedule.evaluate(180.5);
        assertEquals(LoadSchedule.Phase.FINISHED, done.phase());
    }

}
