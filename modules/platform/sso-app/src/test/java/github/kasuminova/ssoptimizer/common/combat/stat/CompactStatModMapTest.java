package github.kasuminova.ssoptimizer.common.combat.stat;

import com.fs.starfarer.api.combat.MutableStat;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompactStatModMapTest {

    private static MutableStat.StatMod mod(final String source, final float value) {
        return new MutableStat.StatMod(source, MutableStat.StatModType.FLAT, value, null);
    }

    @Test
    void transitionsAcrossAllStorageTiersPreservingInsertionOrder() {
        final CompactStatModMap map = new CompactStatModMap();
        assertTrue(map.isEmpty());
        assertEquals(0.0F, map.sumValues());
        assertEquals(1.0F, map.multiplyValues());

        assertNull(map.put("k0", mod("k0", 2.0F)));
        assertEquals(1, map.size());
        assertEquals(2.0F, map.get("k0").value);
        assertEquals(2.0F, map.sumValues());
        assertEquals(2.0F, map.multiplyValues());

        final MutableStat.StatMod replaced = map.put("k0", mod("k0", 3.0F));
        assertNotNull(replaced);
        assertEquals(2.0F, replaced.value);
        assertEquals(1, map.size());
        assertEquals(3.0F, map.get("k0").value);

        for (int i = 1; i <= 7; i++) {
            assertNull(map.put("k" + i, mod("k" + i, i + 1.0F)));
        }
        assertEquals(8, map.size());
        assertEquals(List.of("k0", "k1", "k2", "k3", "k4", "k5", "k6", "k7"), new ArrayList<>(map.keySet()));

        map.put("k3", mod("k3", 30.0F));
        assertEquals(List.of("k0", "k1", "k2", "k3", "k4", "k5", "k6", "k7"), new ArrayList<>(map.keySet()));
        assertEquals(30.0F, map.get("k3").value);

        for (int i = 8; i <= 11; i++) {
            assertNull(map.put("k" + i, mod("k" + i, 1.5F)));
        }
        assertEquals(12, map.size());
        assertEquals(
                List.of("k0", "k1", "k2", "k3", "k4", "k5", "k6", "k7", "k8", "k9", "k10", "k11"),
                new ArrayList<>(map.keySet()));

        for (int i = 0; i < 12; i++) {
            assertNotNull(map.remove("k" + i));
        }
        assertTrue(map.isEmpty());
        assertEquals(0, map.size());

        map.put("a", mod("a", 4.0F));
        map.put("b", mod("b", 5.0F));
        assertEquals(9.0F, map.sumValues());
        assertEquals(20.0F, map.multiplyValues());
        assertEquals(4.0F, map.remove("a").value);
        assertEquals(1, map.size());
        assertEquals(5.0F, map.get("b").value);
        assertEquals(5.0F, map.sumValues());
        assertEquals(5.0F, map.remove("b").value);
        assertTrue(map.isEmpty());
    }

    @Test
    void overflowIteratorRemoveHandlesFullDrainAndTailRemoval() {
        final CompactStatModMap drainAll = new CompactStatModMap();
        for (int i = 0; i < 10; i++) {
            drainAll.put("k" + i, mod("k" + i, i + 1.0F));
        }
        final List<String> visited = new ArrayList<>();
        final Iterator<String> it = drainAll.keySet().iterator();
        while (it.hasNext()) {
            visited.add(it.next());
            it.remove();
        }
        assertEquals(10, visited.size());
        assertTrue(drainAll.isEmpty());

        final CompactStatModMap keepFirst = new CompactStatModMap();
        for (int i = 0; i < 10; i++) {
            keepFirst.put("k" + i, mod("k" + i, i + 1.0F));
        }
        final List<String> visited2 = new ArrayList<>();
        final Iterator<String> it2 = keepFirst.keySet().iterator();
        while (it2.hasNext()) {
            final String k = it2.next();
            visited2.add(k);
            if (!"k0".equals(k)) {
                it2.remove();
            }
        }
        assertEquals(10, visited2.size());
        assertEquals(1, keepFirst.size());
        final MutableStat.StatMod kept = keepFirst.get("k0");
        assertNotNull(kept);
        assertEquals(1.0F, kept.value);
    }

    @Test
    void supportsNullKeysNullValuesAndIteratorRemove() {
        final CompactStatModMap map = new CompactStatModMap();
        map.put(null, null);
        assertEquals(1, map.size());
        assertTrue(map.containsKey(null));
        assertTrue(map.containsValue(null));
        assertNull(map.get(null));
        assertEquals(0.0F, map.sumValues());
        assertEquals(1.0F, map.multiplyValues());

        map.put("a", mod("a", 10.0F));
        map.put("b", null);
        assertEquals(3, map.size());
        assertTrue(map.containsKey(null));
        assertTrue(map.containsKey("b"));
        assertEquals(10.0F, map.sumValues());

        final Iterator<String> it = map.keySet().iterator();
        while (it.hasNext()) {
            final String k = it.next();
            if ("a".equals(k)) {
                it.remove();
            }
        }
        assertEquals(2, map.size());
        assertFalse(map.containsKey("a"));
        assertTrue(map.containsKey(null));
        assertTrue(map.containsKey("b"));
    }

    @Test
    void statModsEqualMatchesSourceAndValueBits() {
        final CompactStatModMap a = new CompactStatModMap();
        final CompactStatModMap b = new CompactStatModMap();
        assertTrue(CompactStatModMap.statModsEqual(null, null));
        assertTrue(CompactStatModMap.statModsEqual(null, a));
        assertTrue(CompactStatModMap.statModsEqual(a, b));

        a.put("s1", new MutableStat.StatMod("s1", MutableStat.StatModType.FLAT, 5.0F, "descA"));
        b.put("s1", new MutableStat.StatMod("s1", MutableStat.StatModType.FLAT, 5.0F, "descB"));
        assertTrue(CompactStatModMap.statModsEqual(a, b));

        b.put("s1", new MutableStat.StatMod("s1", MutableStat.StatModType.FLAT, 6.0F, "descB"));
        assertFalse(CompactStatModMap.statModsEqual(a, b));
    }

    @Test
    void syncMapHandlesConcurrentWritesReadsAndSnapshotsWithoutDeadlock() throws Exception {
        final SyncCompactStatModMap mapA = new SyncCompactStatModMap();
        final SyncCompactStatModMap mapB = new SyncCompactStatModMap();
        final AtomicBoolean running = new AtomicBoolean(true);
        final ExecutorService pool = Executors.newFixedThreadPool(4);
        final CountDownLatch started = new CountDownLatch(4);

        final Future<?> writerA = pool.submit(() -> {
            started.countDown();
            int i = 0;
            while (running.get()) {
                final String key = "mod_" + (i++ & 15);
                mapA.put(key, mod(key, (i & 7) + 1.0F));
                if ((i & 7) == 0) {
                    mapA.remove("mod_" + ((i + 5) & 15));
                }
            }
        });
        final Future<?> writerB = pool.submit(() -> {
            started.countDown();
            int i = 0;
            while (running.get()) {
                final String key = "mod_" + (i++ & 7);
                mapB.put(key, mod(key, 2.0F));
                mapA.putAll(mapB);
                mapB.putAll(mapA);
            }
        });
        final Future<?> reader = pool.submit(() -> {
            started.countDown();
            while (running.get()) {
                mapA.sumValues();
                mapA.multiplyValues();
                final Collection<MutableStat.StatMod> vals = mapA.values();
                for (final MutableStat.StatMod m : vals) {
                    if (m != null) {
                        assertNotNull(m.source);
                    }
                }
                final Set<Map.Entry<String, MutableStat.StatMod>> entries = mapA.entrySet();
                assertNotNull(entries);
            }
        });
        final Future<?> equality = pool.submit(() -> {
            started.countDown();
            while (running.get()) {
                CompactStatModMap.statModsEqual(mapA, mapB);
            }
        });

        assertTrue(started.await(5, TimeUnit.SECONDS));
        Thread.sleep(150);
        running.set(false);
        writerA.get(5, TimeUnit.SECONDS);
        writerB.get(5, TimeUnit.SECONDS);
        reader.get(5, TimeUnit.SECONDS);
        equality.get(5, TimeUnit.SECONDS);
        pool.shutdownNow();
    }

    @Test
    void hashMapViewDoesNotAllocateOnReadAndPropagatesCollectionViewMutations() {
        final DummyOwner owner = new DummyOwner(false);
        final HashMap<String, MutableStat.StatMod> view = new CompactStatModHashMapView(owner, CompactStatMapOwner.SLOT_FLAT);

        assertTrue(view.isEmpty());
        assertEquals(0, view.size());
        assertNull(view.get("missing"));
        assertFalse(view.containsKey("missing"));
        assertTrue(view.keySet().isEmpty());
        assertTrue(view.values().isEmpty());
        assertTrue(view.entrySet().isEmpty());
        view.clear();
        assertNull(owner.slots[0]);
        assertEquals(0, owner.dirtyCount);

        view.put("a", mod("a", 12.0F));
        view.put("b", mod("b", 8.0F));
        assertNotNull(owner.slots[0]);
        assertEquals(2, owner.dirtyCount);
        assertEquals(2, view.size());
        assertEquals(12.0F, view.get("a").value);
        assertEquals(new LinkedHashMap<>(Map.of("a", view.get("a"), "b", view.get("b"))), view);

        assertTrue(view.keySet().remove("a"));
        assertEquals(3, owner.dirtyCount);
        assertEquals(1, view.size());

        final Map.Entry<String, MutableStat.StatMod> only = view.entrySet().iterator().next();
        only.setValue(mod("b", 20.0F));
        assertEquals(4, owner.dirtyCount);
        final CompactStatModMap slot0 = owner.slots[0];
        assertNotNull(slot0);
        final MutableStat.StatMod updatedB = slot0.get("b");
        assertNotNull(updatedB);
        assertEquals(20.0F, updatedB.value);

        view.values().clear();
        assertTrue(view.isEmpty());
        assertEquals(5, owner.dirtyCount);

        final DummyOwner syncOwner = new DummyOwner(true);
        final HashMap<String, MutableStat.StatMod> syncView = new CompactStatModHashMapView(syncOwner, CompactStatMapOwner.SLOT_FLAT);
        syncView.put("x", mod("x", 3.0F));
        syncView.put("y", mod("y", 4.0F));
        final Iterator<String> keyIt = syncView.keySet().iterator();
        assertEquals("x", keyIt.next());
        keyIt.remove();
        final CompactStatModMap syncSlot0 = syncOwner.slots[0];
        assertNotNull(syncSlot0);
        assertEquals(1, syncSlot0.size());
        assertNull(syncSlot0.get("x"));
        assertEquals(3, syncOwner.dirtyCount);
    }

    @Test
    void hashMapViewCompoundOperationsPropagateAndMarkDirty() {
        for (final boolean sync : new boolean[] {false, true}) {
            final DummyOwner owner = new DummyOwner(sync);
            final HashMap<String, MutableStat.StatMod> view = new CompactStatModHashMapView(owner, CompactStatMapOwner.SLOT_FLAT);

            final MutableStat.StatMod fallback = mod("def", 99.0F);
            assertEquals(fallback, view.getOrDefault("missing", fallback));
            assertNull(owner.slots[0]);

            assertNull(view.putIfAbsent("a", mod("a", 5.0F)));
            assertEquals(1, owner.dirtyCount);
            assertEquals(5.0F, view.putIfAbsent("a", mod("a", 6.0F)).value);
            assertEquals(1, owner.dirtyCount);

            assertFalse(view.replace("a", mod("a", 999.0F), mod("a", 7.0F)));
            assertEquals(1, owner.dirtyCount);
            final MutableStat.StatMod curA = view.get("a");
            assertTrue(view.replace("a", curA, mod("a", 7.0F)));
            assertEquals(2, owner.dirtyCount);
            assertEquals(7.0F, view.get("a").value);

            assertNull(view.replace("missing", mod("missing", 1.0F)));
            assertEquals(2, owner.dirtyCount);
            assertEquals(7.0F, view.replace("a", mod("a", 8.0F)).value);
            assertEquals(3, owner.dirtyCount);

            assertEquals(10.0F, view.computeIfAbsent("b", k -> mod(k, 10.0F)).value);
            assertEquals(4, owner.dirtyCount);
            assertEquals(10.0F, view.computeIfAbsent("b", k -> mod(k, 20.0F)).value);
            assertEquals(4, owner.dirtyCount);

            assertEquals(15.0F, view.computeIfPresent("b", (k, v) -> mod(k, v.value + 5.0F)).value);
            assertEquals(5, owner.dirtyCount);
            assertNull(view.computeIfPresent("b", (k, v) -> null));
            assertEquals(6, owner.dirtyCount);
            assertFalse(view.containsKey("b"));

            assertEquals(3.0F, view.merge("c", mod("c", 3.0F), (o, n) -> mod("c", o.value + n.value)).value);
            assertEquals(7, owner.dirtyCount);
            assertEquals(7.0F, view.merge("c", mod("c", 4.0F), (o, n) -> mod("c", o.value + n.value)).value);
            assertEquals(8, owner.dirtyCount);

            view.replaceAll((k, v) -> mod(k, v.value * 2.0F));
            assertEquals(9, owner.dirtyCount);
            assertEquals(16.0F, view.get("a").value);
            final MutableStat.StatMod modC = view.get("c");
            assertNotNull(modC);
            assertEquals(14.0F, modC.value);

            assertTrue(view.remove("c", modC));
            assertEquals(10, owner.dirtyCount);
            assertFalse(view.containsKey("c"));
        }
    }

    @Test
    void compactStatOpsPreservesModifyUnmodifyApplyAndRecomputeSemantics() {
        final DummyOwner owner = new DummyOwner(false);
        assertTrue(CompactStatOps.isUnmodified(owner));
        assertFalse(CompactStatOps.modify(owner, CompactStatMapOwner.SLOT_FLAT, "s0", 0.0F, "zero"));
        assertFalse(CompactStatOps.modify(owner, CompactStatMapOwner.SLOT_MULT, "m0", 1.0F, "one"));
        assertNull(owner.slots[0]);
        assertNull(owner.slots[2]);

        assertTrue(CompactStatOps.modify(owner, CompactStatMapOwner.SLOT_FLAT, "s1", 10.0F, "d1"));
        assertFalse(CompactStatOps.modify(owner, CompactStatMapOwner.SLOT_FLAT, "s1", 10.0F, "d2"));
        final MutableStat.StatMod s1 = CompactStatOps.getStatMod(owner, CompactStatMapOwner.SLOT_FLAT, "s1");
        assertNotNull(s1);
        assertEquals("d2", s1.desc);

        assertTrue(CompactStatOps.modify(owner, CompactStatMapOwner.SLOT_PERCENT, "p1", 25.0F, null));
        assertTrue(CompactStatOps.modify(owner, CompactStatMapOwner.SLOT_MULT, "m1", 2.0F, null));
        CompactStatOps.modifyAlways(owner, CompactStatMapOwner.SLOT_FLAT, "zeroAlways", 0.0F, "keep");

        CompactStatOps.recompute(owner);
        assertEquals(10.0F, owner.lastFlat);
        assertEquals(25.0F, owner.lastPercent);
        assertEquals(2.0F, owner.lastMult);
        assertEquals(2.0F, CompactStatOps.computeMultMod(owner));

        assertFalse(CompactStatOps.unmodifySlot(owner, CompactStatMapOwner.SLOT_FLAT, "zeroAlways"));
        assertTrue(CompactStatOps.unmodifyBySource(owner, "m1"));
        assertEquals(1.0F, CompactStatOps.computeMultMod(owner));

        final DummyOwner copy = new DummyOwner(true);
        CompactStatOps.applyMods(copy, owner);
        assertNotNull(copy.slots[0]);
        assertNotNull(copy.slots[1]);
        assertNull(copy.slots[2]);
        assertTrue(CompactStatOps.statBonusEquals(owner, copy, 0.0F, 0.0F, false, false, 0.0F, 0.0F, 1.0F, 1.0F));
    }

    private static final class DummyOwner implements CompactStatMapOwner {

        final @Nullable CompactStatModMap[] slots = new CompactStatModMap[3];

        private final boolean sync;

        int   dirtyCount;
        float lastFlat;
        float lastPercent;
        float lastMult;

        DummyOwner(final boolean sync) {
            this.sync = sync;
        }

        @Override
        public @Nullable CompactStatModMap ssoptimizer$getMapSlot(final int slot, final boolean create) {
            if (slots[slot] == null && create) {
                slots[slot] = sync ? new SyncCompactStatModMap() : new CompactStatModMap();
            }
            return slots[slot];
        }

        @Override
        public void ssoptimizer$markDirtyFromMapView() {
            dirtyCount++;
        }

        @Override
        public boolean ssoptimizer$needsRecompute() {
            return dirtyCount > 0;
        }

        @Override
        public void ssoptimizer$clearMapSlots() {
            for (int i = 0; i < slots.length; i++) {
                if (sync) {
                    final CompactStatModMap current = slots[i];
                    if (current != null) {
                        current.clear();
                    }
                } else {
                    slots[i] = null;
                }
            }
        }

        @Override
        public void ssoptimizer$applyRecomputed(final float flat, final float percent, final float mult) {
            this.lastFlat = flat;
            this.lastPercent = percent;
            this.lastMult = mult;
        }

    }

}
