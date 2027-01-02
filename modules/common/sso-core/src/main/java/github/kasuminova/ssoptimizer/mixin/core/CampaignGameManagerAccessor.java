package github.kasuminova.ssoptimizer.mixin.core;

import com.fs.starfarer.campaign.save.CampaignGameManager;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = CampaignGameManager.class, remap = false)
public interface CampaignGameManagerAccessor {

    @Accessor("continueCampaignName")
    static @Nullable String ssoptimizer$getContinueCampaignName() {
        throw new AssertionError();
    }

    @Accessor("continueCampaignName")
    static void ssoptimizer$setContinueCampaignName(final @Nullable String name) {
        throw new AssertionError();
    }

}
