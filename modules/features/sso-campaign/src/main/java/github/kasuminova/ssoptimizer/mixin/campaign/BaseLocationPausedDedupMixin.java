package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.util.InputEventList;
import com.fs.util.container.repo.ObjectRepository;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;

@Mixin(targets = GameMixinSignatures.BaseLocation.TARGET_CLASS, remap = false)
public abstract class BaseLocationPausedDedupMixin {
    @Shadow
    private ObjectRepository objects;
    @Shadow
    private List<EveryFrameScript> scripts;

    @Shadow
    public abstract void executeAdds();

    @Shadow
    public abstract void executeRemoves();

    @Inject(method = GameMixinSignatures.BaseLocation.ADVANCE_EVEN_IF_PAUSED,
            at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$skipDuplicateUnpausedEntityScan(final float amount,
                                                             final InputEventList events,
                                                             final CallbackInfo ci) {
        if (CampaignEngine.getInstance().isPaused()) {
            return;
        }
        // 未暂停时紧随其后的 BaseLocation.advance 会完整更新实体光照与指示器，且 BaseCampaignEntity.advanceEvenIfPaused 在非暂停态为空操作。
        this.executeAdds();
        this.executeRemoves();
        if (this.scripts != null && this.objects != null && !this.scripts.isEmpty()) {
            for (final EveryFrameScript script : new ArrayList<>(this.scripts)) {
                if (script == null) {
                    continue;
                }
                if (script.isDone()) {
                    this.scripts.remove(script);
                } else {
                    script.advance(amount);
                    if (script.isDone()) {
                        this.scripts.remove(script);
                    }
                }
            }
        }
        ci.cancel();
    }
}
