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

/**
 * 缓存 {@code HullVariantSpec} 在战斗每帧需要执行 {@code advanceInCombat} 的船插列表，
 * 消除 {@code Ship.advance} 每帧调用 {@code getAllMods()} 造成的 {@code ArrayList}/迭代器分配与 {@code SpecStore} 查表。
 * 保持原版 {@code hullMods} 字段类型与缺失船插异常语义不变，所有缓存字段均标记 {@code transient} 不影响存档序列化。
 */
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
    private transient boolean ssoptimizer$combatAdvanceDirty = true;

    @Override
    public List<HullModSpec> ssoptimizer$getCombatAdvanceMods() {
        final LinkedHashSet<String> mods = this.hullMods;
        if (mods == null || mods.isEmpty()) {
            this.ssoptimizer$combatAdvanceMods = Collections.emptyList();
            this.ssoptimizer$cachedCombatModsRef = mods;
            this.ssoptimizer$cachedCombatHullModSize = 0;
            this.ssoptimizer$combatAdvanceDirty = false;
            return Collections.emptyList();
        }
        final int currentSize = mods.size();
        if (!this.ssoptimizer$combatAdvanceDirty
                && this.ssoptimizer$combatAdvanceMods != null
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
        this.ssoptimizer$combatAdvanceDirty = false;
        return result;
    }

    @Override
    public void ssoptimizer$invalidateCombatAdvanceMods() {
        this.ssoptimizer$combatAdvanceMods = null;
        this.ssoptimizer$cachedCombatModsRef = null;
        this.ssoptimizer$cachedCombatHullModSize = -1;
        this.ssoptimizer$combatAdvanceDirty = true;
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
        if (cloned instanceof HullVariantCombatModsBridge bridge) {
            bridge.ssoptimizer$invalidateCombatAdvanceMods();
        }
    }
}
