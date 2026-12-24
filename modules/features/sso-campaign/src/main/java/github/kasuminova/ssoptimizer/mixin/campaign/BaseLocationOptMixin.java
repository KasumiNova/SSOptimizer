package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.util.InputEventList;
import com.fs.util.container.repo.ObjectRepository;
import github.kasuminova.ssoptimizer.common.campaign.BaseLocationIndexBridge;
import github.kasuminova.ssoptimizer.common.campaign.IndexedEntityTagBridge;
import github.kasuminova.ssoptimizer.common.campaign.LocationTagIndex;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Mixin(targets = GameMixinSignatures.BaseLocation.TARGET_CLASS, remap = false)
public abstract class BaseLocationOptMixin implements BaseLocationIndexBridge {
    @Shadow
    private ObjectRepository objects;
    @Shadow
    private List<EveryFrameScript> scripts;
    @Shadow
    private transient Map<String, SectorEntityToken> idToEntity;

    @Shadow
    private void rebuildIDToEntityMap() {
        throw new AssertionError("Shadow method was not transformed");
    }

    @Shadow
    public abstract void executeAdds();

    @Shadow
    public abstract void executeRemoves();

    @Unique
    private transient Map<String, SectorEntityToken> ssoptimizer$idToEntityCI;
    @Unique
    private transient LocationTagIndex<SectorEntityToken> ssoptimizer$tagIndex;

    @Override
    public void ssoptimizer$invalidateEntityIdIndex() {
        this.idToEntity = null;
        this.ssoptimizer$idToEntityCI = null;
    }

    @Inject(method = "getEntityById(Ljava/lang/String;)Lcom/fs/starfarer/api/campaign/SectorEntityToken;",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$fastGetEntityById(final String id,
                                               final CallbackInfoReturnable<SectorEntityToken> cir) {
        if (id == null) {
            return;
        }
        if (this.idToEntity == null || this.ssoptimizer$idToEntityCI == null) {
            rebuildIDToEntityMap();
        }
        SectorEntityToken hit = this.idToEntity.get(id);
        if (hit == null) {
            hit = this.ssoptimizer$idToEntityCI.get(id.toLowerCase(Locale.ROOT));
        }
        if (hit == null) {
            cir.setReturnValue(null);
            return;
        }
        if (hit.getContainingLocation() == (LocationAPI) (Object) this) {
            cir.setReturnValue(hit);
            return;
        }
        ssoptimizer$invalidateEntityIdIndex();
    }

    @Inject(method = "rebuildIDToEntityMap()V", at = @At("TAIL"), remap = false)
    private void ssoptimizer$buildCaseInsensitiveIndex(final CallbackInfo ci) {
        final Map<String, SectorEntityToken> exact = this.idToEntity;
        if (exact == null) {
            this.ssoptimizer$idToEntityCI = null;
            return;
        }
        final Map<String, SectorEntityToken> ciMap = new HashMap<>(Math.max(16, exact.size() * 2));
        for (final Map.Entry<String, SectorEntityToken> entry : exact.entrySet()) {
            final String key = entry.getKey();
            if (key != null) {
                ciMap.put(key.toLowerCase(Locale.ROOT), entry.getValue());
            }
        }
        this.ssoptimizer$idToEntityCI = ciMap;
    }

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
                    BaseLocationOptMixin::ssoptimizer$extractTags);
        }
        return index.query(tag, SectorEntityToken::hasTag);
    }

    @Inject(method = "addObjectReal(Ljava/lang/Object;)V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$onObjectAdded(final Object obj, final CallbackInfo ci) {
        if (!(obj instanceof SectorEntityToken token)) {
            return;
        }
        if (this.idToEntity != null && this.ssoptimizer$idToEntityCI != null) {
            final String id = token.getId();
            if (id != null) {
                this.idToEntity.put(id, token);
                this.ssoptimizer$idToEntityCI.put(id.toLowerCase(Locale.ROOT), token);
            }
        }
        final LocationTagIndex<SectorEntityToken> index = this.ssoptimizer$tagIndex;
        if (index != null && index.isInitialized()) {
            index.onEntityAdded(
                    token,
                    token instanceof IndexedEntityTagBridge,
                    BaseLocationOptMixin::ssoptimizer$extractTags);
        }
    }

    @Inject(method = "removeObjectReal(Ljava/lang/Object;)V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$onObjectRemoved(final Object obj, final CallbackInfo ci) {
        if (!(obj instanceof SectorEntityToken token)) {
            return;
        }
        ssoptimizer$invalidateEntityIdIndex();
        final LocationTagIndex<SectorEntityToken> index = this.ssoptimizer$tagIndex;
        if (index != null && index.isInitialized()) {
            index.onEntityRemoved(token, ssoptimizer$extractTags(token));
        }
    }

    @Inject(method = "readResolve()Ljava/lang/Object;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$resetIndexesOnReadResolve(final CallbackInfoReturnable<Object> cir) {
        ssoptimizer$invalidateEntityIdIndex();
        if (this.ssoptimizer$tagIndex != null) {
            this.ssoptimizer$tagIndex.reset();
        }
    }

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
