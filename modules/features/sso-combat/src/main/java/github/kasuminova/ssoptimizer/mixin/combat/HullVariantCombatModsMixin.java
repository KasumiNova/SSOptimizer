package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.loading.SpecStore;
import com.fs.starfarer.loading.specs.HullModSpec;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import github.kasuminova.ssoptimizer.common.combat.CombatHullModClassifier;
import github.kasuminova.ssoptimizer.common.combat.HullVariantCombatModsBridge;
import github.kasuminova.ssoptimizer.common.combat.HullVariantCombatModsState;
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

@Mixin(targets = GameClassNames.HULL_VARIANT_SPEC_DOTTED, remap = false)
public abstract class HullVariantCombatModsMixin implements HullVariantCombatModsBridge {

    @Shadow
    private LinkedHashSet<String> hullMods;

    @Unique
    private transient @Nullable HullVariantCombatModsState ssoptimizer$combatModsState;

    @Unique
    private HullVariantCombatModsState ssoptimizer$ensureCombatModsState() {
        HullVariantCombatModsState state = this.ssoptimizer$combatModsState;
        if (state == null || state.owner != (Object) this) {
            state = new HullVariantCombatModsState(this);
            this.ssoptimizer$combatModsState = state;
        }
        return state;
    }

    @Override
    public List<HullModSpec> ssoptimizer$getCombatAdvanceMods() {
        final HullVariantCombatModsState state = this.ssoptimizer$ensureCombatModsState();
        final LinkedHashSet<String> mods = this.hullMods;
        final int version = state.hullModsVersion;
        if (mods == null || mods.isEmpty()) {
            state.combatAdvanceMods = Collections.emptyList();
            state.cachedCombatModsRef = mods;
            state.cachedCombatHullModSize = 0;
            state.cachedCombatModsVersion = version;
            return Collections.emptyList();
        }
        final int currentSize = mods.size();
        if (state.combatAdvanceMods != null
                && state.cachedCombatModsVersion == version
                && state.cachedCombatModsRef == mods
                && state.cachedCombatHullModSize == currentSize) {
            return state.combatAdvanceMods;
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
        state.combatAdvanceMods = result;
        state.cachedCombatModsRef = mods;
        state.cachedCombatHullModSize = currentSize;
        state.cachedCombatModsVersion = version;
        return result;
    }

    @Override
    public int ssoptimizer$getHullModsVersion() {
        final HullVariantCombatModsState state = this.ssoptimizer$combatModsState;
        return state != null && state.owner == (Object) this ? state.hullModsVersion : 0;
    }

    @Override
    public void ssoptimizer$invalidateCombatAdvanceMods() {
        final HullVariantCombatModsState state = this.ssoptimizer$ensureCombatModsState();
        state.hullModsVersion++;
        state.combatAdvanceMods = null;
        state.cachedCombatModsRef = null;
        state.cachedCombatHullModSize = -1;
        state.cachedCombatModsVersion = -1;
    }

    @Inject(
            method = {
                    "addMod(Ljava/lang/String;)V",
                    "removeMod(Ljava/lang/String;)V",
                    "clearHullMods()V",
                    "addPermaMod(Ljava/lang/String;)V",
                    "addPermaMod(Ljava/lang/String;Z)V",
                    "removePermaMod(Ljava/lang/String;)V",
                    "clearPermaMods()V",
                    "clear(Z)V",
                    "setHullSpec(Lcom/fs/starfarer/loading/specs/ShipHullSpec;)V"
            },
            at = @At("RETURN"),
            remap = false
    )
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
