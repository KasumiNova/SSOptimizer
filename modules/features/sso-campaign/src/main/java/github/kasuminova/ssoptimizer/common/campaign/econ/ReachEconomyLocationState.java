package github.kasuminova.ssoptimizer.common.campaign.econ;

import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import org.jspecify.annotations.Nullable;

import java.util.List;

public final class ReachEconomyLocationState {

    public boolean rebuildingLocationMap;

    public @Nullable List<MarketAPI> nonPlanetMarkets;

    public @Nullable List<@Nullable LocationAPI> nonPlanetLocations;

}
