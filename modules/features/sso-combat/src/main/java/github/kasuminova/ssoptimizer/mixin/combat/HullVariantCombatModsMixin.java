package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.loading.SpecStore;
import com.fs.starfarer.loading.specs.HullModSpec;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import github.kasuminova.ssoptimizer.common.combat.CombatHullModClassifier;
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

@Mixin(targets = GameClassNames.HULL_VARIANT_SPEC_DOTTED, remap = false)
public abstract class HullVariantCombatModsMixin implements HullVariantCombatModsBridge {
    @Shadow
    private LinkedHashSet<String> hullMods;

    @Unique
    private transient List<HullModSpec> ssoptimizer$combatAdvanceMods;
    @Unique
    private transient LinkedHashSet<String> ssoptimizer$cachedCombatModsRef;
    @Unique
    private transient int ssoptimizer$cachedCombatHullModSize = -1;
    @Unique
    private transient int ssoptimizer$hullModsVersion;
    @Unique
    private transient int ssoptimizer$cachedCombatModsVersion = -1;

    @Override
    public List<HullModSpec> ssoptimizer$getCombatAdvanceMods() {
        final LinkedHashSet<String> mods = this.hullMods;
        final int version = this.ssoptimizer$hullModsVersion;
        if (mods == null || mods.isEmpty()) {
            this.ssoptimizer$combatAdvanceMods = Collections.emptyList();
            this.ssoptimizer$cachedCombatModsRef = mods;
            this.ssoptimizer$cachedCombatHullModSize = 0;
            this.ssoptimizer$cachedCombatModsVersion = version;
            return Collections.emptyList();
        }
        final int currentSize = mods.size();
        if (this.ssoptimizer$combatAdvanceMods != null
                && this.ssoptimizer$cachedCombatModsVersion == version
                && this.ssoptimizer$cachedCombatModsRef == mods
                && this.ssoptimizer$cachedCombatHullModSize == currentSize) {
            return this.ssoptimizer$combatAdvanceMods;
        }

        List<HullModSpec> active = null;
        for (final String modId : mods) {
            final HullModSpec spec = SpecStore.getSpec(HullModSpec.class, modId);
            if (spec == null) {
                throw new RuntimeException("Hullmod " + modId + " not found!");
            }
            if (CombatHullModClassifier.hasShipCombatAdvance(spec.getEffect())) {
                if (active == null) {
                    active = new ArrayList<>(2);
                }
                active.add(spec);
            }
        }
        final List<HullModSpec> result = active == null ? Collections.emptyList() : List.copyOf(active);
        this.ssoptimizer$combatAdvanceMods = result;
        this.ssoptimizer$cachedCombatModsRef = mods;
        this.ssoptimizer$cachedCombatHullModSize = currentSize;
        this.ssoptimizer$cachedCombatModsVersion = version;
        return result;
    }

    @Override
    public int ssoptimizer$getHullModsVersion() {
        return this.ssoptimizer$hullModsVersion;
    }

    @Override
    public void ssoptimizer$invalidateCombatAdvanceMods() {
        this.ssoptimizer$hullModsVersion++;
        this.ssoptimizer$combatAdvanceMods = null;
        this.ssoptimizer$cachedCombatModsRef = null;
        this.ssoptimizer$cachedCombatHullModSize = -1;
        this.ssoptimizer$cachedCombatModsVersion = -1;
    }

    @Inject(method = {
            "addMod(Ljava/lang/String;)V",
            "removeMod(Ljava/lang/String;)V",
            "clearHullMods()V",
            "addPermaMod(Ljava/lang/String;)V",
            "addPermaMod(Ljava/lang/String;Z)V",
            "removePermaMod(Ljava/lang/String;)V",
            "clearPermaMods()V",
            "clear(Z)V",
            "setHullSpec(Lcom/fs/starfarer/loading/specs/ShipHullSpec;)V"
    }, at = @At("RETURN"), remap = false)
    private void ssoptimizer$onCombatHullModsMutated(final CallbackInfo ci) {
        ssoptimizer$invalidateCombatAdvanceMods();
    }

    @Inject(method = "readResolve()Ljava/lang/Object;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$onCombatReadResolve(final CallbackInfoReturnable<Object> cir) {
        ssoptimizer$invalidateCombatAdvanceMods();
    }

    @Inject(method = "clone()Lcom/fs/starfarer/loading/specs/HullVariantSpec;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$onCombatClone(final CallbackInfoReturnable<HullVariantSpec> cir) {
        final HullVariantSpec cloned = cir.getReturnValue();
        if (cloned != null) {
            ((HullVariantCombatModsBridge) (Object) cloned).ssoptimizer$invalidateCombatAdvanceMods();
        }
    }
}
