package github.kasuminova.sectorbench.metrics;

import java.util.ArrayDeque;
import java.util.Deque;

public final class TacticalBalanceTracker {

    public static final double ENTER_THRESHOLD = 0.40;
    public static final double EXIT_THRESHOLD  = 0.20;

    public static final double LOSS_WINDOW_SECONDS        = 25.0;
    public static final double MIN_SURGE_DURATION_SECONDS = 15.0;

    public static final int HOSTILE_OBJECTIVES_SURGE_THRESHOLD = 3;

    public static final int[] SWARM_SURGE_WEIGHTS = {10, 20, 30, 40};

    public record SideMetrics(
            int totalDp,
            double effectiveHpWeightedDp,
            double weightedAvgY,
            int capturedObjectives
    ) {
    }

    public record BalanceDecision(
            boolean playerSurge,
            boolean enemySurge,
            double playerPressure,
            double enemyPressure,
            int playerRecentLossDp,
            int enemyRecentLossDp,
            int playerObjectives,
            int enemyObjectives
    ) {

        public boolean isSurging(int owner) {
            return owner == 0 ? playerSurge : (owner == 1 && enemySurge);
        }

    }

    private record LossEvent(double timeSec, int owner, int dp) {
    }

    private final Deque<LossEvent> lossWindow    = new ArrayDeque<>();
    private final boolean[]        surging       = new boolean[2];
    private final double[]         surgeStartSec = {-1000.0, -1000.0};

    private int recentLossPlayer;
    private int recentLossEnemy;

    public void recordLoss(double elapsedSec, int owner, int dp) {
        if ((owner != 0 && owner != 1) || dp <= 0) {
            return;
        }
        lossWindow.addLast(new LossEvent(elapsedSec, owner, dp));
        if (owner == 0) {
            recentLossPlayer += dp;
        } else {
            recentLossEnemy += dp;
        }
        evictExpired(elapsedSec);
    }

    public BalanceDecision evaluate(double elapsedSec,
                                    int sideTargetDp,
                                    float spawnY,
                                    SideMetrics player,
                                    SideMetrics enemy) {
        evictExpired(elapsedSec);

        double safeSideDp = Math.max(100.0, sideTargetDp);
        double safeSpawnY = Math.max(500.0, spawnY);

        boolean playerForcedByObj = enemy.capturedObjectives() >= HOSTILE_OBJECTIVES_SURGE_THRESHOLD;
        boolean enemyForcedByObj = player.capturedObjectives() >= HOSTILE_OBJECTIVES_SURGE_THRESHOLD;

        double playerPressure = computePressure(
                recentLossPlayer, recentLossEnemy,
                player.effectiveHpWeightedDp(), enemy.effectiveHpWeightedDp(),
                computePushBackDepth(0, player.weightedAvgY(), enemy.weightedAvgY(), safeSpawnY),
                safeSideDp,
                enemy.capturedObjectives(), player.capturedObjectives());

        double enemyPressure = computePressure(
                recentLossEnemy, recentLossPlayer,
                enemy.effectiveHpWeightedDp(), player.effectiveHpWeightedDp(),
                computePushBackDepth(1, player.weightedAvgY(), enemy.weightedAvgY(), safeSpawnY),
                safeSideDp,
                player.capturedObjectives(), enemy.capturedObjectives());

        if (playerForcedByObj) {
            playerPressure = Math.max(1.0, playerPressure);
        }
        if (enemyForcedByObj) {
            enemyPressure = Math.max(1.0, enemyPressure);
        }

        updateSurgeState(elapsedSec, playerPressure, enemyPressure, playerForcedByObj, enemyForcedByObj);

        return new BalanceDecision(
                surging[0],
                surging[1],
                playerPressure,
                enemyPressure,
                recentLossPlayer,
                recentLossEnemy,
                player.capturedObjectives(),
                enemy.capturedObjectives());
    }

    private void updateSurgeState(double elapsedSec,
                                  double p0,
                                  double p1,
                                  boolean forcePlayer,
                                  boolean forceEnemy) {
        if (forcePlayer && !forceEnemy) {
            if (!surging[0]) {
                surging[0] = true;
                surgeStartSec[0] = elapsedSec;
            }
            surging[1] = false;
            return;
        }
        if (forceEnemy && !forcePlayer) {
            if (!surging[1]) {
                surging[1] = true;
                surgeStartSec[1] = elapsedSec;
            }
            surging[0] = false;
            return;
        }

        for (int side = 0; side <= 1; side++) {
            double myPressure = side == 0 ? p0 : p1;
            if (surging[side]) {
                boolean minElapsed = (elapsedSec - surgeStartSec[side]) >= MIN_SURGE_DURATION_SECONDS;
                if (minElapsed && myPressure <= EXIT_THRESHOLD) {
                    surging[side] = false;
                }
            }
        }

        // 仅允许更处于劣势的一侧开启反扑，避免双方互相锁死在极端状态。
        if (!surging[0] && !surging[1]) {
            if (p0 >= ENTER_THRESHOLD && p0 >= p1 + 0.05) {
                surging[0] = true;
                surgeStartSec[0] = elapsedSec;
            } else if (p1 >= ENTER_THRESHOLD && p1 >= p0 + 0.05) {
                surging[1] = true;
                surgeStartSec[1] = elapsedSec;
            }
        } else if (surging[0] && !surging[1] && p1 >= ENTER_THRESHOLD && p1 > p0 + 0.20
                && (elapsedSec - surgeStartSec[0]) >= MIN_SURGE_DURATION_SECONDS) {
            surging[0] = false;
            surging[1] = true;
            surgeStartSec[1] = elapsedSec;
        } else if (surging[1] && !surging[0] && p0 >= ENTER_THRESHOLD && p0 > p1 + 0.20
                && (elapsedSec - surgeStartSec[1]) >= MIN_SURGE_DURATION_SECONDS) {
            surging[1] = false;
            surging[0] = true;
            surgeStartSec[0] = elapsedSec;
        }
    }

    private static double computePressure(
            int myLoss,
            int enemyLoss,
            double myEffDp,
            double enemyEffDp,
            double pushBackDepth,
            double sideTargetDp,
            int hostileObjectives,
            int friendlyObjectives) {
        double lossScore = 0.0;
        double myLossShare = myLoss / sideTargetDp;
        if (myLossShare > 0.12) {
            double lossDiff = Math.max(0.0, (myLoss - enemyLoss) / sideTargetDp);
            double ratio = (myLoss + 20.0) / (enemyLoss + 20.0);
            double ratioBonus = Math.max(0.0, Math.min(0.65, (ratio - 1.18) * 0.50));
            lossScore = Math.min(0.80, lossDiff * 1.2 + ratioBonus);
        }

        double effGapScore = 0.0;
        if (enemyEffDp > 50.0 && myEffDp < enemyEffDp) {
            double gap = (enemyEffDp - myEffDp) / Math.max(enemyEffDp, sideTargetDp);
            effGapScore = Math.min(0.45, Math.max(0.0, gap - 0.06) * 1.6);
        }

        double lineScore = Math.min(0.55, Math.max(0.0, pushBackDepth - 0.10) * 1.2);
        double objScore = Math.max(0, hostileObjectives - friendlyObjectives) * 0.12;
        return Math.min(1.5, lossScore + effGapScore + lineScore + objScore);
    }

    private static double computePushBackDepth(int owner, double playerAvgY, double enemyAvgY, double spawnY) {
        double frontCenterY = (playerAvgY + enemyAvgY) * 0.5;
        double signedPush = owner == 0 ? (-frontCenterY / spawnY) : (frontCenterY / spawnY);
        return Math.max(0.0, Math.min(1.2, signedPush));
    }

    private void evictExpired(double nowSec) {
        double cutoff = nowSec - LOSS_WINDOW_SECONDS;
        while (!lossWindow.isEmpty() && lossWindow.peekFirst().timeSec() < cutoff) {
            LossEvent old = lossWindow.removeFirst();
            if (old.owner() == 0) {
                recentLossPlayer = Math.max(0, recentLossPlayer - old.dp());
            } else {
                recentLossEnemy = Math.max(0, recentLossEnemy - old.dp());
            }
        }
    }

}
