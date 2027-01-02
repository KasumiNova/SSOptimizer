package github.kasuminova.ssoptimizer.common.diagnostics.crash;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CrashGuardPolicyTest {

    @Test
    void classifiesUnrecoverableStatesAndErrors() {
        final CrashGuardPolicy policy = new CrashGuardPolicy(3, 5);

        final var startup = policy.classify(CrashGuardPolicy.StateKind.STARTUP, new RuntimeException("boom"), true, true);
        assertFalse(startup.recoverable());
        assertEquals(CrashScenario.FATAL_STARTUP, startup.scenario());

        final var title = policy.classify(CrashGuardPolicy.StateKind.TITLE_SCREEN, new RuntimeException("boom"), true, true);
        assertFalse(title.recoverable());
        assertEquals(CrashScenario.FATAL_TITLE_SCREEN, title.scenario());

        final var oom = policy.classify(CrashGuardPolicy.StateKind.CAMPAIGN, new OutOfMemoryError("heap"), true, true);
        assertFalse(oom.recoverable());
        assertEquals(CrashScenario.FATAL_UNRECOVERABLE, oom.scenario());

        final var wrappedOom = policy.classify(
                CrashGuardPolicy.StateKind.CAMPAIGN_COMBAT,
                new RuntimeException("wrapper", new OutOfMemoryError("direct")),
                true,
                true
        );
        assertFalse(wrappedOom.recoverable());

        final var stackOverflow = policy.classify(CrashGuardPolicy.StateKind.CAMPAIGN, new StackOverflowError(), true, true);
        assertTrue(stackOverflow.recoverable());
        assertEquals(CrashScenario.CAMPAIGN, stackOverflow.scenario());

        final var deadRender = policy.classify(CrashGuardPolicy.StateKind.CAMPAIGN, new RuntimeException("gl"), true, false);
        assertFalse(deadRender.recoverable());

        final var disabled = policy.classify(CrashGuardPolicy.StateKind.CAMPAIGN, new RuntimeException("boom"), false, true);
        assertFalse(disabled.recoverable());
    }

    @Test
    void enforcesMaxRecoveryLimit() {
        final CrashGuardPolicy policy = new CrashGuardPolicy(2, 5);
        assertTrue(policy.classify(CrashGuardPolicy.StateKind.MISSION_COMBAT, new RuntimeException(), true, true).recoverable());
        policy.recordRecovery();
        assertTrue(policy.classify(CrashGuardPolicy.StateKind.CAMPAIGN_COMBAT, new RuntimeException(), true, true).recoverable());
        policy.recordRecovery();

        final var exceeded = policy.classify(CrashGuardPolicy.StateKind.CAMPAIGN, new RuntimeException(), true, true);
        assertFalse(exceeded.recoverable());
        assertEquals(CrashScenario.FATAL_UNRECOVERABLE, exceeded.scenario());
    }

    @Test
    void escalatesCampaignCrashWithinCombatAbortWindowAndClearsAfterSettleFrames() {
        final CrashGuardPolicy policy = new CrashGuardPolicy(5, 3);
        policy.markCombatAbortReturnStarted();
        assertTrue(policy.isPendingCombatAbortRecovery());

        policy.onStableCampaignFrame();
        policy.onStableCampaignFrame();
        final var failedReturn = policy.classify(CrashGuardPolicy.StateKind.CAMPAIGN, new IllegalStateException("broken"), true, true);
        assertTrue(failedReturn.recoverable());
        assertEquals(CrashScenario.CAMPAIGN_COMBAT_ABORT_FAILED, failedReturn.scenario());

        policy.onStableCampaignFrame();
        assertFalse(policy.isPendingCombatAbortRecovery());

        final var normalCampaign = policy.classify(CrashGuardPolicy.StateKind.CAMPAIGN, new IllegalStateException("later"), true, true);
        assertTrue(normalCampaign.recoverable());
        assertEquals(CrashScenario.CAMPAIGN, normalCampaign.scenario());
    }

}
