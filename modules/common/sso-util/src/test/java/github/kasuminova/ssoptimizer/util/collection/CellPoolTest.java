package github.kasuminova.ssoptimizer.util.collection;

import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CellPoolTest {

    @Test
    void acquiresTouchesExpiresAndReportsExhaustion() {
        final AtomicLong now = new AtomicLong(100L);
        final CellPool pool = new CellPool(2, now::get, 50L);

        final Object ownerA = new Object();
        final Object ownerB = new Object();
        final Object ownerC = new Object();

        final int cellA = pool.acquire(ownerA);
        final int cellB = pool.acquire(ownerB);
        assertEquals(2, Set.of(cellA, cellB).size());
        assertFalse(pool.pollExhaustionEvent());

        assertEquals(-1, pool.acquire(ownerC));
        assertTrue(pool.pollExhaustionEvent());
        assertFalse(pool.pollExhaustionEvent());

        now.set(140L);
        assertTrue(pool.touch(cellA, ownerA));
        assertFalse(pool.touch(cellA, ownerB));
        assertFalse(pool.touch(-1, ownerA));
        assertFalse(pool.touch(99, ownerA));

        now.set(160L);
        final int cellC = pool.acquire(ownerC);
        assertEquals(cellB, cellC);
        assertTrue(pool.touch(cellA, ownerA));
        assertTrue(pool.touch(cellC, ownerC));
        assertFalse(pool.touch(cellB, ownerB));
    }

    @Test
    void touchedCellSurvivesSweepAcrossMultipleIntervals() {
        final AtomicLong clock = new AtomicLong(0L);
        final CellPool pool = new CellPool(4, clock::get);
        final Object owner = new Object();
        final int cell = pool.acquire(owner);
        clock.addAndGet(CellPool.STALE_NANOS - 1);
        assertTrue(pool.touch(cell, owner));
        clock.addAndGet(CellPool.STALE_NANOS - 1);
        assertTrue(pool.touch(cell, owner));
        final int other = pool.acquire(new Object());
        assertTrue(other >= 0);
        assertNotEquals(cell, other);
    }

    @Test
    void staleOrCollectedOwnerCellIsReclaimed() {
        final AtomicLong clock = new AtomicLong(0L);
        final CellPool pool = new CellPool(1, clock::get);
        final int cell = pool.acquire(new Object());
        assertEquals(0, cell);
        System.gc();
        clock.addAndGet(CellPool.STALE_NANOS + 1);
        assertEquals(0, pool.acquire(new Object()));
    }

}
