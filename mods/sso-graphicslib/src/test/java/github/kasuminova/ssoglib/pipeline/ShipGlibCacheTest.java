package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class ShipGlibCacheTest {

    @Test
    void sequentialCursorMatchesAcrossStableRemovedAndInsertedShips() {
        ShipGlibCache<String> cache = new ShipGlibCache<>();
        cache.syncEpoch(1);

        Object s0 = new Object();
        Object s1 = new Object();
        Object s2 = new Object();
        Object s3 = new Object();
        Object s4 = new Object();
        Object sNew = new Object();

        cache.beginFrame();
        ShipGlibCache.ShipCacheEntry<String> e0 = cache.getOrCreateByKey(s0);
        ShipGlibCache.ShipCacheEntry<String> e1 = cache.getOrCreateByKey(s1);
        ShipGlibCache.ShipCacheEntry<String> e2 = cache.getOrCreateByKey(s2);
        ShipGlibCache.ShipCacheEntry<String> e3 = cache.getOrCreateByKey(s3);
        ShipGlibCache.ShipCacheEntry<String> e4 = cache.getOrCreateByKey(s4);
        cache.endFrame();

        cache.beginFrame();
        assertSame(e0, cache.getOrCreateByKey(s0));
        assertSame(e2, cache.getOrCreateByKey(s2));
        ShipGlibCache.ShipCacheEntry<String> eNew = cache.getOrCreateByKey(sNew);
        assertSame(e3, cache.getOrCreateByKey(s3));
        assertSame(e4, cache.getOrCreateByKey(s4));
        cache.endFrame();

        cache.beginFrame();
        assertSame(e0, cache.getOrCreateByKey(s0));
        assertSame(e2, cache.getOrCreateByKey(s2));
        assertSame(eNew, cache.getOrCreateByKey(sNew));
        assertSame(e3, cache.getOrCreateByKey(s3));
        assertSame(e4, cache.getOrCreateByKey(s4));
        cache.endFrame();

        cache.syncEpoch(2);
        cache.beginFrame();
        assertNotSame(e0, cache.getOrCreateByKey(s0));
        cache.endFrame();
    }

    @Test
    void overflowRetainsLiveFrameShipsWhilePruningDeadEntries() {
        ShipGlibCache<String> cache = new ShipGlibCache<>();
        cache.syncEpoch(1);

        Object liveA = new Object();
        Object liveB = new Object();

        cache.beginFrame();
        ShipGlibCache.ShipCacheEntry<String> entryA = cache.getOrCreateByKey(liveA);
        ShipGlibCache.ShipCacheEntry<String> entryB = cache.getOrCreateByKey(liveB);
        for (int i = 0; i < 2050; i++) {
            cache.getOrCreateByKey(new Object());
        }
        cache.endFrame();

        cache.beginFrame();
        assertSame(entryA, cache.getOrCreateByKey(liveA));
        assertSame(entryB, cache.getOrCreateByKey(liveB));
        cache.endFrame();

        assertEquals(2, cache.mapSize());
        cache.beginFrame();
        assertSame(entryA, cache.getOrCreateByKey(liveA));
        assertSame(entryB, cache.getOrCreateByKey(liveB));
        cache.endFrame();
    }

    @Test
    void getExistingIsReadOnlyAndRespectsEpochAndPruning() {
        ShipGlibCache<String> cache = new ShipGlibCache<>();
        cache.syncEpoch(1);

        Object known = new Object();
        Object unseen = new Object();
        Object stale = new Object();

        assertNull(cache.getExistingByKey(null));
        assertNull(cache.getExistingByKey(known));
        assertEquals(0, cache.mapSize());

        cache.beginFrame();
        ShipGlibCache.ShipCacheEntry<String> knownEntry = cache.getOrCreateByKey(known);
        ShipGlibCache.ShipCacheEntry<String> staleEntry = cache.getOrCreateByKey(stale);
        cache.endFrame();

        assertSame(knownEntry, cache.getExistingByKey(known));
        assertSame(staleEntry, cache.getExistingByKey(stale));
        assertNull(cache.getExistingByKey(unseen));
        assertEquals(2, cache.mapSize());

        cache.beginFrame();
        assertSame(knownEntry, cache.getOrCreateByKey(known));
        for (int i = 0; i < 2050; i++) {
            cache.getOrCreateByKey(new Object());
        }
        cache.endFrame();

        // 溢出裁剪仅保留下一帧活跃舰船，stale 不在下一帧活跃集合中会被清理。
        cache.beginFrame();
        assertSame(knownEntry, cache.getOrCreateByKey(known));
        cache.endFrame();

        assertSame(knownEntry, cache.getExistingByKey(known));
        assertNull(cache.getExistingByKey(stale));

        cache.syncEpoch(2);
        assertNull(cache.getExistingByKey(known));
    }

}
