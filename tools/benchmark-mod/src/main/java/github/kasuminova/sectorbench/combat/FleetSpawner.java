package github.kasuminova.sectorbench.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.BattleObjectiveAPI;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatFleetManagerAPI;
import com.fs.starfarer.api.combat.DeployedFleetMemberAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Personalities;
import github.kasuminova.sectorbench.config.BenchmarkConfig;
import github.kasuminova.sectorbench.metrics.HullQuotaPlanner;
import github.kasuminova.sectorbench.metrics.HullQuotaPlanner.HullBucket;
import github.kasuminova.sectorbench.metrics.TacticalBalanceTracker;
import github.kasuminova.sectorbench.metrics.TacticalBalanceTracker.BalanceDecision;
import github.kasuminova.sectorbench.metrics.TacticalBalanceTracker.SideMetrics;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class FleetSpawner {

    private static final Logger LOG = Global.getLogger(FleetSpawner.class);

    private static final int MAX_SPAWNS_NORMAL = 6;
    private static final int MAX_SPAWNS_SURGE  = 8;

    private static final int MAX_WRECK_REMOVALS_PER_FRAME = 8;

    private static final float[] BUCKET_Y_MULT = {1.16f, 1.04f, 0.92f, 0.82f};

    public record BattlefieldCounts(
            int activeDp,
            int playerDp,
            int enemyDp,
            boolean playerSurge,
            boolean enemySurge,
            int shipsAlive,
            int capitalsAlive,
            int cruisersAlive,
            int destroyersAlive,
            int frigatesAlive,
            int fighters,
            int wrecks,
            int projectiles,
            int missiles,
            int beams
    ) {
    }

    private final RosterPools pools;
    private final int[]       normalHullWeights;
    private final int[]       maxDpByBucket  = new int[HullQuotaPlanner.BUCKET_COUNT];
    private final Set<String> failedVariants = new HashSet<>();

    private final Map<String, Integer>   variantDpCache   = new HashMap<>();
    private final CaptainBuilder         captainBuilder   = new CaptainBuilder();
    private final TacticalBalanceTracker balanceTracker   = new TacticalBalanceTracker();
    private final TacticalDirector       tacticalDirector = new TacticalDirector();

    private final LinkedHashMap<ShipAPI, Integer> trackedWrecks = new LinkedHashMap<>();

    private final float spawnY;
    private final float spawnHalfSpan;
    private final float outOfBoundsX;
    private final float outOfBoundsY;
    private final float wreckRetentionRatio;

    private final int[][]     cursors   = new int[2][HullQuotaPlanner.BUCKET_COUNT];
    private final float[][]   spawnX    = new float[2][HullQuotaPlanner.BUCKET_COUNT];
    private final boolean[][] moveRight = new boolean[2][HullQuotaPlanner.BUCKET_COUNT];

    private boolean dpIndexInitialized;
    private boolean reservesCleared;
    private double  simElapsedSec;

    public FleetSpawner(RosterPools pools, BenchmarkConfig config) {
        this.pools = pools;
        this.normalHullWeights = config.hullWeights();
        this.spawnY = Math.min(2400f, config.mapHeight() * 0.20f);
        this.spawnHalfSpan = Math.min(3800f, config.mapWidth() * 0.38f);
        this.outOfBoundsX = config.mapWidth() * 1.8f;
        this.outOfBoundsY = config.mapHeight() * 1.8f;
        this.wreckRetentionRatio = config.wreckRetentionRatio();

        for (HullBucket bucket : HullBucket.values()) {
            int idx = bucket.index();
            int size = pools.variantsFor(bucket).size();
            cursors[0][idx] = 0;
            cursors[1][idx] = size > 1 ? size / 2 : 0;
            moveRight[0][idx] = (idx % 2 == 0);
            moveRight[1][idx] = (idx % 2 != 0);
        }
    }

    public int rosterPoolSize() {
        return pools.totalCount();
    }

    public void configureFleetManagers(CombatEngineAPI engine, int maxTargetDp) {
        ensureDpIndexInitialized();
        int perSideLimit = Math.max(4000, maxTargetDp * 2);
        for (int side = 0; side <= 1; side++) {
            CombatFleetManagerAPI fm = engine.getFleetManager(side);
            fm.setSuppressDeploymentMessages(true);
            fm.setCanForceShipsToEngageWhenBattleClearlyLost(true);
            fm.setMaxStrength(perSideLimit);
            fm.getTaskManager(false).setPreventFullRetreat(true);
        }
    }

    public BattlefieldCounts update(CombatEngineAPI engine, int targetTotalDp, float simDeltaSec) {
        ensureDpIndexInitialized();
        simElapsedSec += Math.max(0f, simDeltaSec);

        CombatFleetManagerAPI playerFm = engine.getFleetManager(0);
        CombatFleetManagerAPI enemyFm = engine.getFleetManager(1);
        int perSideLimit = Math.max(4000, targetTotalDp * 2);
        if (playerFm.getMaxStrength() < perSideLimit) {
            playerFm.setMaxStrength(perSideLimit);
        }
        if (enemyFm.getMaxStrength() < perSideLimit) {
            enemyFm.setMaxStrength(perSideLimit);
        }

        List<ShipAPI> ships = engine.getShips();
        int[] playerClassDp = new int[HullQuotaPlanner.BUCKET_COUNT];
        int[] enemyClassDp = new int[HullQuotaPlanner.BUCKET_COUNT];
        int[] aliveByBucket = new int[HullQuotaPlanner.BUCKET_COUNT];
        List<ShipAPI> playerAlive = new ArrayList<>();
        List<ShipAPI> enemyAlive = new ArrayList<>();
        Set<ShipAPI> presentWrecks = new HashSet<>();

        double playerEffDp = 0.0;
        double enemyEffDp = 0.0;
        double playerWeightedY = 0.0;
        double enemyWeightedY = 0.0;
        int fighters = 0;

        for (ShipAPI ship : ships) {
            if (ship.isShuttlePod()) {
                continue;
            }
            if (ship.isFighter()) {
                if (ship.isAlive() && !ship.isHulk()) {
                    fighters++;
                }
                continue;
            }

            Vector2f loc = ship.getLocation();
            if (Math.abs(loc.x) >= outOfBoundsX || Math.abs(loc.y) >= outOfBoundsY) {
                removeShipWithModules(engine, ship);
                continue;
            }

            boolean alive = ship.isAlive() && !ship.isHulk() && ship.getHitpoints() > 0f;
            if (alive) {
                if (ship.isRetreating()) {
                    ship.setRetreating(false, false);
                }
                if (ship.getParentStation() == null) {
                    int owner = ship.getOwner();
                    CombatFleetManagerAPI fm = ownerFm(owner, playerFm, enemyFm);
                    ensureCaptainAssigned(ship, fm);
                    HullBucket bucket = RosterPools.bucketOf(ship.getHullSize());
                    aliveByBucket[bucket.index()]++;
                    int dp = resolveShipDp(ship, fm);
                    double hullFactor = 0.4 + 0.6 * Math.max(0.0, Math.min(1.0, ship.getHullLevel()));
                    if (owner == 0) {
                        playerClassDp[bucket.index()] += dp;
                        playerEffDp += dp * hullFactor;
                        playerWeightedY += loc.y * dp;
                        playerAlive.add(ship);
                    } else if (owner == 1) {
                        enemyClassDp[bucket.index()] += dp;
                        enemyEffDp += dp * hullFactor;
                        enemyWeightedY += loc.y * dp;
                        enemyAlive.add(ship);
                    }
                }
            } else if (ship.getParentStation() == null) {
                presentWrecks.add(ship);
                if (!trackedWrecks.containsKey(ship)) {
                    int owner = ship.getOwner();
                    int wreckDp = resolveShipDp(ship, ownerFm(owner, playerFm, enemyFm));
                    trackedWrecks.put(ship, wreckDp);
                    balanceTracker.recordLoss(simElapsedSec, owner, wreckDp);
                }
            }
        }

        int wrecks = pruneOldestWrecks(engine, presentWrecks, targetTotalDp);

        int playerObjectives = 0;
        int enemyObjectives = 0;
        for (BattleObjectiveAPI obj : engine.getObjectives()) {
            if (obj.getOwner() == 0) {
                playerObjectives++;
            } else if (obj.getOwner() == 1) {
                enemyObjectives++;
            }
        }

        int sideTargetDp = Math.max(50, targetTotalDp / 2);
        int prePlayerDp = sum(playerClassDp);
        int preEnemyDp = sum(enemyClassDp);
        SideMetrics playerMetrics = new SideMetrics(
                prePlayerDp,
                playerEffDp,
                prePlayerDp > 0 ? playerWeightedY / prePlayerDp : -spawnY,
                playerObjectives);
        SideMetrics enemyMetrics = new SideMetrics(
                preEnemyDp,
                enemyEffDp,
                preEnemyDp > 0 ? enemyWeightedY / preEnemyDp : spawnY,
                enemyObjectives);

        BalanceDecision decision = balanceTracker.evaluate(
                simElapsedSec, sideTargetDp, spawnY, playerMetrics, enemyMetrics);

        spawnSideToTarget(playerFm, 0, playerClassDp, aliveByBucket, playerAlive, sideTargetDp, decision.playerSurge());
        spawnSideToTarget(enemyFm, 1, enemyClassDp, aliveByBucket, enemyAlive, sideTargetDp, decision.enemySurge());

        int playerDp = sum(playerClassDp);
        int enemyDp = sum(enemyClassDp);
        int shipsAlive = sum(aliveByBucket);

        if (!reservesCleared && playerDp > 0 && enemyDp > 0) {
            clearInitialReserves(engine);
            reservesCleared = true;
        }

        tacticalDirector.apply(engine, decision, playerAlive, enemyAlive, spawnY, simDeltaSec);

        return new BattlefieldCounts(
                playerDp + enemyDp,
                playerDp,
                enemyDp,
                decision.playerSurge(),
                decision.enemySurge(),
                shipsAlive,
                aliveByBucket[HullBucket.CAPITAL.index()],
                aliveByBucket[HullBucket.CRUISER.index()],
                aliveByBucket[HullBucket.DESTROYER.index()],
                aliveByBucket[HullBucket.FRIGATE.index()],
                fighters,
                wrecks,
                engine.getProjectiles().size(),
                engine.getMissiles().size(),
                engine.getBeams().size());
    }

    private void ensureDpIndexInitialized() {
        if (dpIndexInitialized) {
            return;
        }
        dpIndexInitialized = true;
        for (HullBucket bucket : HullBucket.values()) {
            int maxDp = 1;
            for (String variantId : pools.variantsFor(bucket)) {
                int dp = resolveVariantDp(variantId);
                variantDpCache.put(variantId, dp);
                if (dp > maxDp) {
                    maxDp = dp;
                }
            }
            maxDpByBucket[bucket.index()] = maxDp;
        }
    }

    private int resolveVariantDp(String variantId) {
        Integer cached = variantDpCache.get(variantId);
        if (cached != null) {
            return cached;
        }
        try {
            ShipVariantAPI variant = Global.getSettings().getVariant(variantId);
            if (variant != null && variant.getHullSpec() != null) {
                int fp = variant.getHullSpec().getFleetPoints();
                if (fp > 0) {
                    variantDpCache.put(variantId, fp);
                    return fp;
                }
            }
        } catch (RuntimeException e) {
            LOG.debug("读取变体基础 DP 失败: " + variantId, e);
        }
        return 10;
    }

    private int pruneOldestWrecks(CombatEngineAPI engine, Set<ShipAPI> presentWrecks, int targetTotalDp) {
        trackedWrecks.keySet().retainAll(presentWrecks);
        int maxWreckDp = Math.max(0, Math.round(targetTotalDp * wreckRetentionRatio));

        int totalWreckDp = 0;
        for (int dp : trackedWrecks.values()) {
            totalWreckDp += dp;
        }

        int removedThisFrame = 0;
        Iterator<Map.Entry<ShipAPI, Integer>> it = trackedWrecks.entrySet().iterator();
        while (totalWreckDp > maxWreckDp && it.hasNext() && removedThisFrame < MAX_WRECK_REMOVALS_PER_FRAME) {
            Map.Entry<ShipAPI, Integer> oldest = it.next();
            it.remove();
            totalWreckDp -= oldest.getValue();
            removeShipWithModules(engine, oldest.getKey());
            removedThisFrame++;
        }
        return trackedWrecks.size();
    }

    private static void removeShipWithModules(CombatEngineAPI engine, ShipAPI ship) {
        List<ShipAPI> modules = ship.getChildModulesCopy();
        if (modules != null) {
            for (ShipAPI module : modules) {
                if (module != null) {
                    engine.removeEntity(module);
                }
            }
        }
        engine.removeEntity(ship);
    }

    private void clearInitialReserves(CombatEngineAPI engine) {
        for (int side = 0; side <= 1; side++) {
            CombatFleetManagerAPI fm = engine.getFleetManager(side);
            List<FleetMemberAPI> reserves = new ArrayList<>(fm.getReservesCopy());
            for (FleetMemberAPI member : reserves) {
                fm.removeFromReserves(member);
            }
        }
    }

    private void spawnSideToTarget(CombatFleetManagerAPI fm,
                                   int owner,
                                   int[] classDp,
                                   int[] aliveByBucket,
                                   List<ShipAPI> aliveList,
                                   int sideTargetDp,
                                   boolean surgeActive) {
        boolean[] available = computeAvailableBuckets();
        int[] weights = surgeActive ? TacticalBalanceTracker.SWARM_SURGE_WEIGHTS : normalHullWeights;
        int maxSpawns = surgeActive ? MAX_SPAWNS_SURGE : MAX_SPAWNS_NORMAL;
        float yAdvanceFactor = surgeActive ? 0.88f : 1.0f;

        int spawnedThisFrame = 0;
        int failuresThisFrame = 0;

        while (spawnedThisFrame < maxSpawns && failuresThisFrame < 12) {
            HullBucket chosen = HullQuotaPlanner.pickNextBucket(sideTargetDp, classDp, weights, available);
            if (chosen == null) {
                break;
            }
            String variantId = nextUsableVariant(owner, chosen);
            if (variantId == null) {
                available[chosen.index()] = false;
                continue;
            }

            try {
                float x = spawnX[owner][chosen.index()];
                float yBase = spawnY * BUCKET_Y_MULT[chosen.index()] * yAdvanceFactor;
                float y = owner == 0 ? -yBase : yBase;
                float facing = owner == 0 ? 90f : 270f;
                int expectedDp = resolveVariantDp(variantId);
                int bucketMaxDp = Math.max(expectedDp, maxDpByBucket[chosen.index()]);
                PersonAPI captain = captainBuilder.createCaptain(variantId, expectedDp, bucketMaxDp);
                if (surgeActive) {
                    captain.setPersonality(Personalities.RECKLESS);
                }

                ShipAPI ship = fm.spawnShipOrWing(variantId, new Vector2f(x, y), facing, 0.6f, captain);
                if (ship == null) {
                    failedVariants.add(variantId);
                    failuresThisFrame++;
                    LOG.warn("生成变体返回 null，已加入跳过列表: " + variantId);
                    continue;
                }
                if (ship.getCaptain() != captain) {
                    ship.setCaptain(captain);
                }
                if (ship.getFleetMember() != null && ship.getFleetMember().getCaptain() != captain) {
                    ship.getFleetMember().setCaptain(captain);
                }
                advanceSpawnCursor(owner, chosen.index(), Math.max(70f, ship.getCollisionRadius()));
                int dp = resolveShipDp(ship, fm);
                HullBucket actualBucket = RosterPools.bucketOf(ship.getHullSize());
                classDp[actualBucket.index()] += dp;
                aliveByBucket[actualBucket.index()]++;
                aliveList.add(ship);
                spawnedThisFrame++;
            } catch (RuntimeException e) {
                failedVariants.add(variantId);
                failuresThisFrame++;
                LOG.warn("生成变体失败，已跳过: " + variantId, e);
            }
        }
    }

    private boolean[] computeAvailableBuckets() {
        boolean[] available = new boolean[HullQuotaPlanner.BUCKET_COUNT];
        for (HullBucket bucket : HullBucket.values()) {
            List<String> list = pools.variantsFor(bucket);
            for (String id : list) {
                if (!failedVariants.contains(id)) {
                    available[bucket.index()] = true;
                    break;
                }
            }
        }
        return available;
    }

    private @Nullable String nextUsableVariant(int owner, HullBucket bucket) {
        List<String> list = pools.variantsFor(bucket);
        int size = list.size();
        if (size == 0) {
            return null;
        }
        int idx = bucket.index();
        for (int scanned = 0; scanned < size; scanned++) {
            String candidate = list.get(cursors[owner][idx] % size);
            cursors[owner][idx] = (cursors[owner][idx] + 1) % size;
            if (!failedVariants.contains(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private void advanceSpawnCursor(int owner, int bucketIdx, float collisionRadius) {
        float step = Math.min(spawnHalfSpan, collisionRadius * 2.8f);
        if (moveRight[owner][bucketIdx]) {
            spawnX[owner][bucketIdx] += step;
            if (spawnX[owner][bucketIdx] >= spawnHalfSpan) {
                spawnX[owner][bucketIdx] = Math.max(-spawnHalfSpan, spawnHalfSpan - step * 0.5f);
                moveRight[owner][bucketIdx] = false;
            }
        } else {
            spawnX[owner][bucketIdx] -= step;
            if (spawnX[owner][bucketIdx] <= -spawnHalfSpan) {
                spawnX[owner][bucketIdx] = Math.min(spawnHalfSpan, -spawnHalfSpan + step * 0.5f);
                moveRight[owner][bucketIdx] = true;
            }
        }
    }

    private void ensureCaptainAssigned(ShipAPI ship, CombatFleetManagerAPI fm) {
        PersonAPI current = ship.getCaptain();
        if (current != null && !current.isDefault()
                && current.getPortraitSprite() != null && !current.getPortraitSprite().isBlank()) {
            return;
        }
        String variantId = ship.getVariant() != null ? ship.getVariant().getHullVariantId() : null;
        if (variantId == null || variantId.isBlank()) {
            return;
        }
        HullBucket bucket = RosterPools.bucketOf(ship.getHullSize());
        int shipDp = resolveShipDp(ship, fm);
        int bucketMaxDp = Math.max(shipDp, maxDpByBucket[bucket.index()]);
        PersonAPI captain = captainBuilder.createCaptain(variantId, shipDp, bucketMaxDp);
        ship.setCaptain(captain);
        if (ship.getFleetMember() != null) {
            ship.getFleetMember().setCaptain(captain);
        }
    }

    private static CombatFleetManagerAPI ownerFm(int owner, CombatFleetManagerAPI playerFm, CombatFleetManagerAPI enemyFm) {
        return owner == 0 ? playerFm : enemyFm;
    }

    private static int sum(int[] values) {
        int total = 0;
        for (int v : values) {
            total += v;
        }
        return total;
    }

    private static int resolveShipDp(ShipAPI ship, CombatFleetManagerAPI fm) {
        DeployedFleetMemberAPI deployed = fm.getDeployedFleetMemberEvenIfDisabled(ship);
        if (deployed != null && deployed.getMember() != null) {
            int cost = Math.round(deployed.getMember().getDeploymentPointsCost());
            if (cost > 0) {
                return cost;
            }
            int supplies = Math.round(deployed.getMember().getDeploymentCostSupplies());
            if (supplies > 0) {
                return supplies;
            }
        }
        return Math.max(1, ship.getHullSpec().getFleetPoints());
    }

}
