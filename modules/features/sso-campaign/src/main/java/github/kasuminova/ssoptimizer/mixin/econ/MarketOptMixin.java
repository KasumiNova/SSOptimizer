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
import github.kasuminova.ssoptimizer.common.campaign.econ.MarketOptState;
import github.kasuminova.ssoptimizer.common.campaign.econ.TempModsProbeBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.jspecify.annotations.Nullable;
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

    @Shadow
    private @Nullable List<CommodityOnMarket>  commodities;
    @Shadow
    private @Nullable List<MarketConditionAPI> conditions;
    @Shadow
    private @Nullable MutableStatWithTempMods  power;

    @Shadow
    private @Nullable List<Submarket> submarkets;
    @Shadow
    private @Nullable List<Industry>  industries;
    @Shadow
    private @Nullable Set<Person>     people;
    @Shadow
    private @Nullable MemoryAPI       memory;

    @Shadow
    private boolean isPlanetConditionMarketOnly;
    @Shadow
    private float   prevStability;
    @Shadow
    private float   daysInExistence;

    @Shadow
    public abstract float getStabilityValue();

    @Shadow
    public abstract void reapplyConditions();

    @Shadow
    public abstract void reapplyIndustries();

    @Shadow
    public abstract void updatePrices();

    @Unique
    private transient @Nullable MarketOptState ssoptimizer$marketState;

    @Unique
    private MarketOptState ssoptimizer$ensureMarketState() {
        MarketOptState state = this.ssoptimizer$marketState;
        if (state == null || state.owner != (Object) this) {
            state = new MarketOptState(this);
            this.ssoptimizer$marketState = state;
        }
        return state;
    }

    @Unique
    private @Nullable MarketOptState ssoptimizer$ownedMarketStateOrNull() {
        final MarketOptState state = this.ssoptimizer$marketState;
        return state != null && state.owner == (Object) this ? state : null;
    }

    @Inject(
            method = GameMixinSignatures.Market.ADVANCE,
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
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
            remap = false
    )
    private void ssoptimizer$markCommodityEventModDirty(final CommodityOnMarket commodity) {
        ssoptimizer$refreshCommodityEventModSignature(
                commodity,
                commodity.getAvailableStat(),
                commodity.getTradeMod(),
                commodity.getTradeModPlus(),
                commodity.getTradeModMinus());
    }

    @Inject(
            method = "setPrimaryEntity(Lcom/fs/starfarer/api/campaign/SectorEntityToken;)V",
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$markEconomyLocationDirty(final @Nullable SectorEntityToken entity, final CallbackInfo ci) {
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
        final MarketOptState state = ssoptimizer$ensureMarketState();
        MarketActiveCommodityTracker<CommodityOnMarket> tracker = state.commodityTracker;
        if (tracker == null) {
            tracker = new MarketActiveCommodityTracker<>();
            state.commodityTracker = tracker;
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
    private static void ssoptimizer$attachListener(final @Nullable MutableStatWithTempMods stat, final Runnable listener) {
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
    private static void ssoptimizer$advanceIfHasTempMods(final @Nullable MutableStatWithTempMods stat, final float days) {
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
    private static boolean ssoptimizer$hasTempMods(final @Nullable MutableStatWithTempMods stat) {
        if (stat instanceof TempModsProbeBridge probe) {
            return probe.ssoptimizer$hasTempMods();
        }
        return stat != null && !stat.getMods().isEmpty();
    }

    @Unique
    private MarketConditionAPI[] ssoptimizer$getActiveConditionsSnapshot() {
        final MarketOptState state = ssoptimizer$ensureMarketState();
        final List<MarketConditionAPI> list = this.conditions;
        if (list == null || list.isEmpty()) {
            state.activeConditionsSnapshot = MarketOptState.EMPTY_CONDITIONS;
            state.cachedConditionsSize = 0;
            state.conditionsDirty = false;
            return MarketOptState.EMPTY_CONDITIONS;
        }
        final int size = list.size();
        final MarketConditionAPI[] cached = state.activeConditionsSnapshot;
        if (!state.conditionsDirty
                && cached != null
                && state.cachedConditionsSize == size) {
            return cached;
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
                ? MarketOptState.EMPTY_CONDITIONS
                : active.toArray(new MarketConditionAPI[0]);
        state.activeConditionsSnapshot = result;
        state.cachedConditionsSize = size;
        state.conditionsDirty = false;
        return result;
    }

    @Unique
    private Industry[] ssoptimizer$getIndustriesSnapshot() {
        final MarketOptState state = ssoptimizer$ensureMarketState();
        final List<Industry> list = this.industries;
        if (list == null || list.isEmpty()) {
            state.industriesSnapshot = MarketOptState.EMPTY_INDUSTRIES;
            state.cachedIndustriesSize = 0;
            state.industriesDirty = false;
            return MarketOptState.EMPTY_INDUSTRIES;
        }
        final int size = list.size();
        final Industry[] cached = state.industriesSnapshot;
        if (!state.industriesDirty
                && cached != null
                && state.cachedIndustriesSize == size) {
            return cached;
        }
        final Industry[] result = list.toArray(new Industry[0]);
        state.industriesSnapshot = result;
        state.cachedIndustriesSize = size;
        state.industriesDirty = false;
        return result;
    }

    @Inject(
            method = {
                    "addCondition(Ljava/lang/String;)Ljava/lang/String;",
                    "addCondition(Ljava/lang/String;Ljava/lang/Object;)Ljava/lang/String;"
            },
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$invalidateConditionsOnAddString(final CallbackInfoReturnable<String> cir) {
        final MarketOptState state = ssoptimizer$ownedMarketStateOrNull();
        if (state != null) {
            state.conditionsDirty = true;
        }
    }

    @Inject(
            method = {
                    "addCondition(Lcom/fs/starfarer/api/campaign/econ/MarketConditionAPI;)V",
                    "removeCondition(Ljava/lang/String;)V",
                    "removeSpecificCondition(Ljava/lang/String;)V",
                    "reapplyConditions()V"
            },
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$invalidateConditionsOnMutate(final CallbackInfo ci) {
        final MarketOptState state = ssoptimizer$ownedMarketStateOrNull();
        if (state != null) {
            state.conditionsDirty = true;
        }
    }

    @Inject(
            method = {
                    "addIndustry(Ljava/lang/String;)V",
                    "addIndustry(Ljava/lang/String;Ljava/util/List;)V",
                    "removeIndustry(Ljava/lang/String;Lcom/fs/starfarer/api/campaign/econ/MarketAPI$MarketInteractionMode;Z)V",
                    "reapplyIndustries()V"
            },
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$invalidateIndustriesOnMutate(final CallbackInfo ci) {
        final MarketOptState state = ssoptimizer$ownedMarketStateOrNull();
        if (state != null) {
            state.industriesDirty = true;
        }
    }

    @Inject(method = "clearCommodities()V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$resetCommoditiesOnClear(final CallbackInfo ci) {
        final MarketOptState state = ssoptimizer$ownedMarketStateOrNull();
        if (state != null && state.commodityTracker != null) {
            state.commodityTracker.reset();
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
        final MarketOptState state = ssoptimizer$ownedMarketStateOrNull();
        return state != null ? state.pendingAdvanceSeconds : 0.0D;
    }

    @Override
    public void ssoptimizer$setPendingAdvanceSeconds(final double seconds) {
        ssoptimizer$ensureMarketState().pendingAdvanceSeconds = seconds;
    }

    @Override
    public int ssoptimizer$getAdvanceCallCount() {
        final MarketOptState state = ssoptimizer$ownedMarketStateOrNull();
        return state != null ? state.advanceCallCount : 0;
    }

    @Override
    public void ssoptimizer$setAdvanceCallCount(final int count) {
        ssoptimizer$ensureMarketState().advanceCallCount = count;
    }

    @Override
    public void ssoptimizer$advanceNow(final float amount) {
        ((Market) (Object) this).advance(amount);
    }

    @Override
    public void ssoptimizer$resetAdvanceCaches() {
        final MarketOptState state = this.ssoptimizer$marketState;
        if (state == null || state.owner != (Object) this) {
            this.ssoptimizer$marketState = null;
            return;
        }
        state.resetAdvanceCaches();
    }

}
