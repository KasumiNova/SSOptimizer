package github.kasuminova.ssoptimizer.common.combat;

import com.fs.starfarer.loading.specs.HullModSpec;

import java.util.LinkedHashSet;
import java.util.List;

public final class HullVariantCombatModsState {

    // 绑定宿主实例，防止 HullVariantSpec 浅拷贝后误清理原实例缓存。
    public final Object owner;

    public List<HullModSpec>     combatAdvanceMods;
    public LinkedHashSet<String> cachedCombatModsRef;

    public int cachedCombatHullModSize = -1;
    public int hullModsVersion;
    public int cachedCombatModsVersion = -1;

    public HullVariantCombatModsState(final Object owner) {
        this.owner = owner;
    }

}
