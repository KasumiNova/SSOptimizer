package github.kasuminova.sectorbench.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.AssignmentTargetAPI;
import com.fs.starfarer.api.combat.BattleObjectiveAPI;
import com.fs.starfarer.api.combat.CombatAssignmentType;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatFleetManagerAPI;
import com.fs.starfarer.api.combat.CombatFleetManagerAPI.AssignmentInfo;
import com.fs.starfarer.api.combat.CombatTaskManagerAPI;
import com.fs.starfarer.api.combat.DeployedFleetMemberAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.impl.campaign.ids.Personalities;
import github.kasuminova.sectorbench.metrics.TacticalBalanceTracker;
import github.kasuminova.sectorbench.metrics.TacticalBalanceTracker.BalanceDecision;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class TacticalDirector {

    private static final Logger LOG = Global.getLogger(TacticalDirector.class);

    private static final float NORMAL_ORDER_REFRESH_SEC = 6f;
    private static final float SURGE_ORDER_REFRESH_SEC  = 5f;

    private record ThreatCandidate(ShipAPI ship, DeployedFleetMemberAPI member, double threatScore) {
    }

    private final boolean[] lastSurging     = new boolean[2];
    private final boolean[] pendingAnnounce = new boolean[2];
    private final float[]   orderTimers     = {NORMAL_ORDER_REFRESH_SEC, NORMAL_ORDER_REFRESH_SEC};

    private final @Nullable ShipAPI[] currentFocusTarget = new ShipAPI[2];

    public void apply(CombatEngineAPI engine,
                      BalanceDecision decision,
                      List<ShipAPI> playerAliveShips,
                      List<ShipAPI> enemyAliveShips,
                      float spawnY,
                      float simDeltaSec) {
        updateSide(engine, 0, decision.playerSurge(), decision, playerAliveShips, enemyAliveShips, spawnY, simDeltaSec);
        updateSide(engine, 1, decision.enemySurge(), decision, enemyAliveShips, playerAliveShips, spawnY, simDeltaSec);
    }

    private void updateSide(CombatEngineAPI engine,
                            int side,
                            boolean surgeActive,
                            BalanceDecision decision,
                            List<ShipAPI> friendlyShips,
                            List<ShipAPI> hostileShips,
                            float spawnY,
                            float simDeltaSec) {
        CombatFleetManagerAPI friendlyFm = engine.getFleetManager(side);
        CombatFleetManagerAPI hostileFm = engine.getFleetManager(1 - side);
        CombatTaskManagerAPI taskManager = friendlyFm.getTaskManager(false);

        taskManager.setPreventFullRetreat(true);
        if (taskManager.isInFullRetreat()) {
            taskManager.orderSearchAndDestroy();
        }

        boolean stateChanged = (surgeActive != lastSurging[side]);
        lastSurging[side] = surgeActive;
        if (stateChanged && surgeActive) {
            pendingAnnounce[side] = true;
        }
        orderTimers[side] += simDeltaSec;

        enforceRecklessPersonalities(friendlyShips);

        ShipAPI focusTarget = currentFocusTarget[side];
        boolean focusDead = focusTarget == null
                || !focusTarget.isAlive()
                || focusTarget.isHulk();

        if (surgeActive) {
            if (stateChanged || focusDead || orderTimers[side] >= SURGE_ORDER_REFRESH_SEC) {
                orderTimers[side] = 0f;
                issueSurgeEliminateOrders(engine, side, friendlyFm, hostileFm, taskManager,
                        friendlyShips, hostileShips, spawnY, decision);
            }
        } else {
            pendingAnnounce[side] = false;
            if (stateChanged) {
                taskManager.setFullAssault(false);
                taskManager.clearTasks();
                taskManager.clearEmptyWaypoints();
                currentFocusTarget[side] = null;
                orderTimers[side] = NORMAL_ORDER_REFRESH_SEC;
                LOG.info(String.format(Locale.ROOT,
                        "[SectorBench] %s退出劣势反扑，恢复常规点杀与占点 (压力 %.2f)",
                        side == 0 ? "绿方" : "红方",
                        side == 0 ? decision.playerPressure() : decision.enemyPressure()));
            }
            if (focusDead || orderTimers[side] >= NORMAL_ORDER_REFRESH_SEC) {
                orderTimers[side] = 0f;
                issueNormalOrdersWithTopEliminate(engine, side, hostileFm, taskManager, hostileShips, spawnY);
            }
        }
    }

    private static void enforceRecklessPersonalities(List<ShipAPI> friendlyShips) {
        for (ShipAPI ship : friendlyShips) {
            PersonAPI captain = ship.getCaptain();
            if (captain == null || captain.isDefault()) {
                continue;
            }
            if (captain.getPersonalityAPI() == null
                    || !Personalities.RECKLESS.equals(captain.getPersonalityAPI().getId())) {
                captain.setPersonality(Personalities.RECKLESS);
            }
        }
    }

    private void issueNormalOrdersWithTopEliminate(
            CombatEngineAPI engine,
            int side,
            CombatFleetManagerAPI hostileFm,
            CombatTaskManagerAPI taskManager,
            List<ShipAPI> hostileShips,
            float spawnY) {
        taskManager.setFullAssault(false);

        List<ThreatCandidate> threats = rankHostileThreats(side, hostileFm, hostileShips, spawnY);
        ShipAPI prevTarget = currentFocusTarget[side];
        ThreatCandidate topThreat = threats.isEmpty() ? null : threats.get(0);

        if (prevTarget != null && (topThreat == null || prevTarget != topThreat.ship())) {
            DeployedFleetMemberAPI prevDfm = hostileFm.getDeployedFleetMemberEvenIfDisabled(prevTarget);
            if (prevDfm != null) {
                AssignmentInfo oldOrder = taskManager.getAssignmentInfoForTarget(prevDfm);
                if (oldOrder != null) {
                    taskManager.removeAssignment(oldOrder);
                }
            }
        }

        if (topThreat != null) {
            currentFocusTarget[side] = topThreat.ship();
            if (taskManager.getAssignmentInfoForTarget(topThreat.member()) == null) {
                createWeightedOrder(taskManager, CombatAssignmentType.ASSAULT, topThreat.member(), 4.0f);
            }
        } else {
            currentFocusTarget[side] = null;
        }

        List<BattleObjectiveAPI> objectives = engine.getObjectives();
        Set<AssignmentTargetAPI> assignedTargets = new HashSet<>();
        for (AssignmentInfo info : taskManager.getAllAssignments()) {
            if (info != null && info.getTarget() != null) {
                assignedTargets.add(info.getTarget());
            }
        }
        for (BattleObjectiveAPI objective : objectives) {
            if (objective.getOwner() == side) {
                continue;
            }
            AssignmentTargetAPI target = (AssignmentTargetAPI) objective;
            if (assignedTargets.contains(target)) {
                continue;
            }
            Vector2f loc = objective.getLocation();
            CombatAssignmentType type = (Math.abs(loc.x) <= 600f && Math.abs(loc.y) <= 600f)
                    ? CombatAssignmentType.ASSAULT
                    : CombatAssignmentType.CAPTURE;
            taskManager.createAssignment(type, target, true);
        }
    }

    private void issueSurgeEliminateOrders(
            CombatEngineAPI engine,
            int side,
            CombatFleetManagerAPI friendlyFm,
            CombatFleetManagerAPI hostileFm,
            CombatTaskManagerAPI taskManager,
            List<ShipAPI> friendlyShips,
            List<ShipAPI> hostileShips,
            float spawnY,
            BalanceDecision decision) {
        List<ThreatCandidate> threats = rankHostileThreats(side, hostileFm, hostileShips, spawnY);
        if (threats.isEmpty()) {
            taskManager.setFullAssault(true);
            return;
        }

        taskManager.setFullAssault(false);
        taskManager.clearTasks();
        taskManager.clearEmptyWaypoints();

        ThreatCandidate primary = threats.get(0);
        currentFocusTarget[side] = primary.ship();

        AssignmentInfo primaryOrder = createWeightedOrder(taskManager, CombatAssignmentType.ASSAULT, primary.member(), 6.0f);

        AssignmentInfo secondaryOrder = null;
        if (threats.size() >= 2) {
            ThreatCandidate secondary = threats.get(1);
            secondaryOrder = createWeightedOrder(taskManager, CombatAssignmentType.ASSAULT, secondary.member(), 3.5f);
        } else {
            Vector2f rallyPoint = new Vector2f(primary.ship().getLocation());
            AssignmentTargetAPI waypoint = taskManager.createWaypoint2(rallyPoint, false);
            if (waypoint != null) {
                secondaryOrder = createWeightedOrder(taskManager, CombatAssignmentType.ASSAULT, waypoint, 2.5f);
            }
        }

        // 若因敌方占领 >= 3 个战略点触发反扑，同时抽调少量小船抢点以打破地图压制。
        AssignmentInfo recaptureOrder = null;
        int hostileObjs = side == 0 ? decision.enemyObjectives() : decision.playerObjectives();
        if (hostileObjs >= TacticalBalanceTracker.HOSTILE_OBJECTIVES_SURGE_THRESHOLD) {
            BattleObjectiveAPI hostileObj = pickClosestHostileObjective(engine, side);
            if (hostileObj != null) {
                recaptureOrder = createWeightedOrder(taskManager, CombatAssignmentType.CAPTURE, hostileObj, 2.0f);
            }
        }

        if (primaryOrder == null && secondaryOrder == null && recaptureOrder == null) {
            taskManager.setFullAssault(true);
            return;
        }

        int assigned = 0;
        for (ShipAPI ship : friendlyShips) {
            DeployedFleetMemberAPI dfm = friendlyFm.getDeployedFleetMember(ship);
            if (dfm == null) {
                continue;
            }
            if (recaptureOrder != null && ship.isFrigate() && assigned % 4 == 3) {
                taskManager.giveAssignment(dfm, recaptureOrder, true);
            } else if (primaryOrder != null && (secondaryOrder == null || assigned % 3 != 2)) {
                taskManager.giveAssignment(dfm, primaryOrder, true);
            } else if (secondaryOrder != null) {
                taskManager.giveAssignment(dfm, secondaryOrder, true);
            }
            assigned++;
        }

        if (pendingAnnounce[side]) {
            pendingAnnounce[side] = false;
            String targetName = primary.ship().getHullSpec() != null
                    ? primary.ship().getHullSpec().getHullName()
                    : primary.ship().getName();
            LOG.info(String.format(Locale.ROOT,
                    "[SectorBench] %s触发劣势反扑 (压力 %.2f, 敌占点 %d, 近25s损 %d vs %d DP): 船海围攻并标记消灭 [%s]",
                    side == 0 ? "绿方" : "红方",
                    side == 0 ? decision.playerPressure() : decision.enemyPressure(),
                    hostileObjs,
                    side == 0 ? decision.playerRecentLossDp() : decision.enemyRecentLossDp(),
                    side == 0 ? decision.enemyRecentLossDp() : decision.playerRecentLossDp(),
                    targetName));
        }
    }

    private static @Nullable BattleObjectiveAPI pickClosestHostileObjective(CombatEngineAPI engine, int defendingSide) {
        int hostileSide = 1 - defendingSide;
        BattleObjectiveAPI best = null;
        float bestScore = Float.MAX_VALUE;
        for (BattleObjectiveAPI obj : engine.getObjectives()) {
            if (obj.getOwner() != hostileSide) {
                continue;
            }
            // 优先抢回靠近己方半场的战略点。
            float y = obj.getLocation().y;
            float distBias = defendingSide == 0 ? y : -y;
            if (distBias < bestScore) {
                bestScore = distBias;
                best = obj;
            }
        }
        return best;
    }

    private static @Nullable AssignmentInfo createWeightedOrder(
                                                                CombatTaskManagerAPI taskManager,
                                                                CombatAssignmentType type,
                                                                @Nullable AssignmentTargetAPI target,
                                                                float weight) {
        if (target == null) {
            return null;
        }
        AssignmentInfo order = taskManager.createAssignment(type, target, true);
        if (order == null) {
            return null;
        }
        if (taskManager.getAssignmentInfoForTarget(target) == null) {
            return null;
        }
        taskManager.setAssignmentWeight(order, weight);
        return order;
    }

    private List<ThreatCandidate> rankHostileThreats(
            int defendingSide,
            CombatFleetManagerAPI hostileFm,
            List<ShipAPI> hostileShips,
            float spawnY) {
        List<ThreatCandidate> list = new ArrayList<>(hostileShips.size());
        float safeSpawnY = Math.max(500f, spawnY);
        for (ShipAPI hostile : hostileShips) {
            if (!hostile.isAlive() || hostile.isHulk() || hostile.getHitpoints() <= 0f) {
                continue;
            }
            DeployedFleetMemberAPI dfm = hostileFm.getDeployedFleetMember(hostile);
            if (dfm == null) {
                continue;
            }
            int dp = dfm.getMember() != null
                    ? Math.max(1, Math.round(dfm.getMember().getDeploymentPointsCost()))
                    : Math.max(1, hostile.getHullSpec().getFleetPoints());
            float y = hostile.getLocation().y;
            double intrusion = defendingSide == 0 ? (-y / safeSpawnY) : (y / safeSpawnY);
            double intrusionMult = 1.0 + Math.max(-0.3, Math.min(1.2, intrusion * 0.7));
            double hullMult = 0.5 + 0.5 * Math.max(0.0, Math.min(1.0, hostile.getHullLevel()));
            double score = dp * intrusionMult * hullMult;
            list.add(new ThreatCandidate(hostile, dfm, score));
        }
        list.sort(Comparator.comparingDouble(ThreatCandidate::threatScore).reversed());
        return list;
    }

}
