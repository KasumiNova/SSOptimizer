package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.graphics.particle.DynamicParticleGroup;
import com.fs.graphics.util.Fader;
import com.fs.profiler.Profiler;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SpawnPointPlugin;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.campaign.BackgroundAndStars;
import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.BaseLocation;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignEntity;
import com.fs.starfarer.campaign.CampaignListener;
import com.fs.starfarer.campaign.CampaignOrbitalStation;
import com.fs.starfarer.campaign.StarSystem;
import com.fs.starfarer.campaign.fleet.Battle;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.rules.Memory;
import com.fs.starfarer.prototype.Utils;
import com.fs.starfarer.util.InputEventList;
import com.fs.util.container.repo.ObjectRepository;
import github.kasuminova.ssoptimizer.common.campaign.CombatPairingGridHelper;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Mixin(targets = GameMixinSignatures.BaseLocation.TARGET_CLASS, remap = false)
public abstract class BaseLocationCombatPairingMixin {

    @Shadow
    private ObjectRepository       objects;
    @Shadow
    private List<SpawnPointPlugin> spawnPoints;

    @Shadow
    private transient @Nullable Map<String, SectorEntityToken> idToEntity;

    @Shadow
    private @Nullable BackgroundAndStars background;
    @Shadow
    private DynamicParticleGroup         hitParticles;

    @Shadow
    private Color lightColor;
    @Shadow
    private Fader lightHeight;

    @Shadow
    private long lastPlayerVisitTimestamp;

    @Shadow
    private @Nullable Memory memory;

    @Shadow
    public abstract void executeAdds();

    @Shadow
    public abstract void executeRemoves();

    @Shadow
    public abstract boolean isCurrentLocation();

    @Shadow
    public abstract void removeObject(Object entity);

    @Overwrite(remap = false)
    @SuppressWarnings("unchecked")
    public void advance(final float amount, final InputEventList input) {
        final BaseLocation self = (BaseLocation) (Object) this;
        final CampaignEngine engine = CampaignEngine.getInstance();

        if (!engine.isPaused()) {
            if (this.memory != null) {
                this.memory.advance(amount);
            }

            this.idToEntity = null;
            this.lightHeight.advance(engine.getClock().convertToDays(amount));
            if (this.background != null && this.isCurrentLocation()) {
                this.background.advance(amount);
            }

            this.hitParticles.advance(amount);
            this.executeAdds();
            this.executeRemoves();
            Profiler.begin("Entity advance");

            for (final CampaignEntity entity : new ArrayList<CampaignEntity>(this.objects.getList(CampaignEntity.class))) {
                if (entity.isExpired()) {
                    this.removeObject(entity);
                } else {
                    entity.setContainingLocation(self);
                    ssoptimizer$updateEntityLightSource(self, entity);
                    entity.advance(amount);
                    if (entity.getOrbit() != null) {
                        entity.getOrbit().advance(amount);
                    }
                    ssoptimizer$integratePosition(entity.getLocation(), entity.getVelocity(), amount);
                    if (entity.getIndicator() != null) {
                        entity.getIndicator().advance(amount);
                    }
                }
            }

            Profiler.end();
            Profiler.begin("LocationTokens advance");

            for (final BaseLocation.LocationToken token : new ArrayList<BaseLocation.LocationToken>(
                    this.objects.getList(BaseLocation.LocationToken.class))) {
                if (token.getOrbit() != null) {
                    token.getOrbit().advance(amount);
                }
                ssoptimizer$integratePosition(token.getLocation(), token.getVelocity(), amount);
            }

            Profiler.end();
            Profiler.begin("Adds and removes");
            this.executeAdds();
            this.executeRemoves();
            Profiler.end();
            if (amount <= 0.0F) {
                return;
            }

            Profiler.begin("Checking combat initiation");
            final boolean[] encounterStarted = {false};
            final List<CampaignFleet> fleets = this.objects.getList(CampaignFleet.class);
            ssoptimizer$checkFleetCombatPairs(fleets, encounterStarted);

            Profiler.end();
            Profiler.begin("Checking station interaction");
            ssoptimizer$checkStationInteractions(engine, fleets);

            Profiler.end();
            Profiler.begin("Player combat initiation");
            ssoptimizer$checkPlayerEntityInteraction(engine, encounterStarted);

            Profiler.end();
            Profiler.begin("Spawn points (obsolete)");
            for (final SpawnPointPlugin spawnPoint : this.spawnPoints) {
                spawnPoint.advance(engine, self);
            }
            Profiler.end();
        }

        if ((Object) this == engine.getCurrentLocation()) {
            this.lastPlayerVisitTimestamp = engine.getClock().getTimestamp();
        }
    }

    @Unique
    private void ssoptimizer$updateEntityLightSource(final BaseLocation self, final CampaignEntity entity) {
        final MemoryAPI entityMemory = entity.getMemoryWithoutUpdate();
        if (entityMemory != null && !entityMemory.isEmpty()) {
            final SectorEntityToken lightSourceOverride = (SectorEntityToken) entityMemory.get("$lightSourceOverride");
            final Color lightColorOverride = (Color) entityMemory.get("$lightColorOverride");
            if (lightSourceOverride != null && lightColorOverride != null) {
                entity.setLightSource(lightSourceOverride, lightColorOverride);
                return;
            }
        }
        if (self instanceof StarSystem starSystem) {
            Object lightSource = starSystem.getCenter();
            if (entity.getOrbitFocus() instanceof PlanetAPI planet) {
                if (planet.isStar()) {
                    lightSource = planet;
                } else if (planet.getOrbitFocus() instanceof PlanetAPI parent && parent.isStar()) {
                    lightSource = parent;
                }
            }
            Color entityLightColor = this.lightColor;
            if (lightSource instanceof PlanetAPI star && star.getLightColorOverrideIfStar() != null) {
                entityLightColor = star.getLightColorOverrideIfStar();
            }
            entity.setLightSource((SectorEntityToken) lightSource, entityLightColor);
            return;
        }
        entity.setLightSource(null, this.lightColor);
    }

    @Unique
    private static void ssoptimizer$integratePosition(final Vector2f location,
                                                      final Vector2f velocity,
                                                      final float amount) {
        location.x += velocity.x * amount;
        location.y += velocity.y * amount;
    }

    @Unique
    private void ssoptimizer$checkFleetCombatPairs(final List<CampaignFleet> fleets,
                                                   final boolean[] encounterStarted) {
        final int fleetCount = fleets.size();
        if (CombatPairingGridHelper.isEnabled() && fleetCount >= 2) {
            final float[] xs = new float[fleetCount];
            final float[] ys = new float[fleetCount];
            final boolean[] inBattle = new boolean[fleetCount];
            float maxSelectionSize = 0.0F;
            for (int i = 0; i < fleetCount; i++) {
                final CampaignFleet fleet = fleets.get(i);
                xs[i] = fleet.getLocation().x;
                ys[i] = fleet.getLocation().y;
                inBattle[i] = fleet.getBattle() != null;
                maxSelectionSize = Math.max(maxSelectionSize, fleet.getSelectionSize());
            }
            CombatPairingGridHelper.forEachCandidatePair(
                    xs, ys, inBattle, 2.0F * maxSelectionSize + 1000.0F,
                    index -> fleets.get(index).getBattle() != null,
                    new CombatPairingGridHelper.PairExaminer() {

                        @Override
                        public boolean canLead(final int index) {
                            return fleets.get(index).canBeEngaged();
                        }

                        @Override
                        public void examine(final int first, final int second) {
                            ssoptimizer$checkCombatPair(fleets.get(first), fleets.get(second), encounterStarted);
                        }

                    });
            return;
        }
        for (int i = 0; i < fleetCount; i++) {
            final CampaignFleet fleetA = fleets.get(i);
            if (!fleetA.canBeEngaged()) {
                continue;
            }
            for (int j = i + 1; j < fleetCount; j++) {
                ssoptimizer$checkCombatPair(fleetA, fleets.get(j), encounterStarted);
            }
        }
    }

    @Unique
    @SuppressWarnings("unchecked")
    private void ssoptimizer$checkStationInteractions(final CampaignEngine engine,
                                                      final List<CampaignFleet> fleets) {
        final List<CampaignOrbitalStation> stations = this.objects.getList(CampaignOrbitalStation.class);
        for (int i = 0; i < fleets.size(); i++) {
            final CampaignFleet fleet = fleets.get(i);
            if (!fleet.canBeEngaged()) {
                continue;
            }
            for (int s = 0; s < stations.size(); s++) {
                final CampaignOrbitalStation station = stations.get(s);
                final float dist = Utils.getDistance(fleet.getLocation(), station.getLocation());
                final float maxDist = fleet.getSelectionSize() + station.getSelectionSize();
                if (fleet.getInteractionTarget() == station && dist < maxDist) {
                    final CampaignListener listener = engine.getListener();
                    final CampaignFleet playerFleet = engine.getPlayerFleet();
                    if (fleet.isPlayerFleet() && listener != null) {
                        listener.startEncounterInvolvingPlayerFleet(playerFleet, station);
                    }
                }
            }
        }
    }

    @Unique
    @SuppressWarnings("unchecked")
    private void ssoptimizer$checkPlayerEntityInteraction(final CampaignEngine engine,
                                                          final boolean[] encounterStarted) {
        final CampaignFleet playerFleet = engine.getPlayerFleet();
        if (encounterStarted[0] || playerFleet.getInteractionTarget() == null || !playerFleet.canBeEngaged()) {
            return;
        }
        final List<BaseCampaignEntity> entities = this.objects.getList(BaseCampaignEntity.class);
        for (final BaseCampaignEntity entity : new ArrayList<>(entities)) {
            if (entity instanceof CampaignFleet fleet && !fleet.canBeEngaged()) {
                continue;
            }
            final float dist = Utils.getDistance(playerFleet.getLocation(), entity.getLocation());
            final float maxDist = playerFleet.getSelectionSize() + entity.getRadius();
            if (playerFleet.getInteractionTarget() == entity && dist < maxDist) {
                final CampaignListener listener = engine.getListener();
                if (listener != null && !encounterStarted[0]) {
                    listener.startEncounterInvolvingPlayerFleet(playerFleet, entity);
                    encounterStarted[0] = true;
                }
            }
        }
    }

    @Unique
    private static boolean ssoptimizer$tryJoinExistingBattle(final CampaignFleet fleetA,
                                                             final CampaignFleet fleetB,
                                                             final boolean allowNonStation,
                                                             final boolean playerInvolved) {
        final BattleAPI battleA = fleetA.getBattle();
        final BattleAPI battleB = fleetB.getBattle();
        if ((battleA != null) == (battleB != null)) {
            return false;
        }
        final BattleAPI battle = battleA != null ? battleA : battleB;
        final CampaignFleet candidate = battleA != null ? fleetB : fleetA;
        if (battle == null) {
            return false;
        }
        final CampaignFleetAPI closestInvolved = battle.getClosestInvolvedFleetTo(candidate);
        if (closestInvolved == null) {
            return false;
        }
        if (candidate.isStationMode()) {
            if (Misc.isStationInSupportRange(closestInvolved, candidate) && battle.canJoin(candidate)) {
                battle.join(candidate);
                return true;
            }
            return false;
        }
        if (!allowNonStation) {
            return false;
        }
        final float distToClosest = Utils.getDistance(closestInvolved.getLocation(), candidate.getLocation());
        if (distToClosest < closestInvolved.getRadius() + candidate.getRadius()
                && !playerInvolved
                && candidate.getAI() != null
                && candidate.getAI().wantsToJoin(battle, false)
                && battle.canJoin(candidate)) {
            battle.join(candidate);
            return true;
        }
        return false;
    }

    @Unique
    private void ssoptimizer$checkCombatPair(final CampaignFleet fleetA, final CampaignFleet fleetB,
                                             final boolean[] encounterFired) {
        if (!fleetB.canBeEngaged()) {
            return;
        }

        final float dist = Utils.getDistance(fleetA.getLocation(), fleetB.getLocation());
        float maxDist = fleetA.getSelectionSize() + fleetB.getSelectionSize();
        if (CampaignEngine.getInstance().isInFastAdvance()) {
            maxDist += 1000.0F;
        }

        if (ssoptimizer$tryJoinExistingBattle(fleetA, fleetB, false, false)) {
            return;
        }

        if (fleetA.getInteractionTarget() != fleetB && fleetB.getInteractionTarget() != fleetA) {
            return;
        }
        final boolean playerInvolved = fleetA.isPlayerFleet() || fleetB.isPlayerFleet();
        // 保留原版调用以维持潜在副作用一致。
        Utils.getDistance(Global.getSector().getPlayerFleet().getLocation(), fleetA.getLocation());
        if (ssoptimizer$tryJoinExistingBattle(fleetA, fleetB, true, playerInvolved)) {
            return;
        }

        if (dist >= maxDist || fleetA.getFaction() == fleetB.getFaction()) {
            return;
        }
        final CampaignListener listener = CampaignEngine.getInstance().getListener();
        final CampaignFleet playerFleet = CampaignEngine.getInstance().getPlayerFleet();
        boolean hostile = fleetA.getAI() != null && fleetA.getAI().isHostileTo(fleetB);
        hostile |= fleetB.getAI() != null && fleetB.getAI().isHostileTo(fleetA);
        if (playerInvolved && listener != null && !encounterFired[0]) {
            final CampaignFleet otherFleet = fleetA.isPlayerFleet() ? fleetB : fleetA;
            if (otherFleet.getAI() != null) {
                otherFleet.getAI().notifyInteractedWith(playerFleet);
            }
            listener.startEncounterInvolvingPlayerFleet(playerFleet, otherFleet);
            encounterFired[0] = true;
        } else if (!playerInvolved
                && (fleetA.getFaction().isAtBest(fleetB.getFaction(), RepLevel.HOSTILE) || hostile)
                && (!fleetA.isStationMode() || !fleetB.isStationMode())) {
            if (fleetA.getAI() != null) {
                fleetA.getAI().notifyInteractedWith(fleetB);
            }
            if (fleetB.getAI() != null) {
                fleetB.getAI().notifyInteractedWith(fleetA);
            }
            if (fleetA.getBattle() == null && fleetB.getBattle() == null) {
                new Battle(fleetA, fleetB);
            }
        }
    }

}
