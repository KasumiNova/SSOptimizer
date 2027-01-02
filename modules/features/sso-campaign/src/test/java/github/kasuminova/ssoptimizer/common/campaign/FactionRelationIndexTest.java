package github.kasuminova.ssoptimizer.common.campaign;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class FactionRelationIndexTest {

    private record RelationStub(String first, String second, float value) {
    }

    @Test
    void supportsBasicSymmetricAsymmetricAndNullQueries() {
        final FactionRelationIndex<RelationStub> index = new FactionRelationIndex<>();
        assertNull(index.get(null, "hegemony"));
        assertNull(index.get("hegemony", null));
        assertNull(index.get(null, null));
        assertNull(index.get("hegemony", "persean"));

        final RelationStub sym = new RelationStub("hegemony", "persean", -0.5F);
        index.put("hegemony", "persean", sym, true);
        assertSame(sym, index.get("hegemony", "persean"));
        assertSame(sym, index.get("persean", "hegemony"));

        final RelationStub asymForward = new RelationStub("tritachyon", "luddic_church", -0.25F);
        final RelationStub asymBackward = new RelationStub("luddic_church", "tritachyon", 0.1F);
        index.put("tritachyon", "luddic_church", asymForward, false);
        assertSame(asymForward, index.get("tritachyon", "luddic_church"));
        assertNull(index.get("luddic_church", "tritachyon"));

        index.put("luddic_church", "tritachyon", asymBackward, false);
        assertSame(asymForward, index.get("tritachyon", "luddic_church"));
        assertSame(asymBackward, index.get("luddic_church", "tritachyon"));

        index.put(null, "hegemony", sym, true);
        index.put("hegemony", null, sym, true);
        index.put("hegemony", "persean", null, true);
        assertSame(sym, index.get("hegemony", "persean"));
    }

    @Test
    void preservesSelfRelationIncludingHostileValues() {
        final FactionRelationIndex<RelationStub> index = new FactionRelationIndex<>();
        final RelationStub selfHostile = new RelationStub("pirates", "pirates", -1.0F);
        final RelationStub selfFriendly = new RelationStub("hegemony", "hegemony", 1.0F);

        index.put("pirates", "pirates", selfHostile, true);
        index.put("hegemony", "hegemony", selfFriendly, false);

        final RelationStub fetchedSelfHostile = index.get("pirates", "pirates");
        assertNotNull(fetchedSelfHostile);
        assertSame(selfHostile, fetchedSelfHostile);
        assertEquals(-1.0F, fetchedSelfHostile.value());
        assertSame(selfFriendly, index.get("hegemony", "hegemony"));
        assertNull(index.get("pirates", "hegemony"));
    }

    @Test
    void handlesDistinctStringInstancesAndHashCollisions() {
        final FactionRelationIndex<RelationStub> index = new FactionRelationIndex<>();
        final String aa = "Aa";
        final String bb = "BB";
        assertEquals(aa.hashCode(), bb.hashCode());

        final RelationStub rel = new RelationStub(aa, bb, -0.75F);
        index.put(aa, bb, rel, true);

        final String aaCopy = new String(new char[] {'A', 'a'});
        final String bbCopy = new String(new char[] {'B', 'B'});
        assertSame(rel, index.get(aaCopy, bbCopy));
        assertSame(rel, index.get(bbCopy, aaCopy));
    }

    @Test
    void growsAcrossFiveHundredFactionsWithoutDataLoss() {
        final int factionCount = 500;
        final FactionRelationIndex<RelationStub> index = new FactionRelationIndex<>();
        final String[] ids = new String[factionCount];
        for (int i = 0; i < factionCount; i++) {
            ids[i] = "faction_" + i;
        }

        for (int i = 0; i < factionCount; i++) {
            final RelationStub selfRel = new RelationStub(ids[i], ids[i], (i % 2 == 0) ? 1.0F : -0.5F);
            index.put(ids[i], ids[i], selfRel, false);
            final int partner = (i + 37) % factionCount;
            final RelationStub pairRel = new RelationStub(ids[i], ids[partner], (i - partner) * 0.001F);
            index.put(ids[i], ids[partner], pairRel, true);
        }

        for (int i = 0; i < factionCount; i++) {
            final RelationStub selfRel = index.get(new String(ids[i]), new String(ids[i]));
            assertNotNull(selfRel);
            assertEquals(ids[i], selfRel.first());
            assertEquals((i % 2 == 0) ? 1.0F : -0.5F, selfRel.value());

            final int partner = (i + 37) % factionCount;
            final RelationStub pairRel = index.get(ids[i], ids[partner]);
            final RelationStub reverseRel = index.get(ids[partner], ids[i]);
            assertSame(pairRel, reverseRel);
        }
    }

    @Test
    void supportsConcurrentLockFreeReadsDuringGrowthWrites() throws Exception {
        final int factionCount = 128;
        final FactionRelationIndex<RelationStub> index = new FactionRelationIndex<>();
        final String[] ids = new String[factionCount];
        for (int i = 0; i < factionCount; i++) {
            ids[i] = "mod_faction_" + i;
        }

        final AtomicBoolean writerDone = new AtomicBoolean(false);
        final CountDownLatch startGate = new CountDownLatch(1);
        final ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            final List<Future<?>> futures = new ArrayList<>();
            futures.add(pool.submit(() -> {
                awaitLatch(startGate);
                for (int i = 0; i < factionCount; i++) {
                    for (int j = i; j < factionCount; j += 3) {
                        final RelationStub rel = new RelationStub(ids[i], ids[j], (i * 31 + j) * 0.0001F);
                        index.put(ids[i], ids[j], rel, true);
                    }
                }
                writerDone.set(true);
            }));

            for (int r = 0; r < 4; r++) {
                final int readerSeed = r;
                futures.add(pool.submit(() -> {
                    awaitLatch(startGate);
                    int step = readerSeed;
                    while (!writerDone.get()) {
                        final int i = step % factionCount;
                        final int j = (step * 7 + readerSeed) % factionCount;
                        final RelationStub value = index.get(ids[i], ids[j]);
                        if (value != null) {
                            final boolean directMatch = value.first().equals(ids[i]) && value.second().equals(ids[j]);
                            final boolean reverseMatch = value.first().equals(ids[j]) && value.second().equals(ids[i]);
                            if (!directMatch && !reverseMatch) {
                                throw new AssertionError("Mismatched relation for " + ids[i] + " / " + ids[j]);
                            }
                        }
                        step++;
                    }
                }));
            }

            startGate.countDown();
            for (final Future<?> future : futures) {
                future.get(15, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        for (int i = 0; i < factionCount; i++) {
            for (int j = i; j < factionCount; j += 3) {
                final RelationStub forward = index.get(ids[i], ids[j]);
                final RelationStub backward = index.get(ids[j], ids[i]);
                assertNotNull(forward);
                assertSame(forward, backward);
                assertEquals(ids[i], forward.first());
                assertEquals(ids[j], forward.second());
            }
        }
    }

    private static void awaitLatch(final CountDownLatch latch) {
        try {
            latch.await();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

}
