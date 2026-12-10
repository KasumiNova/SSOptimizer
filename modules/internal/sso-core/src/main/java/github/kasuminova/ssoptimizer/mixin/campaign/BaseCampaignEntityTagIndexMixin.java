package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import github.kasuminova.ssoptimizer.common.campaign.IndexedEntityTagBridge;
import github.kasuminova.ssoptimizer.common.campaign.LocationTagIndex;
import github.kasuminova.ssoptimizer.common.campaign.LocationTagIndexBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

@Mixin(targets = GameMixinSignatures.BaseCampaignEntity.TARGET_CLASS, remap = false)
public abstract class BaseCampaignEntityTagIndexMixin implements IndexedEntityTagBridge {
    @Shadow
    private HashSet<String> tags;

    @Shadow
    public abstract LocationAPI getContainingLocation();

    @Unique
    private transient LocationTagIndex.TagSetView ssoptimizer$tagSetView;

    @Unique
    private transient LocationTagIndex.TagMutationSink ssoptimizer$tagSink;

    @Override
    public Set<String> ssoptimizer$getRawTagsOrNull() {
        return this.tags;
    }

    @Inject(method = "addTag(Ljava/lang/String;)V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$afterAddTag(final String tag, final CallbackInfo ci) {
        final LocationAPI loc = this.getContainingLocation();
        if (loc instanceof LocationTagIndexBridge bridge) {
            bridge.ssoptimizer$onEntityTagAdded((SectorEntityToken) (Object) this, tag);
        }
    }

    @Inject(method = "removeTag(Ljava/lang/String;)V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$beforeRemoveTag(final String tag, final CallbackInfo ci) {
        final LocationAPI loc = this.getContainingLocation();
        if (loc instanceof LocationTagIndexBridge bridge) {
            bridge.ssoptimizer$onEntityTagRemoved((SectorEntityToken) (Object) this, tag);
        }
    }

    @Inject(method = "clearTags()V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$beforeClearTags(final CallbackInfo ci) {
        if (this.tags == null || this.tags.isEmpty()) {
            return;
        }
        final LocationAPI loc = this.getContainingLocation();
        if (loc instanceof LocationTagIndexBridge bridge) {
            bridge.ssoptimizer$onEntityTagsCleared((SectorEntityToken) (Object) this, this.tags);
        }
    }

    @Inject(method = "getTags()Ljava/util/Collection;", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$wrapGetTags(final CallbackInfoReturnable<Collection<String>> cir) {
        final HashSet<String> raw = this.tags;
        if (raw == null) {
            return;
        }
        LocationTagIndex.TagSetView view = this.ssoptimizer$tagSetView;
        if (view == null || view.backing() != raw) {
            LocationTagIndex.TagMutationSink sink = this.ssoptimizer$tagSink;
            if (sink == null) {
                final SectorEntityToken self = (SectorEntityToken) (Object) this;
                sink = new LocationTagIndex.TagMutationSink() {
                    @Override
                    public void onTagAdded(final String tag) {
                        final LocationAPI loc = getContainingLocation();
                        if (loc instanceof LocationTagIndexBridge bridge) {
                            bridge.ssoptimizer$onEntityTagAdded(self, tag);
                        }
                    }

                    @Override
                    public void onTagRemoved(final String tag) {
                        final LocationAPI loc = getContainingLocation();
                        if (loc instanceof LocationTagIndexBridge bridge) {
                            bridge.ssoptimizer$onEntityTagRemoved(self, tag);
                        }
                    }

                    @Override
                    public void onTagsCleared(final Collection<String> previousTags) {
                        final LocationAPI loc = getContainingLocation();
                        if (loc instanceof LocationTagIndexBridge bridge) {
                            bridge.ssoptimizer$onEntityTagsCleared(self, previousTags);
                        }
                    }
                };
                this.ssoptimizer$tagSink = sink;
            }
            view = new LocationTagIndex.TagSetView(raw, sink);
            this.ssoptimizer$tagSetView = view;
        }
        cir.setReturnValue(view);
    }

    @Inject(method = "readResolve()Ljava/lang/Object;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$resetTagViewOnReadResolve(final CallbackInfoReturnable<Object> cir) {
        this.ssoptimizer$tagSetView = null;
        this.ssoptimizer$tagSink = null;
    }
}
