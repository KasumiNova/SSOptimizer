package github.kasuminova.ssoptimizer.common.combat.stat;

import com.fs.starfarer.api.combat.MutableStat;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证融合重算入口与逐槽查询旧入口在空映射、单元素、数组态、溢出态及非有限数值下逐位一致，
 * 且完全跳过 {@code ssoptimizer$getMapSlot} 槽位分派。
 */
class CompactStatOpsFusedRecomputeTest {

    private static MutableStat.StatMod mod(final String source, final float value) {
        return new MutableStat.StatMod(source, MutableStat.StatModType.PERCENT, value, null);
    }

    private static final class CountingOwner implements CompactStatMapOwner {

        final @Nullable CompactStatModMap[] slots;

        int   getMapSlotCalls;
        float lastFlat;
        float lastPercent;
        float lastMult;

        CountingOwner() {
            this.slots = new @Nullable CompactStatModMap[3];
        }

        @Override
        public @Nullable CompactStatModMap ssoptimizer$getMapSlot(final int slot, final boolean create) {
            getMapSlotCalls++;
            return slots[slot];
        }

        @Override
        public void ssoptimizer$markDirtyFromMapView() {
        }

        @Override
        public boolean ssoptimizer$needsRecompute() {
            return false;
        }

        @Override
        public void ssoptimizer$clearMapSlots() {
            slots[0] = null;
            slots[1] = null;
            slots[2] = null;
        }

        @Override
        public void ssoptimizer$applyRecomputed(final float flat, final float percent, final float mult) {
            this.lastFlat = flat;
            this.lastPercent = percent;
            this.lastMult = mult;
        }

    }

    @Test
    void allNullSlotsProduceCanonicalIdentityValues() {
        final CountingOwner owner = new CountingOwner();
        CompactStatOps.recompute(owner);
        assertEquals(0.0F, owner.lastFlat);
        assertEquals(0.0F, owner.lastPercent);
        assertEquals(1.0F, owner.lastMult);
        assertEquals(3, owner.getMapSlotCalls);
    }

    @Test
    void fusedEntrySkipsAllSlotDispatchesAndMatchesLegacyValues() {
        final CountingOwner owner = new CountingOwner();
        final CompactStatModMap flat = new CompactStatModMap();
        final CompactStatModMap pct = new CompactStatModMap();
        final CompactStatModMap mult = new CompactStatModMap();
        flat.put("f0", mod("f0", 0.0F));
        pct.put("p0", mod("p0", 12.5F));
        pct.put("p1", mod("p1", -2.25F));
        mult.put("m0", mod("m0", 2.0F));
        for (int i = 1; i <= 12; i++) {
            mult.put("m" + i, mod("m" + i, i == 12 ? 0.5F : 1.0F));
        }
        owner.slots[0] = flat;
        owner.slots[1] = pct;
        owner.slots[2] = mult;

        owner.getMapSlotCalls = 0;
        CompactStatOps.recompute(owner);
        final float legacyFlat = owner.lastFlat;
        final float legacyPct = owner.lastPercent;
        final float legacyMult = owner.lastMult;
        assertEquals(3, owner.getMapSlotCalls);

        owner.getMapSlotCalls = 0;
        CompactStatOps.recompute(owner, pct, flat, mult);
        assertEquals(0, owner.getMapSlotCalls);
        assertEquals(Float.floatToIntBits(legacyFlat), Float.floatToIntBits(owner.lastFlat));
        assertEquals(Float.floatToIntBits(legacyPct), Float.floatToIntBits(owner.lastPercent));
        assertEquals(Float.floatToIntBits(legacyMult), Float.floatToIntBits(owner.lastMult));
        assertEquals(-2.25F + 12.5F, owner.lastPercent);
        assertEquals(2.0F * 0.5F, owner.lastMult);
    }

    @Test
    void nonFiniteAndSignedZeroValuesAreBitIdenticalToLegacy() {
        final CountingOwner owner = new CountingOwner();
        final CompactStatModMap flat = new CompactStatModMap();
        flat.put("pos0", mod("pos0", 0.0F));
        flat.put("nan", mod("nan", Float.NaN));
        final CompactStatModMap mult = new CompactStatModMap();
        mult.put("inf", mod("inf", Float.POSITIVE_INFINITY));
        mult.put("negzero", mod("negzero", -0.0F));
        owner.slots[0] = flat;
        owner.slots[2] = mult;

        CompactStatOps.recompute(owner);
        final float legFlat = owner.lastFlat;
        final float legPct = owner.lastPercent;
        final float legMult = owner.lastMult;

        CompactStatOps.recompute(owner, null, flat, mult);
        assertEquals(Float.floatToIntBits(legFlat), Float.floatToIntBits(owner.lastFlat));
        assertEquals(Float.floatToIntBits(legPct), Float.floatToIntBits(owner.lastPercent));
        assertEquals(Float.floatToIntBits(legMult), Float.floatToIntBits(owner.lastMult));
        assertTrue(Float.isNaN(owner.lastFlat));
        assertTrue(Float.isNaN(owner.lastMult));
    }

}
