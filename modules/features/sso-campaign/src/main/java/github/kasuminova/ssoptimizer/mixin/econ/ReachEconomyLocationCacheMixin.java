package github.kasuminova.ssoptimizer.mixin.econ;

import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.util.ListMap;
import com.fs.starfarer.campaign.CampaignPlanet;
import github.kasuminova.ssoptimizer.common.campaign.econ.ReachEconomyLocationBridge;
import github.kasuminova.ssoptimizer.common.campaign.econ.ReachEconomyLocationState;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;

@Mixin(targets = GameMixinSignatures.ReachEconomy.TARGET_CLASS, remap = false)
public abstract class ReachEconomyLocationCacheMixin implements ReachEconomyLocationBridge {

    @Shadow
    private List<MarketAPI> markets;

    @Shadow
    private transient ListMap<MarketAPI>         locationToMarket;
    @Shadow
    private transient LinkedHashSet<LocationAPI> locationsWithMarkets;

    @Shadow
    private transient LinkedHashMap<String, MarketAPI> idToMarket;

    @Shadow
    private transient boolean locationCacheNeedsUpdate;

    @Unique
    private transient ReachEconomyLocationState ssoptimizer$locationState;

    @Unique
    private ReachEconomyLocationState ssoptimizer$ensureLocationState() {
        ReachEconomyLocationState state = this.ssoptimizer$locationState;
        if (state == null) {
            state = new ReachEconomyLocationState();
            this.ssoptimizer$locationState = state;
        }
        return state;
    }

    @Inject(
            method = GameMixinSignatures.ReachEconomy.UPDATE_LOCATION_MAP,
            at = @At("HEAD"),
            remap = false
    )
    private void ssoptimizer$recordLocationRebuildState(final CallbackInfo ci) {
        final boolean rebuilding = this.locationCacheNeedsUpdate
                || this.locationToMarket == null
                || this.idToMarket == null
                || this.locationsWithMarkets == null;
        if (rebuilding) {
            ssoptimizer$ensureLocationState().rebuildingLocationMap = true;
        } else if (this.ssoptimizer$locationState != null) {
            this.ssoptimizer$locationState.rebuildingLocationMap = false;
        }
    }

    @Inject(
            method = GameMixinSignatures.ReachEconomy.UPDATE_LOCATION_MAP,
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$snapshotDynamicMarkets(final CallbackInfo ci) {
        final ReachEconomyLocationState state = this.ssoptimizer$locationState;
        if (state == null || !state.rebuildingLocationMap) {
            return;
        }
        state.rebuildingLocationMap = false;
        if (state.nonPlanetMarkets == null) {
            state.nonPlanetMarkets = new ArrayList<>();
            state.nonPlanetLocations = new ArrayList<>();
        } else {
            state.nonPlanetMarkets.clear();
            state.nonPlanetLocations.clear();
        }
        if (this.markets == null) {
            return;
        }
        for (final MarketAPI market : this.markets) {
            if (market == null) {
                continue;
            }
            final SectorEntityToken primary = market.getPrimaryEntity();
            if (!(primary instanceof CampaignPlanet)) {
                state.nonPlanetMarkets.add(market);
                state.nonPlanetLocations.add(market.getContainingLocation());
            }
        }
    }

    @Override
    public void ssoptimizer$markLocationDirtyIfDynamicMoved() {
        if (this.locationCacheNeedsUpdate) {
            return;
        }
        final ReachEconomyLocationState state = this.ssoptimizer$locationState;
        final List<MarketAPI> dynamicMarkets = state != null ? state.nonPlanetMarkets : null;
        final List<LocationAPI> dynamicLocations = state != null ? state.nonPlanetLocations : null;
        if (dynamicMarkets == null || dynamicLocations == null) {
            this.locationCacheNeedsUpdate = true;
            return;
        }
        final int size = dynamicMarkets.size();
        for (int i = 0; i < size; i++) {
            if (dynamicMarkets.get(i).getContainingLocation() != dynamicLocations.get(i)) {
                this.locationCacheNeedsUpdate = true;
                return;
            }
        }
    }

    @Override
    public void ssoptimizer$markLocationDirty() {
        this.locationCacheNeedsUpdate = true;
    }

}
