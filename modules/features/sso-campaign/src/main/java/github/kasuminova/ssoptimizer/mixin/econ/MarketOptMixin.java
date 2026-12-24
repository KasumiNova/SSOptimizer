package github.kasuminova.ssoptimizer.mixin.econ;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.MutableStatWithTempMods;
import com.fs.starfarer.api.impl.campaign.econ.impl.BaseIndustry;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.campaign.econ.CommodityOnMarket;
import com.fs.starfarer.campaign.econ.Market;
import com.fs.starfarer.campaign.econ.Submarket;
import com.fs.starfarer.campaign.rules.Memory;
import com.fs.starfarer.rpg.Person;
import github.kasuminova.ssoptimizer.common.campaign.CampaignHookClassifier;
import github.kasuminova.ssoptimizer.common.campaign.econ.CommodityEventModRefreshBridge;
import github.kasuminova.ssoptimizer.common.campaign.econ.CommodityEventModRefreshHelper;
import github.kasuminova.ssoptimizer.common.campaign.econ.EconomyLocationBridge;
import github.kasuminova.ssoptimizer.common.campaign.econ.MarketActiveCommodityTracker;
import github.kasuminova.ssoptimizer.common.campaign.econ.MarketAdvanceThrottleBridge;
import github.kasuminova.ssoptimizer.common.campaign.econ.TempModsProbeBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Mixin(targets = GameMixinSignatures.Market.TARGET_CLASS, remap = false)
public abstract class MarketOptMixin implements MarketAdvanceThrottleBridge {
    @Unique
    private static final MarketConditionAPI[] EMPTY_CONDITIONS = new MarketConditionAPI[0];
    @Unique
    private static final Industry[] EMPTY_INDUSTRIES = new Industry[0];

    @Shadow
    private List<CommodityOnMarket> commodities;
    @Shadow
    private MutableStatWithTempMods power;
    @Shadow
    private List<Submarket> submarkets;
    @Shadow
    private MemoryAPI memory;
    @Shadow
    private boolean isPlanetConditionMarketOnly;
    @Shadow
    private List<Industry> industries;
    @Shadow
    private Set<Person> people;
    @Shadow
    private float prevStability;
    @Shadow
    private float daysInExistence;
    @Shadow
    private List<MarketConditionAPI> conditions;

    @Shadow
    public abstract float getStabilityValue();

    @Shadow
    public abstract void reapplyConditions();

    @Shadow
    public abstract void reapplyIndustries();

    @Shadow
    public abstract void updatePrices();

    @Unique
    private transient double ssoptimizer$pendingAdvanceSeconds;
    @Unique
    private transient int ssoptimizer$advanceCallCount;
    @Unique
    private transient MarketActiveCommodityTracker<CommodityOnMarket> ssoptimizer$commodityTracker;
    @Unique
    private transient MarketConditionAPI[] ssoptimizer$activeConditionsSnapshot;
    @Unique
    private transient int ssoptimizer$cachedConditionsSize = -1;
    @Unique
    private transient boolean ssoptimizer$conditionsDirty = true;
    @Unique
    private transient Industry[] ssoptimizer$industriesSnapshot;
    @Unique
    private transient int ssoptimizer$cachedIndustriesSize = -1;
    @Unique
    private transient boolean ssoptimizer$industriesDirty = true;

    @Inject(method = GameMixinSignatures.Market.ADVANCE,
            at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$advanceOptimized(final float amount, final CallbackInfo ci) {
        final Market self = (Market) (Object) this;
        final float days = Global.getSector().getClock().convertToDays(amount);
        this.daysInExistence += days;

        ssoptimizer$advanceIfHasTempMods(this.power, days);

        final float stability = this.getStabilityValue();
        if (stability != this.prevStability) {
            this.prevStability = stability;
            this.reapplyConditions();
            if (!this.isPlanetConditionMarketOnly || (this.industries != null && !this.industries.isEmpty())) {
                this.reapplyIndustries();
            }
            if (!this.isPlanetConditionMarketOnly || (this.commodities != null && !this.commodities.isEmpty())) {
                this.updatePrices();
            }
        }

        final MarketConditionAPI[] activeConditions = ssoptimizer$getActiveConditionsSnapshot();
        for (int i = 0; i < activeConditions.length; i++) {
            activeConditions[i].getPlugin().advance(amount);
        }

        final List<Submarket> submarketList = this.submarkets;
        if (submarketList != null && !submarketList.isEmpty()) {
            for (int i = 0, n = submarketList.size(); i < n; i++) {
                submarketList.get(i).getPlugin().advance(amount);
            }
        }

        if (this.memory != null && !this.memory.isEmpty()) {
            ((Memory) this.memory).advance(amount);
        }

        if (this.people != null && !this.people.isEmpty()) {
            for (final Person person : this.people) {
                person.advance(amount);
            }
        }

        if (!self.getConstructionQueue().getItems().isEmpty() && Misc.getCurrentlyBeingConstructed(self) == null) {
            BaseIndustry.buildNextInQueue(self);
        }

        if (this.commodities != null && !this.commodities.isEmpty()) {
            ssoptimizer$advanceCommodities(days);
        }

        if (this.industries != null && !this.industries.isEmpty()) {
            final Industry[] industrySnapshot = ssoptimizer$getIndustriesSnapshot();
            for (int i = 0; i < industrySnapshot.length; i++) {
                industrySnapshot[i].advance(amount);
            }
        }

        ci.cancel();
    }

    @Redirect(
            method = GameMixinSignatures.Market.ADVANCE,
            at = @At(value = "INVOKE", target = GameMixinSignatures.CommodityOnMarket.REAPPLY_EVENT_MOD_TARGET),
            remap = false)
    private void ssoptimizer$markCommodityEventModDirty(final CommodityOnMarket commodity) {
        ssoptimizer$refreshCommodityEventModSignature(
                commodity,
                commodity.getAvailableStat(),
                commodity.getTradeMod(),
                commodity.getTradeModPlus(),
                commodity.getTradeModMinus());
    }

    @Inject(method = "setPrimaryEntity(Lcom/fs/starfarer/api/campaign/SectorEntityToken;)V",
            at = @At("RETURN"), remap = false)
    private void ssoptimizer$markEconomyLocationDirty(final SectorEntityToken entity, final CallbackInfo ci) {
        final SectorAPI sector = Global.getSector();
        final EconomyAPI economy = sector != null ? sector.getEconomy() : null;
        if (economy instanceof EconomyLocationBridge bridge) {
            bridge.ssoptimizer$markLocationMapDirty();
        }
    }

    @Unique
    private void ssoptimizer$advanceCommodities(final float days) {
        final List<CommodityOnMarket> list = this.commodities;
        if (list == null || list.isEmpty()) {
            return;
        }
        MarketActiveCommodityTracker<CommodityOnMarket> tracker = this.ssoptimizer$commodityTracker;
        if (tracker == null) {
            tracker = new MarketActiveCommodityTracker<>();
            this.ssoptimizer$commodityTracker = tracker;
        }
        if (!tracker.isInitializedFor(list)) {
            final MarketActiveCommodityTracker<CommodityOnMarket> boundTracker = tracker;
            tracker.initialize(
                    list,
                    commodity -> ssoptimizer$bindCommodityListeners(commodity, boundTracker),
                    MarketOptMixin::ssoptimizer$needsCommodityAdvance);
        }
        tracker.advanceActive(
                commodity -> ssoptimizer$advanceSingleCommodity(commodity, days),
                MarketOptMixin::ssoptimizer$hasAnyTempMod);
    }

    @Unique
    private static void ssoptimizer$bindCommodityListeners(
            final CommodityOnMarket commodity,
            final MarketActiveCommodityTracker<CommodityOnMarket> tracker) {
        final Runnable onMutate = () -> tracker.markActive(commodity);
        ssoptimizer$attachListener(commodity.getAvailableStat(), onMutate);
        ssoptimizer$attachListener(commodity.getTradeMod(), onMutate);
        ssoptimizer$attachListener(commodity.getTradeModPlus(), onMutate);
        ssoptimizer$attachListener(commodity.getTradeModMinus(), onMutate);
    }

    @Unique
    private static void ssoptimizer$attachListener(final MutableStatWithTempMods stat, final Runnable listener) {
        if (stat instanceof TempModsProbeBridge probeBridge) {
            probeBridge.ssoptimizer$setTempModAddedListener(listener);
        }
    }

    @Unique
    private static void ssoptimizer$advanceSingleCommodity(final CommodityOnMarket commodity, final float days) {
        final MutableStatWithTempMods available = commodity.getAvailableStat();
        final MutableStatWithTempMods tradeMod = commodity.getTradeMod();
        final MutableStatWithTempMods tradeModPlus = commodity.getTradeModPlus();
        final MutableStatWithTempMods tradeModMinus = commodity.getTradeModMinus();

        ssoptimizer$advanceIfHasTempMods(available, days);
        ssoptimizer$advanceIfHasTempMods(tradeMod, days);
        ssoptimizer$advanceIfHasTempMods(tradeModPlus, days);
        ssoptimizer$advanceIfHasTempMods(tradeModMinus, days);

        ssoptimizer$refreshCommodityEventModSignature(commodity, available, tradeMod, tradeModPlus, tradeModMinus);
    }

    @Unique
    private static void ssoptimizer$refreshCommodityEventModSignature(final CommodityOnMarket commodity,
                                                                      final MutableStatWithTempMods available,
                                                                      final MutableStatWithTempMods tradeMod,
                                                                      final MutableStatWithTempMods tradeModPlus,
                                                                      final MutableStatWithTempMods tradeModMinus) {
        if (commodity instanceof CommodityEventModRefreshBridge bridge) {
            CommodityEventModRefreshHelper.markDirtyIfSignatureChanged(
                    bridge,
                    CommodityEventModRefreshHelper.mutationGenerationOf(available),
                    CommodityEventModRefreshHelper.mutationGenerationOf(tradeMod),
                    CommodityEventModRefreshHelper.mutationGenerationOf(tradeModPlus),
                    CommodityEventModRefreshHelper.mutationGenerationOf(tradeModMinus));
        } else {
            commodity.reapplyEventMod();
        }
    }

    @Unique
    private static void ssoptimizer$advanceIfHasTempMods(final MutableStatWithTempMods stat, final float days) {
        if (stat != null && ssoptimizer$hasTempMods(stat)) {
            stat.advance(days);
        }
    }

    @Unique
    private static boolean ssoptimizer$needsCommodityAdvance(final CommodityOnMarket commodity) {
        if (ssoptimizer$hasAnyTempMod(commodity)) {
            return true;
        }
        return commodity instanceof CommodityEventModRefreshBridge bridge && bridge.ssoptimizer$isEventModDirty();
    }

    @Unique
    private static boolean ssoptimizer$hasAnyTempMod(final CommodityOnMarket commodity) {
        return ssoptimizer$hasTempMods(commodity.getAvailableStat())
                || ssoptimizer$hasTempMods(commodity.getTradeMod())
                || ssoptimizer$hasTempMods(commodity.getTradeModPlus())
                || ssoptimizer$hasTempMods(commodity.getTradeModMinus());
    }

    @Unique
    private static boolean ssoptimizer$hasTempMods(final MutableStatWithTempMods stat) {
        if (stat instanceof TempModsProbeBridge probe) {
            return probe.ssoptimizer$hasTempMods();
        }
        return stat != null && !stat.getMods().isEmpty();
    }

    @Unique
    private MarketConditionAPI[] ssoptimizer$getActiveConditionsSnapshot() {
        final List<MarketConditionAPI> list = this.conditions;
        if (list == null || list.isEmpty()) {
            this.ssoptimizer$activeConditionsSnapshot = EMPTY_CONDITIONS;
            this.ssoptimizer$cachedConditionsSize = 0;
            this.ssoptimizer$conditionsDirty = false;
            return EMPTY_CONDITIONS;
        }
        final int size = list.size();
        if (!this.ssoptimizer$conditionsDirty
                && this.ssoptimizer$activeConditionsSnapshot != null
                && this.ssoptimizer$cachedConditionsSize == size) {
            return this.ssoptimizer$activeConditionsSnapshot;
        }
        List<MarketConditionAPI> active = null;
        for (int i = 0; i < size; i++) {
            final MarketConditionAPI cond = list.get(i);
            if (cond != null && CampaignHookClassifier.hasMarketConditionAdvance(cond.getPlugin())) {
                if (active == null) {
                    active = new ArrayList<>(2);
                }
                active.add(cond);
            }
        }
        final MarketConditionAPI[] result = active == null
                ? EMPTY_CONDITIONS
                : active.toArray(new MarketConditionAPI[0]);
        this.ssoptimizer$activeConditionsSnapshot = result;
        this.ssoptimizer$cachedConditionsSize = size;
        this.ssoptimizer$conditionsDirty = false;
        return result;
    }

    @Unique
    private Industry[] ssoptimizer$getIndustriesSnapshot() {
        final List<Industry> list = this.industries;
        if (list == null || list.isEmpty()) {
            this.ssoptimizer$industriesSnapshot = EMPTY_INDUSTRIES;
            this.ssoptimizer$cachedIndustriesSize = 0;
            this.ssoptimizer$industriesDirty = false;
            return EMPTY_INDUSTRIES;
        }
        final int size = list.size();
        if (!this.ssoptimizer$industriesDirty
                && this.ssoptimizer$industriesSnapshot != null
                && this.ssoptimizer$cachedIndustriesSize == size) {
            return this.ssoptimizer$industriesSnapshot;
        }
        final Industry[] result = list.toArray(new Industry[0]);
        this.ssoptimizer$industriesSnapshot = result;
        this.ssoptimizer$cachedIndustriesSize = size;
        this.ssoptimizer$industriesDirty = false;
        return result;
    }

    @Inject(method = {
            "addCondition(Ljava/lang/String;)Ljava/lang/String;",
            "addCondition(Ljava/lang/String;Ljava/lang/Object;)Ljava/lang/String;"
    }, at = @At("RETURN"), remap = false)
    private void ssoptimizer$invalidateConditionsOnAddString(final CallbackInfoReturnable<String> cir) {
        this.ssoptimizer$conditionsDirty = true;
    }

    @Inject(method = {
            "addCondition(Lcom/fs/starfarer/api/campaign/econ/MarketConditionAPI;)V",
            "removeCondition(Ljava/lang/String;)V",
            "removeSpecificCondition(Ljava/lang/String;)V",
            "reapplyConditions()V"
    }, at = @At("RETURN"), remap = false)
    private void ssoptimizer$invalidateConditionsOnMutate(final CallbackInfo ci) {
        this.ssoptimizer$conditionsDirty = true;
    }

    @Inject(method = {
            "addIndustry(Ljava/lang/String;)V",
            "addIndustry(Ljava/lang/String;Ljava/util/List;)V",
            "removeIndustry(Ljava/lang/String;Lcom/fs/starfarer/api/campaign/econ/MarketAPI$MarketInteractionMode;Z)V",
            "reapplyIndustries()V"
    }, at = @At("RETURN"), remap = false)
    private void ssoptimizer$invalidateIndustriesOnMutate(final CallbackInfo ci) {
        this.ssoptimizer$industriesDirty = true;
    }

    @Inject(method = "clearCommodities()V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$resetCommoditiesOnClear(final CallbackInfo ci) {
        if (this.ssoptimizer$commodityTracker != null) {
            this.ssoptimizer$commodityTracker.reset();
        }
    }

    @Inject(method = "readResolve()Ljava/lang/Object;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$resetCachesOnReadResolve(final CallbackInfoReturnable<Object> cir) {
        ssoptimizer$resetAdvanceCaches();
    }

    @Inject(method = "clone()Lcom/fs/starfarer/campaign/econ/Market;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$resetCachesOnClone(final CallbackInfoReturnable<Market> cir) {
        final Market cloned = cir.getReturnValue();
        if (cloned != null && (Object) cloned != this && cloned instanceof MarketAdvanceThrottleBridge bridge) {
            bridge.ssoptimizer$resetAdvanceCaches();
        }
    }

    @Override
    public double ssoptimizer$getPendingAdvanceSeconds() {
        return ssoptimizer$pendingAdvanceSeconds;
    }

    @Override
    public void ssoptimizer$setPendingAdvanceSeconds(final double seconds) {
        ssoptimizer$pendingAdvanceSeconds = seconds;
    }

    @Override
    public int ssoptimizer$getAdvanceCallCount() {
        return ssoptimizer$advanceCallCount;
    }

    @Override
    public void ssoptimizer$setAdvanceCallCount(final int count) {
        ssoptimizer$advanceCallCount = count;
    }

    @Override
    public void ssoptimizer$advanceNow(final float amount) {
        ((Market) (Object) this).advance(amount);
    }

    @Override
    public void ssoptimizer$resetAdvanceCaches() {
        this.ssoptimizer$commodityTracker = null;
        this.ssoptimizer$activeConditionsSnapshot = null;
        this.ssoptimizer$cachedConditionsSize = -1;
        this.ssoptimizer$conditionsDirty = true;
        this.ssoptimizer$industriesSnapshot = null;
        this.ssoptimizer$cachedIndustriesSize = -1;
        this.ssoptimizer$industriesDirty = true;
    }
}
