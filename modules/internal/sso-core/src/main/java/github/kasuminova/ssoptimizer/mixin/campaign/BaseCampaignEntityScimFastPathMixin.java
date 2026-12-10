package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.SensorContactIndicatorManager;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(targets = GameMixinSignatures.BaseCampaignEntity.TARGET_CLASS, remap = false)
public abstract class BaseCampaignEntityScimFastPathMixin {
    @Shadow
    private SensorContactIndicatorManager scim;

    @Redirect(
            method = GameMixinSignatures.BaseCampaignEntity.ADVANCE,
            at = @At(value = "INVOKE", target = GameMixinSignatures.BaseCampaignEntity.GET_CONTACT_INDICATOR_TARGET),
            remap = false)
    private SensorContactIndicatorManager ssoptimizer$skipIdleStaticContactIndicator(final BaseCampaignEntity self) {
        if (ssoptimizer$handleStaticEntityWithoutScim(self)) {
            return null;
        }
        return self.getContactIndicator();
    }

    @Redirect(
            method = GameMixinSignatures.BaseCampaignEntity.ADVANCE,
            at = @At(value = "INVOKE", target = GameMixinSignatures.BaseCampaignEntity.CONTACT_INDICATOR_ADVANCE_TARGET),
            remap = false)
    private void ssoptimizer$advanceContactIndicatorIfPresent(final SensorContactIndicatorManager manager,
                                                              final float amount) {
        if (manager != null) {
            manager.advance(amount);
        }
    }

    @Unique
    private boolean ssoptimizer$handleStaticEntityWithoutScim(final BaseCampaignEntity self) {
        if (self.isPlayerFleet()
                || self instanceof CampaignFleet
                || self.hasSensorProfile()
                || self.isDiscoverable()
                || self.isHidden()
                || self.isRenderCircleIndicator()) {
            return false;
        }
        if (this.scim != null && !this.scim.isEmpty()) {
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
}
