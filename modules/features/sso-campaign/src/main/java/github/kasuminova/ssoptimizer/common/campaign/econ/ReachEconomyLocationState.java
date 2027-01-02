package github.kasuminova.ssoptimizer.common.campaign.econ;

import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;

import java.util.List;

public final class ReachEconomyLocationState {

    public boolean           rebuildingLocationMap;
    public List<MarketAPI>   nonPlanetMarkets;
    public List<LocationAPI> nonPlanetLocations;

}
