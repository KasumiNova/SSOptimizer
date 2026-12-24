package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.util.InputEventList;
import github.kasuminova.ssoptimizer.common.campaign.CampaignFrameClock;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Mixin(targets = GameMixinSignatures.CampaignEngine.TARGET_CLASS, remap = false)
public abstract class CampaignEngineOptMixin {
    @Shadow
    private transient Map<String, SectorEntityToken> idToEntity;

    @Unique
    private transient Map<String, SectorEntityToken> ssoptimizer$idToEntityCI;
    @Unique
    private transient boolean ssoptimizer$indexReady;
    @Unique
    private transient boolean ssoptimizer$fastPathLogged;

    @Redirect(
            method = GameMixinSignatures.CampaignEngine.REPORT_BATTLE_OCCURRED,
            at = @At(value = "INVOKE", target = GameMixinSignatures.CampaignEngine.GET_EVENT_LISTENERS_TARGET),
            remap = false)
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

    @Inject(method = GameMixinSignatures.CampaignEngine.GET_ENTITY_BY_ID,
            at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$fastGetEntityById(final String id, final CallbackInfoReturnable<SectorEntityToken> cir) {
        if (id == null || this.idToEntity == null
                || !this.ssoptimizer$indexReady || this.ssoptimizer$idToEntityCI == null) {
            return;
        }
        if (!this.ssoptimizer$fastPathLogged) {
            this.ssoptimizer$fastPathLogged = true;
            org.apache.log4j.Logger.getLogger("ssoptimizer.mixin").debug(
                    "[SSOptimizer] CampaignEngine getEntityById 快速路径已生效");
        }

        SectorEntityToken hit = this.idToEntity.get(id);
        if (hit == null) {
            hit = this.ssoptimizer$idToEntityCI.get(id.toLowerCase(Locale.ROOT));
        }
        if (hit == null) {
            cir.setReturnValue(null);
            return;
        }
        final LocationAPI location = hit.getContainingLocation();
        if (location != null && location.getAllEntities().contains(hit)) {
            cir.setReturnValue(hit);
        }
    }

    @Inject(method = GameMixinSignatures.CampaignEngine.READD_CHANGE_LISTENERS, at = @At("TAIL"), remap = false)
    private void ssoptimizer$buildIndexOnFirstFrame(final CallbackInfo ci) {
        if (this.ssoptimizer$indexReady) {
            return;
        }
        final SectorAPI self = (SectorAPI) (Object) this;
        final Map<String, SectorEntityToken> index = new HashMap<>();
        ssoptimizer$putAll(index, self.getHyperspace());
        for (final LocationAPI system : self.getStarSystems()) {
            ssoptimizer$putAll(index, system);
        }
        this.ssoptimizer$idToEntityCI = index;
        this.ssoptimizer$indexReady = true;
    }

    @Inject(method = GameMixinSignatures.CampaignEngine.REBUILD_ID_TO_ENTITY_MAP, at = @At("TAIL"), remap = false)
    private void ssoptimizer$rebuildCaseInsensitiveIndex(final CallbackInfo ci) {
        if (!this.ssoptimizer$indexReady) {
            return;
        }
        final Map<String, SectorEntityToken> index = new HashMap<>();
        for (final Map.Entry<String, SectorEntityToken> entry : this.idToEntity.entrySet()) {
            if (entry.getKey() != null) {
                index.put(entry.getKey().toLowerCase(Locale.ROOT), entry.getValue());
            }
        }
        this.ssoptimizer$idToEntityCI = index;
    }

    @Inject(method = GameMixinSignatures.CampaignEngine.OBJECT_ADDED, at = @At("TAIL"), remap = false)
    private void ssoptimizer$onObjectAdded(final Object object, final CallbackInfo ci) {
        if (!this.ssoptimizer$indexReady || this.ssoptimizer$idToEntityCI == null
                || !(object instanceof SectorEntityToken token)) {
            return;
        }
        final String id = token.getId();
        if (id != null) {
            this.ssoptimizer$idToEntityCI.put(id.toLowerCase(Locale.ROOT), token);
        }
    }

    @Inject(method = GameMixinSignatures.CampaignEngine.OBJECT_REMOVED, at = @At("TAIL"), remap = false)
    private void ssoptimizer$onObjectRemoved(final Object object, final CallbackInfo ci) {
        if (!this.ssoptimizer$indexReady || this.ssoptimizer$idToEntityCI == null
                || !(object instanceof SectorEntityToken token)) {
            return;
        }
        final String id = token.getId();
        if (id != null) {
            this.ssoptimizer$idToEntityCI.remove(id.toLowerCase(Locale.ROOT));
        }
    }

    @Unique
    private static void ssoptimizer$putAll(final Map<String, SectorEntityToken> index, final LocationAPI location) {
        if (location == null) {
            return;
        }
        for (final SectorEntityToken entity : location.getAllEntities()) {
            final String id = entity.getId();
            if (id != null) {
                index.put(id.toLowerCase(Locale.ROOT), entity);
            }
        }
    }
}
