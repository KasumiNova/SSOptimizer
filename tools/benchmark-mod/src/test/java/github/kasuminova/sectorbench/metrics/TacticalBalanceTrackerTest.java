package github.kasuminova.sectorbench.metrics;

import github.kasuminova.sectorbench.metrics.TacticalBalanceTracker.BalanceDecision;
import github.kasuminova.sectorbench.metrics.TacticalBalanceTracker.SideMetrics;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TacticalBalanceTrackerTest {

    @Test
    void triggersSurgeForLosingSideAndHoldsForMinimumDuration() {
        TacticalBalanceTracker tracker = new TacticalBalanceTracker();
        SideMetrics evenPlayer = new SideMetrics(500, 480.0, -300.0, 1);
        SideMetrics evenEnemy = new SideMetrics(500, 480.0, 300.0, 1);

        BalanceDecision initial = tracker.evaluate(10.0, 500, 2400f, evenPlayer, evenEnemy);
        assertFalse(initial.playerSurge());
        assertFalse(initial.enemySurge());

        tracker.recordLoss(15.0, 0, 120);
        tracker.recordLoss(20.0, 0, 140);
        tracker.recordLoss(21.0, 1, 40);

        SideMetrics pushedPlayer = new SideMetrics(500, 360.0, -1600.0, 1);
        SideMetrics dominantEnemy = new SideMetrics(500, 490.0, -300.0, 2);
        BalanceDecision triggered = tracker.evaluate(22.0, 500, 2400f, pushedPlayer, dominantEnemy);
        assertTrue(triggered.playerSurge());
        assertFalse(triggered.enemySurge());

        BalanceDecision withinHoldWindow = tracker.evaluate(30.0, 500, 2400f, evenPlayer, evenEnemy);
        assertTrue(withinHoldWindow.playerSurge());

        BalanceDecision recovered = tracker.evaluate(50.0, 500, 2400f, evenPlayer, evenEnemy);
        assertFalse(recovered.playerSurge());
        assertFalse(recovered.enemySurge());
    }

    @Test
    void triggersImmediateSurgeWhenHostileCapturesThreeOrMoreObjectives() {
        TacticalBalanceTracker tracker = new TacticalBalanceTracker();
        SideMetrics player = new SideMetrics(500, 480.0, -200.0, 1);
        SideMetrics enemyWithThree = new SideMetrics(500, 480.0, 200.0, 3);

        BalanceDecision triggered = tracker.evaluate(12.0, 500, 2400f, player, enemyWithThree);
        assertTrue(triggered.playerSurge());
        assertFalse(triggered.enemySurge());

        // 敌方仍占领 3 个点时，即便超过最小持续期也不退出反扑。
        BalanceDecision stillSuppressed = tracker.evaluate(40.0, 500, 2400f, player, enemyWithThree);
        assertTrue(stillSuppressed.playerSurge());

        // 抢回战略点至敌方仅剩 2 个后可恢复常规。
        SideMetrics enemyWithTwo = new SideMetrics(500, 480.0, 200.0, 2);
        BalanceDecision relieved = tracker.evaluate(45.0, 500, 2400f, new SideMetrics(500, 480.0, -200.0, 2), enemyWithTwo);
        assertFalse(relieved.playerSurge());
    }

}
