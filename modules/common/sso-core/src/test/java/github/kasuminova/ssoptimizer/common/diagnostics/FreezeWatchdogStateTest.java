package github.kasuminova.ssoptimizer.common.diagnostics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

final class FreezeWatchdogStateTest {

    private static final long SEC = 1_000_000_000L;

    @Test
    void doesNotTriggerDuringStartupAndResetsBaselineUponActivation() {
        final FreezeWatchdogState state = new FreezeWatchdogState();

        assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                state.evaluate(45 * SEC, input(true, false, 15 * SEC, true, 1 * SEC, true, true, false, false, 0L)));

        assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                state.evaluate(46 * SEC, input(true, true, 15 * SEC, true, 1 * SEC, true, true, false, false, 0L)));

        for (long t = 47; t <= 60; t++) {
            assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                    state.evaluate(t * SEC, input(true, true, 15 * SEC, true, 1 * SEC, true, true, false, false, 0L)));
        }

        final FreezeWatchdogState.Decision decision = state.evaluate(61 * SEC,
                input(true, true, 15 * SEC, true, 1 * SEC, true, true, false, false, 0L));
        final FreezeWatchdogState.Decision.EmitReport emit = assertInstanceOf(FreezeWatchdogState.Decision.EmitReport.class, decision);
        assertEquals(FreezeWatchdogState.FreezeKind.LOGIC_THREAD, emit.kind());
        assertEquals(1, emit.sampleIndex());
        assertEquals(15 * SEC, emit.logicStallNanos());
        assertEquals(0L, emit.renderStallNanos());
    }

    @Test
    void classifiesRenderOnlyAndBothThreadFreezesAccurately() {
        final FreezeWatchdogState renderOnly = new FreezeWatchdogState();
        for (long t = 10; t <= 24; t++) {
            assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                    renderOnly.evaluate(t * SEC, input(true, true, 15 * SEC, true, t * SEC, true, true, false, true, 10 * SEC)));
        }

        final FreezeWatchdogState.Decision renderDecision = renderOnly.evaluate(
                25 * SEC, input(true, true, 15 * SEC, true, 25 * SEC, true, true, false, true, 10 * SEC));
        final FreezeWatchdogState.Decision.EmitReport renderEmit = assertInstanceOf(FreezeWatchdogState.Decision.EmitReport.class, renderDecision);
        assertEquals(FreezeWatchdogState.FreezeKind.RENDER_THREAD, renderEmit.kind());
        assertEquals(15 * SEC, renderEmit.renderStallNanos());

        final FreezeWatchdogState both = new FreezeWatchdogState();
        for (long t = 10; t <= 24; t++) {
            assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                    both.evaluate(t * SEC, input(true, true, 15 * SEC, true, 10 * SEC, true, true, false, true, 10 * SEC)));
        }
        final FreezeWatchdogState.Decision bothDecision = both.evaluate(
                25 * SEC, input(true, true, 15 * SEC, true, 10 * SEC, true, true, false, true, 10 * SEC));
        final FreezeWatchdogState.Decision.EmitReport bothEmit = assertInstanceOf(FreezeWatchdogState.Decision.EmitReport.class, bothDecision);
        assertEquals(FreezeWatchdogState.FreezeKind.BOTH_THREADS, bothEmit.kind());
    }

    @Test
    void distinguishesUnexpectedRenderThreadExitFromGracefulShutdown() {
        final FreezeWatchdogState unexpected = new FreezeWatchdogState();
        assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                unexpected.evaluate(10 * SEC, input(true, true, 15 * SEC, true, 10 * SEC, true, true, false, false, 0L)));

        final FreezeWatchdogState.Decision decision = unexpected.evaluate(
                11 * SEC, input(true, true, 15 * SEC, true, 11 * SEC, true, false, false, false, 0L));
        final FreezeWatchdogState.Decision.EmitReport emit = assertInstanceOf(FreezeWatchdogState.Decision.EmitReport.class, decision);
        assertEquals(FreezeWatchdogState.FreezeKind.RENDER_THREAD, emit.kind());

        final FreezeWatchdogState graceful = new FreezeWatchdogState();
        assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                graceful.evaluate(10 * SEC, input(true, true, 15 * SEC, true, 10 * SEC, true, true, false, false, 0L)));
        assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                graceful.evaluate(11 * SEC, input(true, true, 15 * SEC, true, 11 * SEC, true, false, true, false, 0L)));
    }

    @Test
    void appliesBackoffConsecutiveCapRecoveryAndSessionLimit() {
        final FreezeWatchdogState state = new FreezeWatchdogState(3, 4, FreezeWatchdogState.DEFAULT_MAX_POLL_GAP_NANOS);
        for (long t = 10; t <= 24; t++) {
            assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                    state.evaluate(t * SEC, input(true, true, 15 * SEC, true, 10 * SEC, true, true, false, false, 0L)));
        }

        final var sample1 = assertInstanceOf(FreezeWatchdogState.Decision.EmitReport.class,
                state.evaluate(25 * SEC, input(true, true, 15 * SEC, true, 10 * SEC, true, true, false, false, 0L)));
        assertEquals(1, sample1.sampleIndex());

        for (long t = 26; t <= 54; t++) {
            assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                    state.evaluate(t * SEC, input(true, true, 15 * SEC, true, 10 * SEC, true, true, false, false, 0L)));
        }

        final var sample2 = assertInstanceOf(FreezeWatchdogState.Decision.EmitReport.class,
                state.evaluate(55 * SEC, input(true, true, 15 * SEC, true, 10 * SEC, true, true, false, false, 0L)));
        assertEquals(2, sample2.sampleIndex());

        for (long t = 56; t <= 114; t++) {
            assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                    state.evaluate(t * SEC, input(true, true, 15 * SEC, true, 10 * SEC, true, true, false, false, 0L)));
        }

        final var sample3 = assertInstanceOf(FreezeWatchdogState.Decision.EmitReport.class,
                state.evaluate(115 * SEC, input(true, true, 15 * SEC, true, 10 * SEC, true, true, false, false, 0L)));
        assertEquals(3, sample3.sampleIndex());

        for (long t = 116; t <= 190; t++) {
            assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                    state.evaluate(t * SEC, input(true, true, 15 * SEC, true, 10 * SEC, true, true, false, false, 0L)));
        }

        final var recovered = assertInstanceOf(FreezeWatchdogState.Decision.Recovered.class,
                state.evaluate(191 * SEC, input(true, true, 15 * SEC, true, 191 * SEC, true, true, false, false, 0L)));
        assertEquals(FreezeWatchdogState.FreezeKind.LOGIC_THREAD, recovered.previousKind());
        assertEquals(3, recovered.emittedSamples());
        assertEquals(181 * SEC, recovered.totalFreezeNanos());

        for (long t = 192; t <= 205; t++) {
            assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                    state.evaluate(t * SEC, input(true, true, 15 * SEC, true, 191 * SEC, true, true, false, false, 0L)));
        }

        final var secondIncident = assertInstanceOf(FreezeWatchdogState.Decision.EmitReport.class,
                state.evaluate(206 * SEC, input(true, true, 15 * SEC, true, 191 * SEC, true, true, false, false, 0L)));
        assertEquals(1, secondIncident.sampleIndex());
        assertEquals(4, state.sessionEmittedReports());

        for (long t = 207; t <= 250; t++) {
            assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                    state.evaluate(t * SEC, input(true, true, 15 * SEC, true, 191 * SEC, true, true, false, false, 0L)));
        }
    }

    @Test
    void handlesNegativeZeroAndWraparoundNanoTimeWithoutOverflow() {
        final FreezeWatchdogState crossingZero = new FreezeWatchdogState();
        for (long t = -5; t <= 14; t++) {
            assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                    crossingZero.evaluate(t * SEC,
                            input(true, true, 15 * SEC, true, 0L, true, true, false, false, 0L)));
        }
        final var zeroEmit = assertInstanceOf(FreezeWatchdogState.Decision.EmitReport.class,
                crossingZero.evaluate(15 * SEC,
                        input(true, true, 15 * SEC, true, 0L, true, true, false, false, 0L)));
        assertEquals(15 * SEC, zeroEmit.logicStallNanos());

        final FreezeWatchdogState wraparound = new FreezeWatchdogState();
        final long nearMax = Long.MAX_VALUE - 20 * SEC;
        for (long i = 0; i < 15; i++) {
            assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                    wraparound.evaluate(nearMax + i * SEC,
                            input(true, true, 15 * SEC, true, nearMax, true, true, false, false, 0L)));
        }
        final var firstWrapEmit = assertInstanceOf(FreezeWatchdogState.Decision.EmitReport.class,
                wraparound.evaluate(nearMax + 15 * SEC,
                        input(true, true, 15 * SEC, true, nearMax, true, true, false, false, 0L)));
        assertEquals(1, firstWrapEmit.sampleIndex());

        for (long i = 16; i < 45; i++) {
            assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                    wraparound.evaluate(nearMax + i * SEC,
                            input(true, true, 15 * SEC, true, nearMax, true, true, false, false, 0L)));
        }
        @SuppressWarnings("ConstantOverflow") final long secondWrapTime = nearMax + 45 * SEC;
        final var secondWrapEmit = assertInstanceOf(FreezeWatchdogState.Decision.EmitReport.class,
                wraparound.evaluate(secondWrapTime,
                        input(true, true, 15 * SEC, true, nearMax, true, true, false, false, 0L)));
        assertEquals(2, secondWrapEmit.sampleIndex());
    }

    @Test
    void resetsBaselineOnSleepWakePollGapAndLiveDisable() {
        final FreezeWatchdogState state = new FreezeWatchdogState();
        assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                state.evaluate(10 * SEC, input(true, true, 15 * SEC, true, 10 * SEC, true, true, false, false, 0L)));

        assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                state.evaluate(40 * SEC, input(true, true, 15 * SEC, true, 10 * SEC, true, true, false, false, 0L)));

        for (long t = 41; t <= 54; t++) {
            assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                    state.evaluate(t * SEC, input(true, true, 15 * SEC, true, 10 * SEC, true, true, false, false, 0L)));
        }

        assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                state.evaluate(55 * SEC, input(false, true, 15 * SEC, true, 10 * SEC, true, true, false, false, 0L)));
        assertInstanceOf(FreezeWatchdogState.Decision.None.class,
                state.evaluate(56 * SEC, input(true, true, 15 * SEC, true, 10 * SEC, true, true, false, false, 0L)));
    }

    private static FreezeWatchdogState.SampleInput input(final boolean enabled,
                                                         final boolean monitoringActive,
                                                         final long thresholdNanos,
                                                         final boolean hasLogicHeartbeat,
                                                         final long logicHeartbeatNanos,
                                                         final boolean hasRenderSnapshot,
                                                         final boolean renderAlive,
                                                         final boolean renderShutdownRequested,
                                                         final boolean renderBusy,
                                                         final long renderTaskStartedNanos) {
        return new FreezeWatchdogState.SampleInput(
                enabled,
                monitoringActive,
                thresholdNanos,
                hasLogicHeartbeat,
                logicHeartbeatNanos,
                hasRenderSnapshot,
                renderAlive,
                renderShutdownRequested,
                renderBusy,
                renderTaskStartedNanos);
    }

}
