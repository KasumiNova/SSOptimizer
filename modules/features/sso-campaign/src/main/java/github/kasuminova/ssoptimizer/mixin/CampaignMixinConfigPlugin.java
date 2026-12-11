package github.kasuminova.ssoptimizer.mixin;

import java.util.Map;

public final class CampaignMixinConfigPlugin extends AbstractSsoMixinConfigPlugin {
    private static final Map<String, String> DISABLE_KEYS = Map.ofEntries(
            Map.entry("campaign.HullVariantSpecCampaignModsMixin", "campaignhullmodfilter"),
            Map.entry("campaign.CampaignFleetHullModFilterMixin", "campaignhullmodfilter"),
            Map.entry("campaign.BaseLocationTagIndexMixin", "locationtagindex"),
            Map.entry("campaign.BaseCampaignEntityTagIndexMixin", "locationtagindex"),
            Map.entry("campaign.BaseLocationPausedDedupMixin", "locationpauseddedup"),
            Map.entry("campaign.BaseCampaignEntityScimFastPathMixin", "staticentityscim"),
            Map.entry("campaign.CampaignFleetViewTravelSpeedMixin", "fleetviewtravelspeed"),
            Map.entry("campaign.CampaignFleetMemberViewTravelSpeedMixin", "fleetviewtravelspeed"),
            Map.entry("campaign.TimeoutTrackerMapAdvanceMixin", "timeouttrackermap"),
            Map.entry("econ.ReachEconomyLocationCacheMixin", "reacheconomylocationcache"),
            Map.entry("econ.EconomyLocationCacheMixin", "reacheconomylocationcache"),
            Map.entry("econ.MarketLocationDirtyMixin", "reacheconomylocationcache"),
            Map.entry("econ.BaseCampaignEntityLocationDirtyMixin", "reacheconomylocationcache"),
            Map.entry("econ.MarketAdvanceOptMixin", "marketadvanceopt"),
            Map.entry("econ.BaseCampaignEntityPlanetMarketMixin", "planetmarketthrottle"),
            Map.entry("econ.BaseIndustryDisruptedMixin", "marketadvanceopt"),
            Map.entry("econ.MutableStatWithTempModsProbeMixin", "marketadvanceopt"),
            Map.entry("campaign.CharacterStatsEffectsCacheMixin", "characterstatscache"),
            Map.entry("campaign.CampaignFleetUpdateCountsMixin", "fleetupdatecounts"),
            Map.entry("campaign.FleetDataMembershipVersionMixin", "fleetupdatecounts"),
            Map.entry("campaign.DModManagerCacheMixin", "dmodcountcache"),
            Map.entry("campaign.CampaignEngineFrameMixin", "tacticalaicache"),
            Map.entry("campaign.CampaignFleetStrengthCacheMixin", "tacticalaicache"),
            Map.entry("campaign.TacticalModuleStrengthCacheMixin", "tacticalaicache"),
            Map.entry("campaign.TacticalModuleRangeCullMixin", "tacticalairangecull"),
            Map.entry("campaign.HullVariantSpecWeaponRenderCacheMixin", "fleetviewrenderopt")
    );

    public CampaignMixinConfigPlugin() {
        super(DISABLE_KEYS);
    }
}
