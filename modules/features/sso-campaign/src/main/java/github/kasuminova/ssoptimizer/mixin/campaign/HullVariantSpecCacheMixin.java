package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.loading.SpecStore;
import com.fs.starfarer.loading.specs.BaseWeaponSpec;
import com.fs.starfarer.loading.specs.HullModSpec;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.loading.specs.ShipHullSpec;
import com.fs.starfarer.loading.specs.WeaponSlot;
import github.kasuminova.ssoptimizer.common.campaign.CampaignHookClassifier;
import github.kasuminova.ssoptimizer.common.campaign.HullVariantCampaignModsBridge;
import github.kasuminova.ssoptimizer.common.campaign.HullVariantSpecCacheState;
import github.kasuminova.ssoptimizer.common.campaign.HullVariantWeaponRenderBridge;
import github.kasuminova.ssoptimizer.common.campaign.ResolvedCampaignWeaponSlot;
import github.kasuminova.ssoptimizer.common.combat.HullVariantCombatModsBridge;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

@Mixin(targets = GameClassNames.HULL_VARIANT_SPEC_DOTTED, remap = false)
public abstract class HullVariantSpecCacheMixin
        implements
            HullVariantCampaignModsBridge,
            HullVariantWeaponRenderBridge {

    @Shadow
    private @Nullable LinkedHashSet<String>  hullMods;
    @Shadow
    private transient @Nullable ShipHullSpec hullSpec;
    @Shadow
    private @Nullable Map<String, String>    weapons;

    @Unique
    private transient @Nullable HullVariantSpecCacheState ssoptimizer$specCacheState;

    @Unique
    private HullVariantSpecCacheState ssoptimizer$ensureSpecCacheState() {
        HullVariantSpecCacheState state = this.ssoptimizer$specCacheState;
        if (state == null || state.owner != (Object) this) {
            state = new HullVariantSpecCacheState(this);
            this.ssoptimizer$specCacheState = state;
        }
        return state;
    }

    @Override
    public List<HullModSpec> ssoptimizer$getCampaignAdvanceMods() {
        final HullVariantSpecCacheState state = ssoptimizer$ensureSpecCacheState();
        final LinkedHashSet<String> mods = this.hullMods;
        final int modsVersion = ((HullVariantCombatModsBridge) this).ssoptimizer$getHullModsVersion();
        if (mods == null || mods.isEmpty()) {
            state.campaignAdvanceMods = Collections.emptyList();
            state.cachedHullModSize = 0;
            state.cachedCampaignModsVersion = modsVersion;
            return Collections.emptyList();
        }
        final int currentSize = mods.size();
        final List<HullModSpec> cached = state.campaignAdvanceMods;
        if (cached != null
                && state.cachedCampaignModsVersion == modsVersion
                && state.cachedHullModSize == currentSize) {
            return cached;
        }

        List<HullModSpec> active = null;
        for (final String modId : mods) {
            final HullModSpec spec = SpecStore.getSpec(HullModSpec.class, modId);
            if (spec != null && CampaignHookClassifier.hasShipCampaignAdvance(spec.getEffect())) {
                if (active == null) {
                    active = new ArrayList<>(2);
                }
                active.add(spec);
            }
        }
        final List<HullModSpec> result = active == null ? Collections.emptyList() : active;
        state.campaignAdvanceMods = result;
        state.cachedHullModSize = currentSize;
        state.cachedCampaignModsVersion = modsVersion;
        return result;
    }

    @Override
    public int ssoptimizer$getDModCount() {
        final HullVariantSpecCacheState state = ssoptimizer$ensureSpecCacheState();
        final LinkedHashSet<String> mods = this.hullMods;
        final int modsVersion = ((HullVariantCombatModsBridge) this).ssoptimizer$getHullModsVersion();
        if (mods == null || mods.isEmpty()) {
            state.cachedDModCount = 0;
            state.cachedDModHullModSize = 0;
            state.cachedDModVersion = modsVersion;
            return 0;
        }
        final int currentSize = mods.size();
        if (state.cachedDModCount >= 0
                && state.cachedDModVersion == modsVersion
                && state.cachedDModHullModSize == currentSize) {
            return state.cachedDModCount;
        }

        int count = 0;
        for (final String modId : mods) {
            final HullModSpec spec = SpecStore.getSpec(HullModSpec.class, modId);
            if (spec != null && spec.hasTag("dmod")) {
                count++;
            }
        }
        state.cachedDModCount = count;
        state.cachedDModHullModSize = currentSize;
        state.cachedDModVersion = modsVersion;
        return count;
    }

    @Override
    public void ssoptimizer$invalidateCampaignAdvanceMods() {
        final HullVariantSpecCacheState state = this.ssoptimizer$specCacheState;
        if (state == null || state.owner != (Object) this) {
            this.ssoptimizer$specCacheState = null;
            return;
        }
        state.campaignAdvanceMods = null;
        state.cachedHullModSize = -1;
        state.cachedCampaignModsVersion = -1;
        state.cachedDModCount = -1;
        state.cachedDModHullModSize = -1;
        state.cachedDModVersion = -1;
    }

    @Override
    public ResolvedCampaignWeaponSlot[] ssoptimizer$getResolvedCampaignWeaponSlots(final boolean renderAll,
                                                                                   final @Nullable String hullId) {
        final Map<String, String> fitted = this.weapons;
        final ShipHullSpec spec = this.hullSpec;
        if (fitted == null || fitted.isEmpty() || spec == null) {
            return ResolvedCampaignWeaponSlot.EMPTY;
        }
        final HullVariantSpecCacheState state = ssoptimizer$ensureSpecCacheState();
        final int count = fitted.size();
        ResolvedCampaignWeaponSlot[] allSlots = state.allWeaponRenderSlots;
        ResolvedCampaignWeaponSlot[] decorativeSlots = state.decorativeWeaponRenderSlots;
        if (state.cachedWeaponCount != count
                || state.cachedWeaponHullSpec != spec
                || ((allSlots == null || decorativeSlots == null) && state.missingWeaponSlotId == null)) {
            ssoptimizer$rebuildWeaponRenderCache(state, fitted, spec);
            allSlots = state.allWeaponRenderSlots;
            decorativeSlots = state.decorativeWeaponRenderSlots;
        }
        if (state.missingWeaponSlotId != null) {
            throw new RuntimeException("Slot id [" + state.missingWeaponSlotId
                    + "] not found on hull [" + hullId + "]");
        }
        final ResolvedCampaignWeaponSlot[] result = renderAll ? allSlots : decorativeSlots;
        return result != null ? result : ResolvedCampaignWeaponSlot.EMPTY;
    }

    @Unique
    private void ssoptimizer$rebuildWeaponRenderCache(final HullVariantSpecCacheState state,
                                                      final Map<String, String> fitted,
                                                      final ShipHullSpec spec) {
        List<ResolvedCampaignWeaponSlot> all = null;
        List<ResolvedCampaignWeaponSlot> decorative = null;
        String missingSlot = null;

        for (final Map.Entry<String, String> entry : fitted.entrySet()) {
            final String slotId = entry.getKey();
            final WeaponSlot slot = spec.getWeaponSlot(slotId);
            if (slot == null) {
                missingSlot = slotId;
                break;
            }
            final String weaponId = entry.getValue();
            final BaseWeaponSpec weaponSpec = weaponId == null
                    ? null
                    : SpecStore.getSpec(BaseWeaponSpec.class, weaponId);
            if (weaponSpec == null
                    || weaponSpec.hasHint(BaseWeaponSpec.WeaponRenderHint.NEVER_RENDER_IN_CAMPAIGN)) {
                continue;
            }
            final ResolvedCampaignWeaponSlot resolved = new ResolvedCampaignWeaponSlot(slot, weaponSpec);
            if (all == null) {
                all = new ArrayList<>(fitted.size());
            }
            all.add(resolved);
            if (resolved.decorative) {
                if (decorative == null) {
                    decorative = new ArrayList<>(2);
                }
                decorative.add(resolved);
            }
        }

        state.missingWeaponSlotId = missingSlot;
        state.allWeaponRenderSlots = all == null
                ? ResolvedCampaignWeaponSlot.EMPTY
                : all.toArray(new ResolvedCampaignWeaponSlot[0]);
        state.decorativeWeaponRenderSlots = decorative == null
                ? ResolvedCampaignWeaponSlot.EMPTY
                : decorative.toArray(new ResolvedCampaignWeaponSlot[0]);
        state.cachedWeaponHullSpec = spec;
        state.cachedWeaponCount = fitted.size();
    }

    @Override
    public void ssoptimizer$invalidateWeaponRenderCache() {
        final HullVariantSpecCacheState state = this.ssoptimizer$specCacheState;
        if (state == null || state.owner != (Object) this) {
            this.ssoptimizer$specCacheState = null;
            return;
        }
        state.allWeaponRenderSlots = null;
        state.decorativeWeaponRenderSlots = null;
        state.missingWeaponSlotId = null;
        state.cachedWeaponHullSpec = null;
        state.cachedWeaponCount = -1;
    }

    @Inject(
            method = {
                    "addWeapon(Ljava/lang/String;Lcom/fs/starfarer/loading/specs/BaseWeaponSpec;Z)V",
                    "clearSlot(Ljava/lang/String;)V",
                    "clear(Z)V"
            },
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$onWeaponsMutated(final CallbackInfo ci) {
        ssoptimizer$invalidateWeaponRenderCache();
    }

    @Inject(method = "setHullSpec(Lcom/fs/starfarer/loading/specs/ShipHullSpec;)V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$onHullSpecChanged(final CallbackInfo ci) {
        ssoptimizer$invalidateCampaignAdvanceMods();
        ssoptimizer$invalidateWeaponRenderCache();
    }

    @Inject(method = "readResolve()Ljava/lang/Object;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$onReadResolve(final CallbackInfoReturnable<Object> cir) {
        ssoptimizer$invalidateCampaignAdvanceMods();
        ssoptimizer$invalidateWeaponRenderCache();
    }

    @Inject(method = "clone()Lcom/fs/starfarer/loading/specs/HullVariantSpec;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$onClone(final CallbackInfoReturnable<HullVariantSpec> cir) {
        final HullVariantSpec cloned = cir.getReturnValue();
        if (cloned instanceof HullVariantCampaignModsBridge modsBridge) {
            modsBridge.ssoptimizer$invalidateCampaignAdvanceMods();
        }
        if (cloned instanceof HullVariantWeaponRenderBridge weaponBridge) {
            weaponBridge.ssoptimizer$invalidateWeaponRenderCache();
        }
    }

}
