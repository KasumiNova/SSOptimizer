package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.BaseLocation;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.util.InputEventList;
import com.fs.util.container.repo.ObjectRepository;
import github.kasuminova.ssoptimizer.common.campaign.BaseLocationIndexBridge;
import github.kasuminova.ssoptimizer.common.campaign.CampaignEngineIndexBridge;
import github.kasuminova.ssoptimizer.common.campaign.EntityIdIndex;
import github.kasuminova.ssoptimizer.common.campaign.IndexedEntityTagBridge;
import github.kasuminova.ssoptimizer.common.campaign.LocationTagIndex;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.jspecify.annotations.Nullable;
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
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Mixin(targets = GameMixinSignatures.BaseLocation.TARGET_CLASS, remap = false)
public abstract class BaseLocationOptMixin implements BaseLocationIndexBridge {

    @Shadow
    private @Nullable ObjectRepository       objects;
    @Shadow
    private @Nullable List<EveryFrameScript> scripts;

    @Shadow
    private transient @Nullable Map<String, SectorEntityToken> idToEntity;

    @Shadow
    private void rebuildIDToEntityMap() {
        throw new AssertionError("Shadow method was not transformed");
    }

    @Shadow
    public abstract void executeAdds();

    @Shadow
    public abstract void executeRemoves();

    @Unique
    private transient @Nullable EntityIdIndex<SectorEntityToken>    ssoptimizer$entityIdIndex;
    @Unique
    private transient @Nullable LocationTagIndex<SectorEntityToken> ssoptimizer$tagIndex;

    @Unique
    private static boolean ssoptimizer$isManagedIdEntity(final SectorEntityToken token) {
        return token instanceof BaseCampaignEntity || token instanceof BaseLocation.LocationToken;
    }

    @Unique
    private void ssoptimizer$invalidateEntityIdIndex() {
        this.idToEntity = null;
        this.ssoptimizer$entityIdIndex = null;
    }

    @Override
    public void ssoptimizer$onEntityRenamed(final @Nullable SectorEntityToken entity,
                                            final @Nullable String oldId,
                                            final @Nullable String newId) {
        if (entity == null || Objects.equals(oldId, newId)
                || this.objects == null || !this.objects.contains(entity)) {
            return;
        }
        if (this.ssoptimizer$entityIdIndex != null) {
            this.ssoptimizer$entityIdIndex.rename(entity, oldId, newId);
        }
        EntityIdIndex.syncExactMapOnRename(this.ssoptimizer$entityIdIndex, this.idToEntity, entity, oldId, newId);
        final Object listener = this.objects.getListener();
        if (listener instanceof CampaignEngineIndexBridge engineBridge) {
            engineBridge.ssoptimizer$onEntityRenamed(entity, oldId, newId);
        }
    }

    @Override
    public boolean ssoptimizer$containsEntityForEngine(final SectorEntityToken entity, final Object engine) {
        return this.objects != null
                && this.objects.getListener() == engine
                && this.objects.contains(entity);
    }

    @Inject(
            method = "getEntityById(Ljava/lang/String;)Lcom/fs/starfarer/api/campaign/SectorEntityToken;",
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void ssoptimizer$fastGetEntityById(final @Nullable String id,
                                               final CallbackInfoReturnable<@Nullable SectorEntityToken> cir) {
        if (id == null) {
            return;
        }
        if (this.idToEntity == null || this.ssoptimizer$entityIdIndex == null) {
            rebuildIDToEntityMap();
        }
        final EntityIdIndex<SectorEntityToken> index = this.ssoptimizer$entityIdIndex;
        if (index == null) {
            return;
        }
        final SectorEntityToken hit = index.get(id, SectorEntityToken::getId);
        if (hit == null) {
            cir.setReturnValue(null);
            return;
        }
        if (this.objects != null && this.objects.contains(hit)) {
            cir.setReturnValue(hit);
            return;
        }
        ssoptimizer$invalidateEntityIdIndex();
    }

    @Inject(method = "rebuildIDToEntityMap()V", at = @At("TAIL"), remap = false)
    @SuppressWarnings("unchecked")
    private void ssoptimizer$buildCaseInsensitiveIndex(final CallbackInfo ci) {
        if (this.objects == null) {
            this.ssoptimizer$entityIdIndex = null;
            return;
        }
        final EntityIdIndex<SectorEntityToken> index = new EntityIdIndex<>();
        index.putAll(
                this.objects.getList(SectorEntityToken.class),
                BaseLocationOptMixin::ssoptimizer$isManagedIdEntity,
                SectorEntityToken::getId);
        this.ssoptimizer$entityIdIndex = index;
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
    private static @Nullable Collection<String> ssoptimizer$extractTags(final SectorEntityToken token) {
        if (token instanceof IndexedEntityTagBridge bridge) {
            return bridge.ssoptimizer$getRawTagsOrNull();
        }
        return token.getTags();
    }

    @Overwrite(remap = false)
    @SuppressWarnings("unchecked")
    public List<SectorEntityToken> getEntitiesWithTag(final @Nullable String tag) {
        final ObjectRepository repo = this.objects;
        if (repo == null) {
            return new ArrayList<>(0);
        }
        final LocationTagIndex<SectorEntityToken> index = ssoptimizer$getOrCreateTagIndex();
        if (!index.isInitialized()) {
            index.initialize(
                    repo.getList(SectorEntityToken.class),
                    entity -> entity instanceof IndexedEntityTagBridge,
                    BaseLocationOptMixin::ssoptimizer$extractTags);
        }
        return index.query(tag, SectorEntityToken::hasTag);
    }

    @Inject(method = "addObjectReal(Ljava/lang/Object;)V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$onObjectAdded(final @Nullable Object obj, final CallbackInfo ci) {
        if (!(obj instanceof SectorEntityToken token)) {
            return;
        }
        final String id = token.getId();
        if (this.idToEntity != null && id != null) {
            this.idToEntity.put(id, token);
        }
        if (this.ssoptimizer$entityIdIndex != null) {
            this.ssoptimizer$entityIdIndex.put(id, token, ssoptimizer$isManagedIdEntity(token));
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
    private void ssoptimizer$onObjectRemoved(final @Nullable Object obj, final CallbackInfo ci) {
        if (!(obj instanceof SectorEntityToken token)) {
            return;
        }
        final String id = token.getId();
        if (this.ssoptimizer$entityIdIndex != null) {
            this.ssoptimizer$entityIdIndex.remove(id, token);
            EntityIdIndex.syncExactMapOnRemove(this.ssoptimizer$entityIdIndex, this.idToEntity, id, token);
        } else if (this.idToEntity != null) {
            this.idToEntity = null;
        }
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

    @Inject(
            method = GameMixinSignatures.BaseLocation.ADVANCE_EVEN_IF_PAUSED,
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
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
    public void ssoptimizer$onEntityTagAdded(final @Nullable SectorEntityToken entity, final @Nullable String tag) {
        final LocationTagIndex<SectorEntityToken> index = this.ssoptimizer$tagIndex;
        if (index != null && index.isInitialized()) {
            index.onTagAdded(entity, tag);
        }
    }

    @Override
    public void ssoptimizer$onEntityTagRemoved(final @Nullable SectorEntityToken entity, final @Nullable String tag) {
        final LocationTagIndex<SectorEntityToken> index = this.ssoptimizer$tagIndex;
        if (index != null && index.isInitialized()) {
            index.onTagRemoved(entity, tag);
        }
    }

    @Override
    public void ssoptimizer$onEntityTagsCleared(final @Nullable SectorEntityToken entity,
                                                final @Nullable Collection<String> previousTags) {
        final LocationTagIndex<SectorEntityToken> index = this.ssoptimizer$tagIndex;
        if (index != null && index.isInitialized()) {
            index.onTagsCleared(entity, previousTags);
        }
    }

}
