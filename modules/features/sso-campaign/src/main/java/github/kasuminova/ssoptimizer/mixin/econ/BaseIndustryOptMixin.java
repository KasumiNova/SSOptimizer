package github.kasuminova.ssoptimizer.mixin.econ;

import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MutableCommodityQuantity;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.econ.impl.BaseIndustry;
import github.kasuminova.ssoptimizer.common.campaign.econ.IndustryCommoditySnapshotCache;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Mixin(targets = GameMixinSignatures.BaseIndustry.TARGET_CLASS, remap = false)
public abstract class BaseIndustryOptMixin {

    @Shadow
    protected @Nullable MarketAPI market;

    @Shadow
    protected @Nullable Map<String, MutableCommodityQuantity> supply;
    @Shadow
    protected @Nullable Map<String, MutableCommodityQuantity> demand;

    @Unique
    private transient @Nullable IndustryCommoditySnapshotCache ssoptimizer$demandCache;
    @Unique
    private transient @Nullable IndustryCommoditySnapshotCache ssoptimizer$supplyCache;

    @Inject(method = "isDisrupted()Z", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$shortCircuitEmptyMemory(final CallbackInfoReturnable<Boolean> cir) {
        if (this.market == null) {
            cir.setReturnValue(false);
            return;
        }
        final MemoryAPI memory = this.market.getMemoryWithoutUpdate();
        if (memory == null || memory.isEmpty()) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "getAllDemand()Ljava/util/List;", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$getAllDemandCached(final CallbackInfoReturnable<List<MutableCommodityQuantity>> cir) {
        final Map<String, MutableCommodityQuantity> map = this.demand;
        if (map == null) {
            return;
        }
        if (map.isEmpty()) {
            if (this.ssoptimizer$demandCache != null) {
                this.ssoptimizer$demandCache.reset();
            }
            cir.setReturnValue(new ArrayList<>(0));
            return;
        }
        IndustryCommoditySnapshotCache cache = this.ssoptimizer$demandCache;
        if (cache == null) {
            cache = new IndustryCommoditySnapshotCache();
            this.ssoptimizer$demandCache = cache;
        }
        cir.setReturnValue(cache.getPositive(map));
    }

    @Inject(method = "getAllSupply()Ljava/util/List;", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$getAllSupplyCached(final CallbackInfoReturnable<List<MutableCommodityQuantity>> cir) {
        final Map<String, MutableCommodityQuantity> map = this.supply;
        if (map == null) {
            return;
        }
        if (map.isEmpty()) {
            if (this.ssoptimizer$supplyCache != null) {
                this.ssoptimizer$supplyCache.reset();
            }
            cir.setReturnValue(new ArrayList<>(0));
            return;
        }
        IndustryCommoditySnapshotCache cache = this.ssoptimizer$supplyCache;
        if (cache == null) {
            cache = new IndustryCommoditySnapshotCache();
            this.ssoptimizer$supplyCache = cache;
        }
        cir.setReturnValue(cache.getPositive(map));
    }

    @Inject(
            method = {
                    "demand(Ljava/lang/String;I)V",
                    "demand(Ljava/lang/String;ILjava/lang/String;)V",
                    "demand(ILjava/lang/String;ILjava/lang/String;)V",
                    "demand(Ljava/lang/String;Ljava/lang/String;ILjava/lang/String;)V"
            },
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$invalidateDemandOnMutate(final CallbackInfo ci) {
        if (this.ssoptimizer$demandCache != null) {
            this.ssoptimizer$demandCache.markDirty();
        }
    }

    @Inject(
            method = {
                    "supply(Ljava/lang/String;I)V",
                    "supply(Ljava/lang/String;ILjava/lang/String;)V",
                    "supply(ILjava/lang/String;ILjava/lang/String;)V",
                    "supply(Ljava/lang/String;Ljava/lang/String;ILjava/lang/String;)V"
            },
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$invalidateSupplyOnMutate(final CallbackInfo ci) {
        if (this.ssoptimizer$supplyCache != null) {
            this.ssoptimizer$supplyCache.markDirty();
        }
    }

    @Inject(
            method = "getDemand(Ljava/lang/String;)Lcom/fs/starfarer/api/campaign/econ/MutableCommodityQuantity;",
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/util/Map;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void ssoptimizer$invalidateDemandOnInsert(final String commodityId,
                                                      final CallbackInfoReturnable<MutableCommodityQuantity> cir) {
        if (this.ssoptimizer$demandCache != null) {
            this.ssoptimizer$demandCache.markDirty();
        }
    }

    @Inject(
            method = "getSupply(Ljava/lang/String;)Lcom/fs/starfarer/api/campaign/econ/MutableCommodityQuantity;",
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/util/Map;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void ssoptimizer$invalidateSupplyOnInsert(final String commodityId,
                                                      final CallbackInfoReturnable<MutableCommodityQuantity> cir) {
        if (this.ssoptimizer$supplyCache != null) {
            this.ssoptimizer$supplyCache.markDirty();
        }
    }

    @Inject(
            method = {
                    "apply(Z)V",
                    "unapply()V",
                    "reapply()V",
                    "clearUnmodified()V"
            },
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$invalidateAllOnLifecycleMutate(final CallbackInfo ci) {
        if (this.ssoptimizer$demandCache != null) {
            this.ssoptimizer$demandCache.markDirty();
        }
        if (this.ssoptimizer$supplyCache != null) {
            this.ssoptimizer$supplyCache.markDirty();
        }
    }

    @Inject(
            method = {
                    "doPreSaveCleanup()V",
                    "doPostSaveRestore()V"
            },
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$resetCachesOnSaveBoundary(final CallbackInfo ci) {
        ssoptimizer$resetCommodityCaches();
    }

    @Inject(method = "readResolve()Ljava/lang/Object;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$resetCachesOnReadResolve(final CallbackInfoReturnable<Object> cir) {
        ssoptimizer$resetCommodityCaches();
    }

    @Inject(
            method = "clone()Lcom/fs/starfarer/api/impl/campaign/econ/impl/BaseIndustry;",
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$resetCachesOnClone(final CallbackInfoReturnable<BaseIndustry> cir) {
        final BaseIndustry cloned = cir.getReturnValue();
        if (cloned != null && (Object) cloned != this) {
            ((BaseIndustryOptMixin) (Object) cloned).ssoptimizer$resetCommodityCaches();
        }
    }

    @Unique
    private void ssoptimizer$resetCommodityCaches() {
        // Object.clone() 会浅拷贝缓存字段，重置为 null 让克隆体后续按需创建独立缓存。
        this.ssoptimizer$demandCache = null;
        this.ssoptimizer$supplyCache = null;
    }

}
