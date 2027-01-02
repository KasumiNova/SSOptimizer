package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.campaign.Faction;
import com.fs.starfarer.campaign.FactionManager;
import com.fs.starfarer.loading.FactionSpec;
import com.fs.starfarer.loading.SpecStore;
import github.kasuminova.ssoptimizer.common.campaign.FactionRelationIndex;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Map;

@Mixin(targets = GameMixinSignatures.FactionManager.TARGET_CLASS, remap = false)
public abstract class FactionManagerOptMixin {

    private static final Logger LOGGER = Logger.getLogger(FactionManagerOptMixin.class);

    @Shadow
    private Map<String, Faction> factions;

    @Shadow
    private @Nullable Faction playerFaction;

    @Shadow
    private @Nullable Map<String, FactionManager.Relation> relations;

    @Unique
    private transient volatile @Nullable FactionRelationIndex<FactionManager.Relation> ssoptimizer$relationIndex;

    @Shadow
    protected abstract Object readResolve();

    @Inject(method = GameMixinSignatures.FactionManager.READ_RESOLVE, at = @At("HEAD"), remap = false)
    private void ssoptimizer$resetRelationIndexOnReadResolve(final CallbackInfoReturnable<Object> cir) {
        this.ssoptimizer$relationIndex = null;
    }

    @Inject(method = GameMixinSignatures.FactionManager.GET_PLAYER_FACTION, at = @At("HEAD"), remap = false)
    private void ssoptimizer$healOnGetPlayerFaction(final CallbackInfoReturnable<Faction> cir) {
        ssoptimizer$ensureFactionsSnapshotted();
    }

    @Inject(method = GameMixinSignatures.FactionManager.GET_FACTION, at = @At("HEAD"), remap = false)
    private void ssoptimizer$healOnGetFaction(final CallbackInfoReturnable<Faction> cir) {
        ssoptimizer$ensureFactionsSnapshotted();
    }

    @Inject(method = GameMixinSignatures.FactionManager.GET_ALL_FACTIONS, at = @At("HEAD"), remap = false)
    private void ssoptimizer$healOnGetAllFactions(final CallbackInfoReturnable<List<?>> cir) {
        ssoptimizer$ensureFactionsSnapshotted();
    }

    @Inject(
            method = GameMixinSignatures.FactionManager.GET_RELATION,
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void ssoptimizer$getRelationFast(final @Nullable String id1,
                                             final @Nullable String id2,
                                             final CallbackInfoReturnable<FactionManager.Relation> cir) {
        if (id1 == null || id2 == null) {
            return;
        }
        final FactionRelationIndex<FactionManager.Relation> index = this.ssoptimizer$relationIndex;
        if (index == null) {
            return;
        }
        final FactionManager.Relation cached = index.get(id1, id2);
        if (cached != null) {
            cir.setReturnValue(cached);
        }
    }

    @Inject(method = GameMixinSignatures.FactionManager.GET_RELATION, at = @At("RETURN"), remap = false)
    private void ssoptimizer$recordRelationMiss(final @Nullable String id1,
                                                final @Nullable String id2,
                                                final CallbackInfoReturnable<FactionManager.Relation> cir) {
        final FactionManager.Relation result = cir.getReturnValue();
        if (result == null || id1 == null || id2 == null) {
            return;
        }
        FactionRelationIndex<FactionManager.Relation> index = this.ssoptimizer$relationIndex;
        if (index == null) {
            synchronized (this) {
                index = this.ssoptimizer$relationIndex;
                if (index == null) {
                    index = new FactionRelationIndex<>();
                    this.ssoptimizer$relationIndex = index;
                }
            }
        }
        final boolean symmetric = !id1.equals(id2)
                && this.relations != null
                && this.relations.get(id2 + "_" + id1) == result;
        index.put(id1, id2, result, symmetric);
    }

    // player spec 注册完成前创建的阵营快照必须在读取时重建。
    @Unique
    private synchronized void ssoptimizer$ensureFactionsSnapshotted() {
        if (playerFaction != null || !SpecStore.hasSpec(FactionSpec.class, "player")) {
            return;
        }
        readResolve();
        playerFaction = factions.get("player");
        if (playerFaction != null) {
            LOGGER.warn("[SSOptimizer] FactionManager 构造早于 faction spec 注册，已重新快照：factions="
                    + factions.size() + "（CampaignEngine 被提前创建，请检查脚本线程上的 mod 静态初始化）");
        }
    }

}
