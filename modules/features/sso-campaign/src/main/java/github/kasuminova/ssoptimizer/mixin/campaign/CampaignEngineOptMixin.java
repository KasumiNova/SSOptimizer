package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.BaseLocation;
import com.fs.starfarer.util.InputEventList;
import github.kasuminova.ssoptimizer.common.campaign.BaseLocationIndexBridge;
import github.kasuminova.ssoptimizer.common.campaign.CampaignEngineIndexBridge;
import github.kasuminova.ssoptimizer.common.campaign.CampaignFrameClock;
import github.kasuminova.ssoptimizer.common.campaign.EntityIdIndex;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.apache.log4j.Logger;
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
import java.util.Map;
import java.util.Objects;

@Mixin(targets = GameMixinSignatures.CampaignEngine.TARGET_CLASS, remap = false)
public abstract class CampaignEngineOptMixin implements CampaignEngineIndexBridge {

    @Shadow
    private transient @Nullable Map<String, SectorEntityToken> idToEntity;

    @Unique
    private transient @Nullable EntityIdIndex<SectorEntityToken> ssoptimizer$entityIdIndex;

    @Unique
    private transient boolean ssoptimizer$indexReady;
    @Unique
    private transient boolean ssoptimizer$fastPathLogged;

    @Redirect(
            method = GameMixinSignatures.CampaignEngine.REPORT_BATTLE_OCCURRED,
            at = @At(value = "INVOKE", target = GameMixinSignatures.CampaignEngine.GET_EVENT_LISTENERS_TARGET),
            remap = false
    )
    private List<?> ssoptimizer$copyFleetEventListeners(final CampaignFleetAPI fleet) {
        // 监听器回调可能修改原列表，迭代前复制快照避免并发修改异常。
        return new ArrayList<>(fleet.getEventListeners());
    }

    @Inject(method = GameMixinSignatures.CampaignEngine.ADVANCE, at = @At("HEAD"), remap = false)
    private void ssoptimizer$advanceCampaignFrame(final float amount,
                                                  final InputEventList input,
                                                  final CallbackInfo ci) {
        CampaignFrameClock.advanceFrame();
    }

    @Inject(method = GameMixinSignatures.CampaignEngine.READ_RESOLVE, at = @At("RETURN"), remap = false)
    private void ssoptimizer$advanceFrameOnReadResolve(final CallbackInfoReturnable<Object> cir) {
        // 读档后推进大步长，确保所有短帧窗口缓存立即失效。
        CampaignFrameClock.advanceFrameBy(1024L);
    }

    @Inject(
            method = GameMixinSignatures.CampaignEngine.GET_ENTITY_BY_ID,
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void ssoptimizer$fastGetEntityById(final @Nullable String id,
                                               final CallbackInfoReturnable<@Nullable SectorEntityToken> cir) {
        final EntityIdIndex<SectorEntityToken> index = this.ssoptimizer$entityIdIndex;
        if (id == null || !this.ssoptimizer$indexReady || index == null) {
            return;
        }
        if (!this.ssoptimizer$fastPathLogged) {
            this.ssoptimizer$fastPathLogged = true;
            Logger.getLogger("ssoptimizer.mixin").debug(
                    "[SSOptimizer] CampaignEngine getEntityById 快速路径已生效");
        }

        final SectorEntityToken hit = index.get(id, SectorEntityToken::getId);
        if (hit == null) {
            cir.setReturnValue(null);
            return;
        }
        if (ssoptimizer$isEntityPresentInEngine(hit)) {
            cir.setReturnValue(hit);
            return;
        }
        this.idToEntity = null;
        final EntityIdIndex<SectorEntityToken> rebuilt = ssoptimizer$buildSectorEntityIdIndex();
        this.ssoptimizer$entityIdIndex = rebuilt;
        final SectorEntityToken refreshed = rebuilt.get(id, SectorEntityToken::getId);
        cir.setReturnValue(refreshed != null && ssoptimizer$isEntityPresentInEngine(refreshed) ? refreshed : null);
    }

    @Inject(method = GameMixinSignatures.CampaignEngine.READD_CHANGE_LISTENERS, at = @At("TAIL"), remap = false)
    private void ssoptimizer$buildIndexOnFirstFrame(final CallbackInfo ci) {
        if (this.ssoptimizer$indexReady) {
            return;
        }
        this.ssoptimizer$entityIdIndex = ssoptimizer$buildSectorEntityIdIndex();
        this.ssoptimizer$indexReady = true;
    }

    @Inject(method = GameMixinSignatures.CampaignEngine.REBUILD_ID_TO_ENTITY_MAP, at = @At("TAIL"), remap = false)
    private void ssoptimizer$rebuildCaseInsensitiveIndex(final CallbackInfo ci) {
        if (!this.ssoptimizer$indexReady) {
            return;
        }
        this.ssoptimizer$entityIdIndex = ssoptimizer$buildSectorEntityIdIndex();
    }

    @Inject(method = GameMixinSignatures.CampaignEngine.OBJECT_ADDED, at = @At("TAIL"), remap = false)
    private void ssoptimizer$onObjectAdded(final @Nullable Object object, final CallbackInfo ci) {
        if (!this.ssoptimizer$indexReady || this.ssoptimizer$entityIdIndex == null
                || !(object instanceof SectorEntityToken token)) {
            return;
        }
        this.ssoptimizer$entityIdIndex.put(token.getId(), token, ssoptimizer$isManagedIdEntity(token));
    }

    @Inject(method = GameMixinSignatures.CampaignEngine.OBJECT_REMOVED, at = @At("TAIL"), remap = false)
    private void ssoptimizer$onObjectRemoved(final @Nullable Object object, final CallbackInfo ci) {
        if (!this.ssoptimizer$indexReady || this.ssoptimizer$entityIdIndex == null
                || !(object instanceof SectorEntityToken token)) {
            return;
        }
        final String id = token.getId();
        // 实体若已迁入其他星系且仍受本引擎托管，旧位置的移除回调不得将其从全局索引中清除。
        if (ssoptimizer$isEntityPresentInEngine(token)) {
            if (this.idToEntity != null && id != null) {
                this.idToEntity.put(id, token);
            }
            return;
        }
        this.ssoptimizer$entityIdIndex.remove(id, token);
        EntityIdIndex.syncExactMapOnRemove(this.ssoptimizer$entityIdIndex, this.idToEntity, id, token);
    }

    @Inject(method = GameMixinSignatures.CampaignEngine.REMOVE_STAR_SYSTEM, at = @At("TAIL"), remap = false)
    private void ssoptimizer$onStarSystemRemoved(final @Nullable StarSystemAPI system, final CallbackInfo ci) {
        if (system == null || (this.ssoptimizer$entityIdIndex == null && this.idToEntity == null)) {
            return;
        }
        for (final SectorEntityToken token : system.getAllEntities()) {
            if (token == null || ssoptimizer$isEntityPresentInEngine(token)) {
                continue;
            }
            final String id = token.getId();
            if (this.ssoptimizer$entityIdIndex != null) {
                this.ssoptimizer$entityIdIndex.remove(id, token);
            }
            EntityIdIndex.syncExactMapOnRemove(this.ssoptimizer$entityIdIndex, this.idToEntity, id, token);
        }
    }

    @Override
    public void ssoptimizer$onEntityRenamed(final @Nullable SectorEntityToken entity,
                                            final @Nullable String oldId,
                                            final @Nullable String newId) {
        if (entity == null || Objects.equals(oldId, newId)) {
            return;
        }
        if (this.ssoptimizer$entityIdIndex != null) {
            this.ssoptimizer$entityIdIndex.rename(entity, oldId, newId);
        }
        EntityIdIndex.syncExactMapOnRename(this.ssoptimizer$entityIdIndex, this.idToEntity, entity, oldId, newId);
    }

    @Unique
    private boolean ssoptimizer$isEntityPresentInEngine(final SectorEntityToken entity) {
        final LocationAPI location = entity.getContainingLocation();
        if (location instanceof BaseLocationIndexBridge bridge) {
            return bridge.ssoptimizer$containsEntityForEngine(entity, this);
        }
        return location != null && location.getAllEntities().contains(entity);
    }

    @Unique
    private EntityIdIndex<SectorEntityToken> ssoptimizer$buildSectorEntityIdIndex() {
        final SectorAPI self = (SectorAPI) (Object) this;
        final EntityIdIndex<SectorEntityToken> index = new EntityIdIndex<>();
        ssoptimizer$putAll(index, self.getHyperspace());
        for (final LocationAPI system : self.getStarSystems()) {
            ssoptimizer$putAll(index, system);
        }
        return index;
    }

    @Unique
    private static boolean ssoptimizer$isManagedIdEntity(final SectorEntityToken token) {
        return token instanceof BaseCampaignEntity || token instanceof BaseLocation.LocationToken;
    }

    @Unique
    private static void ssoptimizer$putAll(final EntityIdIndex<SectorEntityToken> index,
                                           final @Nullable LocationAPI location) {
        if (location == null) {
            return;
        }
        index.putAll(location.getAllEntities(), CampaignEngineOptMixin::ssoptimizer$isManagedIdEntity, SectorEntityToken::getId);
    }

}
