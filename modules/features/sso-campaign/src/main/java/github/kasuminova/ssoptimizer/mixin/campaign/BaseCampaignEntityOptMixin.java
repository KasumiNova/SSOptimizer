package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.BaseLocation;
import com.fs.starfarer.campaign.SensorContactIndicatorManager;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import github.kasuminova.ssoptimizer.common.campaign.BaseCampaignEntityTagState;
import github.kasuminova.ssoptimizer.common.campaign.BaseLocationIndexBridge;
import github.kasuminova.ssoptimizer.common.campaign.IndexedEntityTagBridge;
import github.kasuminova.ssoptimizer.common.campaign.LocationTagIndex;
import github.kasuminova.ssoptimizer.common.campaign.econ.EconomyLocationBridge;
import github.kasuminova.ssoptimizer.common.campaign.econ.MarketAdvanceThrottleBridge;
import github.kasuminova.ssoptimizer.common.campaign.econ.MarketAdvanceThrottleHelper;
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

import java.util.Collection;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

@Mixin(targets = GameMixinSignatures.BaseCampaignEntity.TARGET_CLASS, remap = false)
public abstract class BaseCampaignEntityOptMixin implements IndexedEntityTagBridge {

    @Shadow
    private @Nullable SensorContactIndicatorManager scim;

    @Shadow
    private @Nullable HashSet<String> tags;
    @Shadow
    private @Nullable BaseLocation    containingLocation;
    @Shadow
    private @Nullable MarketAPI       market;

    @Shadow
    public abstract @Nullable LocationAPI getContainingLocation();

    @Shadow
    public abstract @Nullable String getId();

    @Unique
    private transient @Nullable BaseCampaignEntityTagState ssoptimizer$tagState;

    @Redirect(
            method = GameMixinSignatures.BaseCampaignEntity.ADVANCE,
            at = @At(value = "INVOKE", target = GameMixinSignatures.BaseCampaignEntity.GET_CONTACT_INDICATOR_TARGET),
            remap = false
    )
    private @Nullable SensorContactIndicatorManager ssoptimizer$skipIdleStaticContactIndicator(final BaseCampaignEntity self) {
        return ssoptimizer$handleStaticEntityWithoutScim(self) ? null : self.getContactIndicator();
    }

    @Redirect(
            method = GameMixinSignatures.BaseCampaignEntity.ADVANCE,
            at = @At(value = "INVOKE", target = GameMixinSignatures.BaseCampaignEntity.CONTACT_INDICATOR_ADVANCE_TARGET),
            remap = false
    )
    private void ssoptimizer$advanceContactIndicatorIfPresent(final @Nullable SensorContactIndicatorManager manager,
                                                              final float amount) {
        if (manager != null) {
            manager.advance(amount);
        }
    }

    @Redirect(
            method = GameMixinSignatures.BaseCampaignEntity.ADVANCE,
            at = @At(value = "INVOKE", target = GameMixinSignatures.Economy.MARKET_ADVANCE_TARGET),
            remap = false
    )
    private void ssoptimizer$throttlePlanetConditionMarketAdvance(final MarketAPI market, final float amount) {
        if (market instanceof MarketAdvanceThrottleBridge bridge) {
            MarketAdvanceThrottleHelper.advanceThrottled(bridge, amount);
        } else {
            market.advance(amount);
        }
    }

    @Unique
    private boolean ssoptimizer$handleStaticEntityWithoutScim(final BaseCampaignEntity self) {
        if (self.isPlayerFleet()
                || self instanceof CampaignFleet
                || self.hasSensorProfile()
                || self.isDiscoverable()
                || self.isHidden()
                || self.isRenderCircleIndicator()
                || (this.scim != null && !this.scim.isEmpty())) {
            return false;
        }
        if (self.isVisibleToPlayerFleet()) {
            if (!self.getSensorContactFader().isFadedIn()) {
                self.getSensorContactFader().fadeIn();
            }
            if (!self.getSensorFader().isFadedIn()) {
                self.getSensorFader().fadeIn();
            }
            return true;
        }
        if (!self.isInCurrentLocation()) {
            if (!self.getSensorContactFader().isFadedOut()) {
                self.getSensorContactFader().fadeOut();
            }
            if (!self.getSensorFader().isFadedOut()) {
                self.getSensorFader().fadeOut();
            }
            return true;
        }
        return false;
    }

    @Override
    public @Nullable Set<String> ssoptimizer$getRawTagsOrNull() {
        return this.tags;
    }

    @Unique
    private @Nullable BaseLocationIndexBridge ssoptimizer$locationBridge() {
        final LocationAPI loc = this.getContainingLocation();
        return loc instanceof BaseLocationIndexBridge bridge ? bridge : null;
    }

    @Inject(method = "addTag(Ljava/lang/String;)V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$afterAddTag(final @Nullable String tag, final CallbackInfo ci) {
        final BaseLocationIndexBridge bridge = ssoptimizer$locationBridge();
        if (bridge != null) {
            bridge.ssoptimizer$onEntityTagAdded((SectorEntityToken) (Object) this, tag);
        }
    }

    @Inject(method = "removeTag(Ljava/lang/String;)V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$beforeRemoveTag(final @Nullable String tag, final CallbackInfo ci) {
        final BaseLocationIndexBridge bridge = ssoptimizer$locationBridge();
        if (bridge != null) {
            bridge.ssoptimizer$onEntityTagRemoved((SectorEntityToken) (Object) this, tag);
        }
    }

    @Inject(method = "clearTags()V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$beforeClearTags(final CallbackInfo ci) {
        final HashSet<String> rawTags = this.tags;
        if (rawTags == null || rawTags.isEmpty()) {
            return;
        }
        final BaseLocationIndexBridge bridge = ssoptimizer$locationBridge();
        if (bridge != null) {
            bridge.ssoptimizer$onEntityTagsCleared((SectorEntityToken) (Object) this, rawTags);
        }
    }

    @Inject(method = "getTags()Ljava/util/Collection;", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$wrapGetTags(final CallbackInfoReturnable<Collection<String>> cir) {
        final HashSet<String> raw = this.tags;
        if (raw == null) {
            return;
        }
        BaseCampaignEntityTagState state = this.ssoptimizer$tagState;
        LocationTagIndex.TagSetView view = state != null ? state.tagSetView : null;
        if (view == null || view.backing() != raw) {
            if (state == null) {
                state = new BaseCampaignEntityTagState();
                this.ssoptimizer$tagState = state;
            }
            LocationTagIndex.TagMutationSink sink = state.tagSink;
            if (sink == null) {
                final SectorEntityToken self = (SectorEntityToken) (Object) this;
                sink = new LocationTagIndex.TagMutationSink() {

                    @Override
                    public void onTagAdded(final String tag) {
                        final BaseLocationIndexBridge bridge = ssoptimizer$locationBridge();
                        if (bridge != null) {
                            bridge.ssoptimizer$onEntityTagAdded(self, tag);
                        }
                    }

                    @Override
                    public void onTagRemoved(final String tag) {
                        final BaseLocationIndexBridge bridge = ssoptimizer$locationBridge();
                        if (bridge != null) {
                            bridge.ssoptimizer$onEntityTagRemoved(self, tag);
                        }
                    }

                    @Override
                    public void onTagsCleared(final Collection<String> previousTags) {
                        final BaseLocationIndexBridge bridge = ssoptimizer$locationBridge();
                        if (bridge != null) {
                            bridge.ssoptimizer$onEntityTagsCleared(self, previousTags);
                        }
                    }

                };
                state.tagSink = sink;
            }
            view = new LocationTagIndex.TagSetView(raw, sink);
            state.tagSetView = view;
        }
        cir.setReturnValue(view);
    }

    @Inject(
            method = "setContainingLocation(Lcom/fs/starfarer/api/campaign/LocationAPI;)V",
            at = @At("HEAD"),
            remap = false
    )
    private void ssoptimizer$markEconomyLocationDirtyOnMove(final @Nullable LocationAPI newLocation,
                                                            final CallbackInfo ci) {
        if (this.market == null || this.containingLocation == newLocation) {
            return;
        }
        final SectorAPI sector = Global.getSector();
        final EconomyAPI economy = sector != null ? sector.getEconomy() : null;
        if (economy instanceof EconomyLocationBridge bridge) {
            bridge.ssoptimizer$markLocationMapDirty();
        }
    }

    @Inject(method = "setId(Ljava/lang/String;)V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$syncIdIndexOnRename(final @Nullable String newId, final CallbackInfo ci) {
        final String oldId = this.getId();
        if (Objects.equals(oldId, newId)) {
            return;
        }
        if (this.containingLocation instanceof BaseLocationIndexBridge bridge) {
            bridge.ssoptimizer$onEntityRenamed((SectorEntityToken) (Object) this, oldId, newId);
        }
    }

    @Inject(method = "readResolve()Ljava/lang/Object;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$resetTagViewOnReadResolve(final CallbackInfoReturnable<Object> cir) {
        this.ssoptimizer$tagState = null;
    }

}
