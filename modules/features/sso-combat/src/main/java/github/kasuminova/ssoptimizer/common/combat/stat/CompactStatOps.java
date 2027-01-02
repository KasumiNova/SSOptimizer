package github.kasuminova.ssoptimizer.common.combat.stat;

import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.StatBonus;
import github.kasuminova.ssoptimizer.common.combat.StatMutationBridge;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.LinkedHashMap;

/**
 * {@code MutableStat}、{@code StatBonus} 与 {@code MutableStatWithTempMods} 的静态委托实现。
 * 由 {@code CompactStatMapProcessor} 生成的极短方法桩直接调用。
 */
public final class CompactStatOps {

    private static final MutableStat.StatModType[] SLOT_TYPES = {
            MutableStat.StatModType.FLAT,
            MutableStat.StatModType.PERCENT,
            MutableStat.StatModType.MULT
    };

    private CompactStatOps() {
    }

    public static MutableStat createMutableStatCopy(final MutableStat self) {
        final MutableStat copy = new MutableStat(self.getBaseValue());
        if (!self.isUnmodified()) {
            copy.applyMods(self);
        }
        return copy;
    }

    public static StatBonus createStatBonusCopy(final StatBonus self) {
        final StatBonus copy = new StatBonus();
        if (!self.isUnmodified()) {
            copy.applyMods(self);
        }
        return copy;
    }

    private static CompactStatModMap requireMapSlot(final CompactStatMapOwner owner, final int slot) {
        final CompactStatModMap map = owner.ssoptimizer$getMapSlot(slot, true);
        if (map == null) {
            throw new IllegalStateException("CompactStatMapOwner returned null when create=true: slot=" + slot);
        }
        return map;
    }

    public static void applyMods(final CompactStatMapOwner dest, final Object src) {
        final CompactStatMapOwner srcOwner = (CompactStatMapOwner) src;
        for (int slot = 0; slot < 3; slot++) {
            final CompactStatModMap srcMap = srcOwner.ssoptimizer$getMapSlot(slot, false);
            if (srcMap != null && !srcMap.isEmpty()) {
                srcMap.copyInto(requireMapSlot(dest, slot));
            }
        }
    }

    public static boolean isUnmodified(final CompactStatMapOwner owner) {
        final CompactStatModMap flat = owner.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_FLAT, false);
        if (flat != null && !flat.isEmpty()) {
            return false;
        }
        final CompactStatModMap mult = owner.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_MULT, false);
        if (mult != null && !mult.isEmpty()) {
            return false;
        }
        final CompactStatModMap pct = owner.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_PERCENT, false);
        return pct == null || pct.isEmpty();
    }

    public static HashMap<String, MutableStat.StatMod> getMapView(final CompactStatMapOwner owner, final int slot) {
        return new CompactStatModHashMapView(owner, slot);
    }

    public static MutableStat.@Nullable StatMod getStatMod(final CompactStatMapOwner owner,
                                                           final int slot,
                                                           final @Nullable String source) {
        final CompactStatModMap map = owner.ssoptimizer$getMapSlot(slot, false);
        return map == null ? null : map.get(source);
    }

    public static boolean modify(final CompactStatMapOwner owner,
                                 final int slot,
                                 final @Nullable String source,
                                 final float value,
                                 final @Nullable String desc) {
        final float neutral = slot == CompactStatMapOwner.SLOT_MULT ? 1.0F : 0.0F;
        CompactStatModMap map = owner.ssoptimizer$getMapSlot(slot, false);
        final MutableStat.StatMod existing = map == null ? null : map.get(source);
        if (existing == null && value == neutral) {
            return false;
        }
        if (existing != null && existing.value == value) {
            existing.desc = desc;
            return false;
        }
        final MutableStat.StatMod created = new MutableStat.StatMod(source, SLOT_TYPES[slot], value, desc);
        if (map == null) {
            map = requireMapSlot(owner, slot);
        }
        map.put(source, created);
        return true;
    }

    public static void modifyAlways(final CompactStatMapOwner owner,
                                    final int slot,
                                    final @Nullable String source,
                                    final float value,
                                    final @Nullable String desc) {
        final MutableStat.StatMod created = new MutableStat.StatMod(source, SLOT_TYPES[slot], value, desc);
        requireMapSlot(owner, slot).put(source, created);
    }

    public static boolean unmodifyAll(final CompactStatMapOwner owner) {
        if (!owner.ssoptimizer$needsRecompute() && isUnmodified(owner)) {
            return false;
        }
        owner.ssoptimizer$clearMapSlots();
        return true;
    }

    public static void clearExistingSlots(final CompactStatMapOwner owner) {
        for (int slot = 0; slot < 3; slot++) {
            final CompactStatModMap map = owner.ssoptimizer$getMapSlot(slot, false);
            if (map != null) {
                map.clear();
            }
        }
    }

    public static boolean unmodifyBySource(final CompactStatMapOwner owner, final @Nullable String source) {
        boolean changed = unmodifySlot(owner, CompactStatMapOwner.SLOT_FLAT, source);
        changed |= unmodifySlot(owner, CompactStatMapOwner.SLOT_PERCENT, source);
        changed |= unmodifySlot(owner, CompactStatMapOwner.SLOT_MULT, source);
        return changed;
    }

    public static boolean unmodifySlot(final CompactStatMapOwner owner, final int slot, final @Nullable String source) {
        final CompactStatModMap map = owner.ssoptimizer$getMapSlot(slot, false);
        if (map == null || map.isEmpty()) {
            return false;
        }
        final MutableStat.StatMod removed = map.remove(source);
        final float neutral = slot == CompactStatMapOwner.SLOT_MULT ? 1.0F : 0.0F;
        return removed != null && removed.value != neutral;
    }

    public static void recompute(final CompactStatMapOwner owner) {
        recompute(owner,
                owner.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_PERCENT, false),
                owner.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_FLAT, false),
                owner.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_MULT, false));
    }

    /**
     * 由 ASM 织入的 {@code recompute()} 直接读取三个映射字段后调用的融合入口，
     * 省去三次 {@code ssoptimizer$getMapSlot} 槽位分派；聚合与浮点运算顺序与旧实现完全一致。
     */
    public static void recompute(final CompactStatMapOwner owner,
                                 final @Nullable CompactStatModMap pctMap,
                                 final @Nullable CompactStatModMap flatMap,
                                 final @Nullable CompactStatModMap multMap) {
        final float pct = pctMap == null ? 0.0F : pctMap.sumValues();
        final float flat = flatMap == null ? 0.0F : flatMap.sumValues();
        final float mult = multMap == null ? 1.0F : multMap.multiplyValues();
        owner.ssoptimizer$applyRecomputed(flat, pct, mult);
    }

    public static float computeMultMod(final CompactStatMapOwner owner) {
        final CompactStatModMap multMap = owner.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_MULT, false);
        return multMap == null ? 1.0F : multMap.multiplyValues();
    }

    public static boolean statBonusEquals(final CompactStatMapOwner a, final CompactStatMapOwner b,
                                          final float flatA, final float flatB,
                                          final boolean dirtyA, final boolean dirtyB,
                                          final float pctA, final float pctB,
                                          final float multA, final float multB) {
        if (dirtyA != dirtyB
                || Float.floatToIntBits(flatA) != Float.floatToIntBits(flatB)
                || Float.floatToIntBits(pctA) != Float.floatToIntBits(pctB)
                || Float.floatToIntBits(multA) != Float.floatToIntBits(multB)) {
            return false;
        }
        return CompactStatModMap.statModsEqual(
                a.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_FLAT, false),
                b.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_FLAT, false))
                && CompactStatModMap.statModsEqual(
                        a.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_MULT, false),
                        b.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_MULT, false))
                && CompactStatModMap.statModsEqual(
                        a.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_PERCENT, false),
                        b.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_PERCENT, false));
    }

    public static void notifyExternalMutation(final Object owner) {
        if (owner instanceof StatMutationBridge bridge) {
            bridge.ssoptimizer$markMutatedFromExternal();
        }
    }

    public static boolean tempModsHasMod(final @Nullable LinkedHashMap<String, ?> tempMods, final @Nullable String source) {
        return tempMods != null && tempMods.containsKey(source);
    }

}
