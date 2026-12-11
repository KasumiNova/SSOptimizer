package github.kasuminova.ssoptimizer.mixin.econ;

import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.util.ListMap;
import com.fs.starfarer.campaign.CampaignPlanet;
import github.kasuminova.ssoptimizer.common.campaign.econ.ReachEconomyLocationBridge;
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
    private transient ListMap<MarketAPI> locationToMarket;
    @Shadow
    private transient LinkedHashSet<LocationAPI> locationsWithMarkets;
    @Shadow
    private transient LinkedHashMap<String, MarketAPI> idToMarket;
    @Shadow
    private transient boolean locationCacheNeedsUpdate;

    @Unique
    private transient boolean ssoptimizer$rebuildingLocationMap;
    @Unique
    private transient List<MarketAPI> ssoptimizer$nonPlanetMarkets;
    @Unique
    private transient List<LocationAPI> ssoptimizer$nonPlanetLocations;

    @Inject(method = GameMixinSignatures.ReachEconomy.UPDATE_LOCATION_MAP,
            at = @At("HEAD"), remap = false)
    private void ssoptimizer$recordLocationRebuildState(final CallbackInfo ci) {
        this.ssoptimizer$rebuildingLocationMap = this.locationCacheNeedsUpdate
                || this.locationToMarket == null
                || this.idToMarket == null
                || this.locationsWithMarkets == null;
    }

    @Inject(method = GameMixinSignatures.ReachEconomy.UPDATE_LOCATION_MAP,
            at = @At("RETURN"), remap = false)
    private void ssoptimizer$snapshotDynamicMarkets(final CallbackInfo ci) {
        if (!this.ssoptimizer$rebuildingLocationMap) {
            return;
        }
        this.ssoptimizer$rebuildingLocationMap = false;
        if (this.ssoptimizer$nonPlanetMarkets == null) {
            this.ssoptimizer$nonPlanetMarkets = new ArrayList<>();
            this.ssoptimizer$nonPlanetLocations = new ArrayList<>();
        } else {
            this.ssoptimizer$nonPlanetMarkets.clear();
            this.ssoptimizer$nonPlanetLocations.clear();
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
                this.ssoptimizer$nonPlanetMarkets.add(market);
                this.ssoptimizer$nonPlanetLocations.add(market.getContainingLocation());
            }
        }
    }

    @Override
    public void ssoptimizer$markLocationDirtyIfDynamicMoved() {
        if (this.locationCacheNeedsUpdate) {
            return;
        }
        final List<MarketAPI> dynamicMarkets = this.ssoptimizer$nonPlanetMarkets;
        final List<LocationAPI> dynamicLocations = this.ssoptimizer$nonPlanetLocations;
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
