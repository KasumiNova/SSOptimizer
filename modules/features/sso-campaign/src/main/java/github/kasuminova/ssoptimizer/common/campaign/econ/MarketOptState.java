package github.kasuminova.ssoptimizer.common.campaign.econ;

import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.campaign.econ.CommodityOnMarket;

public final class MarketOptState {

    public static final MarketConditionAPI[] EMPTY_CONDITIONS = new MarketConditionAPI[0];
    public static final Industry[]           EMPTY_INDUSTRIES = new Industry[0];

    // 绑定宿主实例，防止 Market 浅拷贝后与原实例共享推进与快照状态。
    public final Object owner;

    public double pendingAdvanceSeconds;
    public int    advanceCallCount;

    public MarketActiveCommodityTracker<CommodityOnMarket> commodityTracker;

    public MarketConditionAPI[] activeConditionsSnapshot;

    public int     cachedConditionsSize = -1;
    public boolean conditionsDirty      = true;

    public Industry[] industriesSnapshot;
    public int        cachedIndustriesSize = -1;
    public boolean    industriesDirty      = true;

    public MarketOptState(final Object owner) {
        this.owner = owner;
    }

    public void resetAdvanceCaches() {
        this.commodityTracker = null;
        this.activeConditionsSnapshot = null;
        this.cachedConditionsSize = -1;
        this.conditionsDirty = true;
        this.industriesSnapshot = null;
        this.cachedIndustriesSize = -1;
        this.industriesDirty = true;
    }

}
