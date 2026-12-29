package github.kasuminova.ssoptimizer.common.frame;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FramePacerStateTest {

    private static final long PERIOD_60_NS = Math.round(1_000_000_000.0 / 60.0);

    @Test
    void hardwareVsyncSelectedWhenTargetMatchesOrExceedsRefreshRate() {
        FramePacerState state = new FramePacerState();
        FramePacerState.Config cfg60On5994 = new FramePacerState.Config(60.0, true, 59.94, false, 1);
        FramePacerState.Decision decision = state.beforePresent(1_000_000_000L, cfg60On5994);
        assertEquals(FramePacerState.Mode.HARDWARE_VSYNC, decision.mode());
        assertEquals(0L, decision.waitUntilNs());
        assertTrue(decision.skipVanillaSleep());

        FramePacerState.Config cfg120On60 = new FramePacerState.Config(120.0, true, 60.0, false, 2);
        FramePacerState.Decision decisionOver = state.beforePresent(1_020_000_000L, cfg120On60);
        assertEquals(FramePacerState.Mode.HARDWARE_VSYNC, decisionOver.mode());
        assertTrue(decisionOver.skipVanillaSleep());
    }

    @Test
    void softwarePacerSelectedWhenTargetBelowHighRefreshRate() {
        FramePacerState state = new FramePacerState();
        FramePacerState.Config cfg60On144 = new FramePacerState.Config(60.0, true, 144.0, false, 1);

        long t0 = 1_000_000_000L;
        FramePacerState.Decision first = state.beforePresent(t0, cfg60On144);
        assertEquals(FramePacerState.Mode.SOFTWARE_PACER, first.mode());
        assertEquals(0L, first.waitUntilNs());
        state.onPresentSubmit(t0, cfg60On144);

        // 模拟 ZGC 并发周期导致当帧工作从 4 ms 涨到 14 ms（仍在 16.67 ms 预算内）：呈递时刻仍精确对齐 16.67 ms 网格。
        long workDone2 = t0 + 14_000_000L;
        FramePacerState.Decision second = state.beforePresent(workDone2, cfg60On144);
        assertEquals(FramePacerState.Mode.SOFTWARE_PACER, second.mode());
        assertEquals(t0 + PERIOD_60_NS, second.waitUntilNs());
        state.onPresentSubmit(second.waitUntilNs(), cfg60On144);

        // 模拟下一帧回到 4 ms，呈递间隔依旧精确为 16.67 ms，不会产生长短帧抖动。
        long workDone3 = second.waitUntilNs() + 4_000_000L;
        FramePacerState.Decision third = state.beforePresent(workDone3, cfg60On144);
        assertEquals(t0 + 2L * PERIOD_60_NS, third.waitUntilNs());
    }

    @Test
    void softwarePacerAvoidsBurstCatchUpAfterHeavyLagSpike() {
        FramePacerState state = new FramePacerState();
        FramePacerState.Config cfg = new FramePacerState.Config(60.0, false, 60.0, false, 1);

        long t0 = 10_000_000_000L;
        state.beforePresent(t0, cfg);
        state.onPresentSubmit(t0, cfg);

        // 单帧卡顿 28 ms，应立即呈递并将下一次目标重置为 submitNs + period，而非连续连发短帧追赶。
        long lagNow = t0 + 28_000_000L;
        FramePacerState.Decision lagDecision = state.beforePresent(lagNow, cfg);
        assertEquals(0L, lagDecision.waitUntilNs());
        state.onPresentSubmit(lagNow, cfg);

        long nextWorkDone = lagNow + 4_000_000L;
        FramePacerState.Decision nextDecision = state.beforePresent(nextWorkDone, cfg);
        assertEquals(lagNow + PERIOD_60_NS, nextDecision.waitUntilNs());
    }

    @Test
    void softwarePacerCancelsSmallOvershootWithoutDrift() {
        FramePacerState state = new FramePacerState();
        FramePacerState.Config cfg = new FramePacerState.Config(60.0, false, 60.0, false, 1);

        long t0 = 5_000_000_000L;
        state.beforePresent(t0, cfg);
        state.onPresentSubmit(t0, cfg);

        // 小幅过冲 0.5 ms 应保留原网格继续累加，防止长期漂移成 59.x FPS。
        long slightlyLate = t0 + PERIOD_60_NS + 500_000L;
        FramePacerState.Decision d2 = state.beforePresent(slightlyLate, cfg);
        assertEquals(0L, d2.waitUntilNs());
        state.onPresentSubmit(slightlyLate, cfg);

        long frame3Work = slightlyLate + 4_000_000L;
        FramePacerState.Decision d3 = state.beforePresent(frame3Work, cfg);
        assertEquals(t0 + 2L * PERIOD_60_NS, d3.waitUntilNs());
    }

    @Test
    void hardwareVsyncFallsBackWhenDriverIgnoresSwapIntervalAndReprobesOnEpochChange() {
        FramePacerState state = new FramePacerState();
        FramePacerState.Config cfg = new FramePacerState.Config(60.0, true, 60.0, false, 1);

        long now = 2_000_000_000L;
        // 驱动强关 VSync 时每 4 ms 跑完一帧；连续 8 次间隔过短后应切入软件限帧。
        for (int i = 0; i < FramePacerState.VSYNC_FAST_FRAME_FALLBACK_THRESHOLD + 1; i++) {
            FramePacerState.Decision d = state.beforePresent(now, cfg);
            assertEquals(FramePacerState.Mode.HARDWARE_VSYNC, d.mode());
            state.onPresentSubmit(now, cfg);
            state.afterPresent(now, cfg);
            now += 4_000_000L;
        }
        assertTrue(state.isHardwareVsyncFallback());

        FramePacerState.Decision fallbackDecision = state.beforePresent(now, cfg);
        assertEquals(FramePacerState.Mode.SOFTWARE_PACER, fallbackDecision.mode());
        assertTrue(fallbackDecision.waitUntilNs() > now);

        // 窗口恢复或重新开关 VSync 递增 epoch 后，应重新探测硬件 VSync。
        FramePacerState.Config newEpochCfg = new FramePacerState.Config(60.0, true, 60.0, false, 2);
        FramePacerState.Decision reprobe = state.beforePresent(now + 20_000_000L, newEpochCfg);
        assertEquals(FramePacerState.Mode.HARDWARE_VSYNC, reprobe.mode());
        assertFalse(state.isHardwareVsyncFallback());
    }

    @Test
    void singleCatchUpFrameDoesNotTriggerHardwareVsyncFallback() {
        FramePacerState state = new FramePacerState();
        FramePacerState.Config cfg = new FramePacerState.Config(60.0, true, 60.0, false, 1);

        long now = 3_000_000_000L;
        long[] deltas = {
                PERIOD_60_NS,
                PERIOD_60_NS,
                28_000_000L,
                6_000_000L,
                PERIOD_60_NS,
                PERIOD_60_NS
        };
        for (long dt : deltas) {
            state.beforePresent(now, cfg);
            state.onPresentSubmit(now, cfg);
            state.afterPresent(now, cfg);
            now += dt;
        }
        assertFalse(state.isHardwareVsyncFallback());
    }

    @Test
    void nonPositiveTargetFpsPassesThrough() {
        FramePacerState state = new FramePacerState();
        FramePacerState.Config cfg = new FramePacerState.Config(0.0, false, 60.0, false, 1);
        FramePacerState.Decision decision = state.beforePresent(1_000_000L, cfg);
        assertEquals(FramePacerState.Mode.PASSTHROUGH, decision.mode());
        assertFalse(decision.shouldWait());
        assertFalse(decision.skipVanillaSleep());
    }

    @Test
    void handlesNegativeMonotonicClockAndSignWrapSafely() {
        FramePacerState state = new FramePacerState();
        FramePacerState.Config cfg = new FramePacerState.Config(60.0, false, 60.0, false, 1);

        long t0 = -10_000_000L;
        FramePacerState.Decision first = state.beforePresent(t0, cfg);
        assertFalse(first.shouldWait());
        state.onPresentSubmit(t0, cfg);

        // 下一次截止时刻跨越 0（+6.67 ms），当前仍为负数 -6 ms，必须正确等待。
        long t1 = t0 + 4_000_000L;
        FramePacerState.Decision second = state.beforePresent(t1, cfg);
        assertTrue(second.shouldWait());
        assertEquals(t0 + PERIOD_60_NS, second.waitUntilNs());
        assertTrue(second.waitUntilNs() - t1 > 0L);
    }

    @Test
    void baseGameStateIdleSecondsUsesSoftwareWaitWhenVanillaVsyncDisabled() {
        assertEquals(0.00425f,
                FramePacer.resolveBaseGameStateIdleSeconds(true, false, 4_250_000L, 0.0002f),
                1.0e-6f);
        assertEquals(0.0f,
                FramePacer.resolveBaseGameStateIdleSeconds(true, false, 0L, 0.0002f),
                1.0e-6f);
        // 原版开启 VSync 时已将 Display.update 前后的耗时计入空闲时间，避免重复叠加。
        assertEquals(0.005f,
                FramePacer.resolveBaseGameStateIdleSeconds(true, true, 4_250_000L, 0.005f),
                1.0e-6f);
        assertEquals(0.006f,
                FramePacer.resolveBaseGameStateIdleSeconds(false, false, 0L, 0.006f),
                1.0e-6f);
    }

    @Test
    void sleepPacerAdaptsMarginWithinBoundsAndStopsBeforeSpinWindow() {
        FrameSleepPacer pacer = new FrameSleepPacer(200_000L, 100_000L, 500_000L, 60_000L, 80_000L);

        assertEquals(0L, pacer.nextSleepNanos(250_000L));
        assertEquals(80_000L, pacer.nextSleepNanos(280_000L));
        assertEquals(1_800_000L, pacer.nextSleepNanos(2_000_000L));

        // 连续遇到小过冲（50 us）时余量逐步回落至 50 us + 60 us 安全垫（110 us），且不低于下界 100 us。
        for (int i = 0; i < 64; i++) {
            pacer.recordSleepSample(1_000_000L, 1_050_000L);
        }
        assertTrue(pacer.currentMarginNs() >= 100_000L && pacer.currentMarginNs() <= 130_000L);

        // 极端过冲（含接近 Long.MAX_VALUE 的合成输入）应快速抬升余量且不会溢出，被上界 500 us 截断。
        for (int i = 0; i < 24; i++) {
            pacer.recordSleepSample(1_000_000L, Long.MAX_VALUE);
        }
        assertEquals(500_000L, pacer.currentMarginNs());

        pacer.reset();
        assertEquals(200_000L, pacer.currentMarginNs());
    }
}
