package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.loading.SpecStore;
import com.fs.starfarer.loading.specs.BaseWeaponSpec;
import com.fs.starfarer.loading.specs.HullModSpec;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.loading.specs.ShipHullSpec;
import com.fs.starfarer.loading.specs.WeaponSlot;
import github.kasuminova.ssoptimizer.common.campaign.CampaignHookClassifier;
import github.kasuminova.ssoptimizer.common.campaign.HullVariantCampaignModsBridge;
import github.kasuminova.ssoptimizer.common.campaign.HullVariantWeaponRenderBridge;
import github.kasuminova.ssoptimizer.common.campaign.ResolvedCampaignWeaponSlot;
import github.kasuminova.ssoptimizer.common.combat.HullVariantCombatModsBridge;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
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
        implements HullVariantCampaignModsBridge, HullVariantWeaponRenderBridge {
    @Shadow
    private LinkedHashSet<String> hullMods;
    @Shadow
    private transient ShipHullSpec hullSpec;
    @Shadow
    private Map<String, String> weapons;

    @Unique
    private transient List<HullModSpec> ssoptimizer$campaignAdvanceMods;
    @Unique
    private transient int ssoptimizer$cachedHullModSize = -1;
    @Unique
    private transient int ssoptimizer$cachedCampaignModsVersion = -1;
    @Unique
    private transient int ssoptimizer$cachedDModCount = -1;
    @Unique
    private transient int ssoptimizer$cachedDModHullModSize = -1;
    @Unique
    private transient int ssoptimizer$cachedDModVersion = -1;

    @Unique
    private transient ResolvedCampaignWeaponSlot[] ssoptimizer$allWeaponRenderSlots;
    @Unique
    private transient ResolvedCampaignWeaponSlot[] ssoptimizer$decorativeWeaponRenderSlots;
    @Unique
    private transient String ssoptimizer$missingWeaponSlotId;
    @Unique
    private transient ShipHullSpec ssoptimizer$cachedWeaponHullSpec;
    @Unique
    private transient int ssoptimizer$cachedWeaponCount = -1;

    @Override
    public List<HullModSpec> ssoptimizer$getCampaignAdvanceMods() {
        final LinkedHashSet<String> mods = this.hullMods;
        final int modsVersion = ((HullVariantCombatModsBridge) this).ssoptimizer$getHullModsVersion();
        if (mods == null || mods.isEmpty()) {
            this.ssoptimizer$campaignAdvanceMods = Collections.emptyList();
            this.ssoptimizer$cachedHullModSize = 0;
            this.ssoptimizer$cachedCampaignModsVersion = modsVersion;
            return Collections.emptyList();
        }
        final int currentSize = mods.size();
        if (this.ssoptimizer$campaignAdvanceMods != null
                && this.ssoptimizer$cachedCampaignModsVersion == modsVersion
                && this.ssoptimizer$cachedHullModSize == currentSize) {
            return this.ssoptimizer$campaignAdvanceMods;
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
        this.ssoptimizer$campaignAdvanceMods = result;
        this.ssoptimizer$cachedHullModSize = currentSize;
        this.ssoptimizer$cachedCampaignModsVersion = modsVersion;
        return result;
    }

    @Override
    public int ssoptimizer$getDModCount() {
        final LinkedHashSet<String> mods = this.hullMods;
        final int modsVersion = ((HullVariantCombatModsBridge) this).ssoptimizer$getHullModsVersion();
        if (mods == null || mods.isEmpty()) {
            this.ssoptimizer$cachedDModCount = 0;
            this.ssoptimizer$cachedDModHullModSize = 0;
            this.ssoptimizer$cachedDModVersion = modsVersion;
            return 0;
        }
        final int currentSize = mods.size();
        if (this.ssoptimizer$cachedDModCount >= 0
                && this.ssoptimizer$cachedDModVersion == modsVersion
                && this.ssoptimizer$cachedDModHullModSize == currentSize) {
            return this.ssoptimizer$cachedDModCount;
        }

        int count = 0;
        for (final String modId : mods) {
            final HullModSpec spec = SpecStore.getSpec(HullModSpec.class, modId);
            if (spec != null && spec.hasTag("dmod")) {
                count++;
            }
        }
        this.ssoptimizer$cachedDModCount = count;
        this.ssoptimizer$cachedDModHullModSize = currentSize;
        this.ssoptimizer$cachedDModVersion = modsVersion;
        return count;
    }

    @Override
    public void ssoptimizer$invalidateCampaignAdvanceMods() {
        this.ssoptimizer$campaignAdvanceMods = null;
        this.ssoptimizer$cachedHullModSize = -1;
        this.ssoptimizer$cachedCampaignModsVersion = -1;
        this.ssoptimizer$cachedDModCount = -1;
        this.ssoptimizer$cachedDModHullModSize = -1;
        this.ssoptimizer$cachedDModVersion = -1;
    }

    @Override
    public ResolvedCampaignWeaponSlot[] ssoptimizer$getResolvedCampaignWeaponSlots(final boolean renderAll,
                                                                                   final String hullId) {
        final Map<String, String> fitted = this.weapons;
        final ShipHullSpec spec = this.hullSpec;
        if (fitted == null || fitted.isEmpty() || spec == null) {
            return ResolvedCampaignWeaponSlot.EMPTY;
        }
        final int count = fitted.size();
        if (this.ssoptimizer$cachedWeaponCount != count
                || this.ssoptimizer$cachedWeaponHullSpec != spec
                || (this.ssoptimizer$allWeaponRenderSlots == null && this.ssoptimizer$missingWeaponSlotId == null)) {
            ssoptimizer$rebuildWeaponRenderCache(fitted, spec);
        }
        if (this.ssoptimizer$missingWeaponSlotId != null) {
            throw new RuntimeException("Slot id [" + this.ssoptimizer$missingWeaponSlotId
                    + "] not found on hull [" + hullId + "]");
        }
        return renderAll
                ? this.ssoptimizer$allWeaponRenderSlots
                : this.ssoptimizer$decorativeWeaponRenderSlots;
    }

    @Unique
    private void ssoptimizer$rebuildWeaponRenderCache(final Map<String, String> fitted,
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

        this.ssoptimizer$missingWeaponSlotId = missingSlot;
        this.ssoptimizer$allWeaponRenderSlots = all == null
                ? ResolvedCampaignWeaponSlot.EMPTY
                : all.toArray(new ResolvedCampaignWeaponSlot[0]);
        this.ssoptimizer$decorativeWeaponRenderSlots = decorative == null
                ? ResolvedCampaignWeaponSlot.EMPTY
                : decorative.toArray(new ResolvedCampaignWeaponSlot[0]);
        this.ssoptimizer$cachedWeaponHullSpec = spec;
        this.ssoptimizer$cachedWeaponCount = fitted.size();
    }

    @Override
    public void ssoptimizer$invalidateWeaponRenderCache() {
        this.ssoptimizer$allWeaponRenderSlots = null;
        this.ssoptimizer$decorativeWeaponRenderSlots = null;
        this.ssoptimizer$missingWeaponSlotId = null;
        this.ssoptimizer$cachedWeaponHullSpec = null;
        this.ssoptimizer$cachedWeaponCount = -1;
    }

    @Inject(method = {
            "addWeapon(Ljava/lang/String;Lcom/fs/starfarer/loading/specs/BaseWeaponSpec;Z)V",
            "clearSlot(Ljava/lang/String;)V",
            "clear(Z)V"
    }, at = @At("RETURN"), remap = false)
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
