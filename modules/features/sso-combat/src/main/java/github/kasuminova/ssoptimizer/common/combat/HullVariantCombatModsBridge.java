package github.kasuminova.ssoptimizer.common.combat;

import com.fs.starfarer.loading.specs.HullModSpec;

import java.util.List;

public interface HullVariantCombatModsBridge {

    List<HullModSpec> ssoptimizer$getCombatAdvanceMods();

    int ssoptimizer$getHullModsVersion();

    void ssoptimizer$invalidateCombatAdvanceMods();

}
