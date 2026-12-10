package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.util.container.repo.ObjectRepository;
import github.kasuminova.ssoptimizer.common.campaign.IndexedEntityTagBridge;
import github.kasuminova.ssoptimizer.common.campaign.LocationTagIndex;
import github.kasuminova.ssoptimizer.common.campaign.LocationTagIndexBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collection;
import java.util.List;

@Mixin(targets = GameMixinSignatures.BaseLocation.TARGET_CLASS, remap = false)
public abstract class BaseLocationTagIndexMixin implements LocationTagIndexBridge {
    @Shadow
    private ObjectRepository objects;

    @Unique
    private transient LocationTagIndex<SectorEntityToken> ssoptimizer$tagIndex;

    @Unique
    private LocationTagIndex<SectorEntityToken> ssoptimizer$getOrCreateTagIndex() {
        LocationTagIndex<SectorEntityToken> index = this.ssoptimizer$tagIndex;
        if (index == null) {
            index = new LocationTagIndex<>();
            this.ssoptimizer$tagIndex = index;
        }
        return index;
    }

    @Unique
    private static Collection<String> ssoptimizer$extractTags(final SectorEntityToken token) {
        if (token instanceof IndexedEntityTagBridge bridge) {
            return bridge.ssoptimizer$getRawTagsOrNull();
        }
        return token.getTags();
    }

    @Overwrite(remap = false)
    @SuppressWarnings("unchecked")
    public List<SectorEntityToken> getEntitiesWithTag(final String tag) {
        final LocationTagIndex<SectorEntityToken> index = ssoptimizer$getOrCreateTagIndex();
        if (!index.isInitialized()) {
            index.initialize(
                    this.objects.getList(SectorEntityToken.class),
                    entity -> entity instanceof IndexedEntityTagBridge,
                    BaseLocationTagIndexMixin::ssoptimizer$extractTags);
        }
        return index.query(tag, SectorEntityToken::hasTag);
    }

    @Inject(method = "addObjectReal(Ljava/lang/Object;)V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$onObjectAdded(final Object obj, final CallbackInfo ci) {
        final LocationTagIndex<SectorEntityToken> index = this.ssoptimizer$tagIndex;
        if (index != null && index.isInitialized() && obj instanceof SectorEntityToken token) {
            index.onEntityAdded(
                    token,
                    token instanceof IndexedEntityTagBridge,
                    BaseLocationTagIndexMixin::ssoptimizer$extractTags);
        }
    }

    @Inject(method = "removeObjectReal(Ljava/lang/Object;)V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$onObjectRemoved(final Object obj, final CallbackInfo ci) {
        final LocationTagIndex<SectorEntityToken> index = this.ssoptimizer$tagIndex;
        if (index != null && index.isInitialized() && obj instanceof SectorEntityToken token) {
            index.onEntityRemoved(token, ssoptimizer$extractTags(token));
        }
    }

    @Inject(method = "readResolve()Ljava/lang/Object;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$onReadResolve(final CallbackInfoReturnable<Object> cir) {
        if (this.ssoptimizer$tagIndex != null) {
            this.ssoptimizer$tagIndex.reset();
        }
    }

    @Override
    public void ssoptimizer$onEntityTagAdded(final SectorEntityToken entity, final String tag) {
        final LocationTagIndex<SectorEntityToken> index = this.ssoptimizer$tagIndex;
        if (index != null && index.isInitialized()) {
            index.onTagAdded(entity, tag);
        }
    }

    @Override
    public void ssoptimizer$onEntityTagRemoved(final SectorEntityToken entity, final String tag) {
        final LocationTagIndex<SectorEntityToken> index = this.ssoptimizer$tagIndex;
        if (index != null && index.isInitialized()) {
            index.onTagRemoved(entity, tag);
        }
    }

    @Override
    public void ssoptimizer$onEntityTagsCleared(final SectorEntityToken entity,
                                                final Collection<String> previousTags) {
        final LocationTagIndex<SectorEntityToken> index = this.ssoptimizer$tagIndex;
        if (index != null && index.isInitialized()) {
            index.onTagsCleared(entity, previousTags);
        }
    }
}
