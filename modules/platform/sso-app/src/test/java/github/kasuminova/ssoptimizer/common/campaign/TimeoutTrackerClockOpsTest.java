package github.kasuminova.ssoptimizer.common.campaign;

import com.fs.starfarer.api.util.TimeoutTrackerMap;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TimeoutTrackerClockOpsTest {

    @Test
    void smallStepAdvanceExpiresLazilyAndCleansOnQuery() {
        final Map<String, TimeoutTrackerMap.ItemData<String, String>> map = new LinkedHashMap<>();
        double clock = 0.0;

        TimeoutTrackerClockOps.add(map, clock, "short", "v1", 0.10F);
        TimeoutTrackerClockOps.add(map, clock, "long", "v2", 0.40F);

        for (int i = 0; i < 12; i++) {
            clock = TimeoutTrackerClockOps.advance(map, clock, 0.01F);
        }

        // 未达清扫阈值前仅累加逻辑时钟，表内条目仍待惰性清理。
        assertTrue(clock > 0.119 && clock < TimeoutTrackerClockOps.SWEEP_INTERVAL);
        assertEquals(2, map.size());

        assertFalse(TimeoutTrackerClockOps.contains(map, clock, "short"));
        assertEquals(1, map.size());
        assertNull(TimeoutTrackerClockOps.getItem(map, clock, "short"));
        assertEquals(0.0F, TimeoutTrackerClockOps.getRemaining(map, clock, "short"));

        assertTrue(TimeoutTrackerClockOps.contains(map, clock, "long"));
        assertEquals("v2", TimeoutTrackerClockOps.getItem(map, clock, "long"));
        assertEquals(0.28F, TimeoutTrackerClockOps.getRemaining(map, clock, "long"), 1e-4F);
    }

    @Test
    void getItemAndGetRemainingPurgeLazilyExpiredEntries() {
        final Map<String, TimeoutTrackerMap.ItemData<String, String>> map = new LinkedHashMap<>();
        double clock = 0.0;

        TimeoutTrackerClockOps.set(map, clock, "k1", "a", 0.05F);
        TimeoutTrackerClockOps.set(map, clock, "k2", "b", 0.05F);

        clock = TimeoutTrackerClockOps.advance(map, clock, 0.06F);
        assertEquals(2, map.size());

        assertNull(TimeoutTrackerClockOps.getItem(map, clock, "k1"));
        assertEquals(1, map.size());
        assertEquals(0.0F, TimeoutTrackerClockOps.getRemaining(map, clock, "k2"));
        assertTrue(map.isEmpty());
    }

    @Test
    void crossingSweepIntervalPurgesExpiredAndResetsClock() {
        final Map<String, TimeoutTrackerMap.ItemData<String, String>> map = new LinkedHashMap<>();
        double clock = 0.0;

        TimeoutTrackerClockOps.set(map, clock, "expire", "old", 0.30F);
        TimeoutTrackerClockOps.set(map, clock, "survive", "keep", 0.85F);

        for (int i = 0; i < 49; i++) {
            clock = TimeoutTrackerClockOps.advance(map, clock, 0.01F);
        }
        assertTrue(clock > 0.0);
        assertEquals(2, map.size());

        clock = TimeoutTrackerClockOps.advance(map, clock, 0.02F);
        assertEquals(0.0, clock);
        assertEquals(1, map.size());
        assertFalse(TimeoutTrackerClockOps.contains(map, clock, "expire"));
        assertEquals("keep", TimeoutTrackerClockOps.getItem(map, clock, "survive"));
        assertEquals(0.34F, TimeoutTrackerClockOps.getRemaining(map, clock, "survive"), 1e-4F);
    }

    @Test
    void addAndSetRespectExpiredVsActiveItemReplacementAndLimits() {
        final Map<String, TimeoutTrackerMap.ItemData<String, String>> map = new LinkedHashMap<>();
        double clock = 0.0;

        TimeoutTrackerClockOps.add(map, clock, "k", "initial", 0.30F, 0.50F);
        clock = TimeoutTrackerClockOps.advance(map, clock, 0.10F);

        // 未过期再次 add/set 不覆盖已有 item，且正确应用 limit。
        TimeoutTrackerClockOps.add(map, clock, "k", "ignored", 0.40F, 0.50F);
        assertEquals("initial", TimeoutTrackerClockOps.getItem(map, clock, "k"));
        assertEquals(0.50F, TimeoutTrackerClockOps.getRemaining(map, clock, "k"), 1e-5F);

        // 已有剩余时间高于 limit 时，正向增量不得把剩余时间向下截断。
        TimeoutTrackerClockOps.set(map, clock, "k", "stillIgnored", 0.80F);
        assertEquals("initial", TimeoutTrackerClockOps.getItem(map, clock, "k"));
        TimeoutTrackerClockOps.add(map, clock, "k", "stillIgnored", 0.10F, 0.50F);
        assertEquals(0.80F, TimeoutTrackerClockOps.getRemaining(map, clock, "k"), 1e-5F);

        // 负向增量下限钳制在 0。
        TimeoutTrackerClockOps.add(map, clock, "k", "stillIgnored", -2.0F, 0.50F);
        assertEquals(0.0F, TimeoutTrackerClockOps.getRemaining(map, clock, "k"), 1e-5F);

        // 推进至惰性过期后再次 add/set 应视为新条目并更新 item。
        TimeoutTrackerClockOps.set(map, clock, "k2", "first", 0.10F);
        clock = TimeoutTrackerClockOps.advance(map, clock, 0.15F);
        TimeoutTrackerClockOps.add(map, clock, "k2", "replaced", 0.25F, 0.30F);
        assertEquals("replaced", TimeoutTrackerClockOps.getItem(map, clock, "k2"));
        assertEquals(0.25F, TimeoutTrackerClockOps.getRemaining(map, clock, "k2"), 1e-5F);

        TimeoutTrackerClockOps.set(map, clock, "k3", "old3", 0.05F);
        clock = TimeoutTrackerClockOps.advance(map, clock, 0.10F);
        TimeoutTrackerClockOps.set(map, clock, "k3", "new3", 0.20F);
        assertEquals("new3", TimeoutTrackerClockOps.getItem(map, clock, "k3"));
        assertEquals(0.20F, TimeoutTrackerClockOps.getRemaining(map, clock, "k3"), 1e-5F);
    }

    @Test
    void multiSweepMatchesReferenceTrackerPrecision() {
        final Map<String, TimeoutTrackerMap.ItemData<String, Integer>> map = new LinkedHashMap<>();
        final TimeoutTrackerMap<String, Integer> reference = new TimeoutTrackerMap<>();
        double clock = 0.0;

        TimeoutTrackerClockOps.add(map, clock, "a", 1, 0.30F, 0.30F);
        reference.add("a", 1, 0.30F, 0.30F);
        TimeoutTrackerClockOps.add(map, clock, "b", 2, 1.35F);
        reference.add("b", 2, 1.35F);

        for (int step = 0; step < 120; step++) {
            final float dt = 0.015F;
            clock = TimeoutTrackerClockOps.advance(map, clock, dt);
            reference.advance(dt);

            if (step == 18) {
                TimeoutTrackerClockOps.add(map, clock, "a", 10, 0.20F, 0.30F);
                reference.add("a", 10, 0.20F, 0.30F);
            }
            if (step == 40) {
                TimeoutTrackerClockOps.add(map, clock, "a", 99, 0.30F, 0.30F);
                reference.add("a", 99, 0.30F, 0.30F);
            }

            assertEquals(reference.contains("a"), TimeoutTrackerClockOps.contains(map, clock, "a"));
            assertEquals(reference.contains("b"), TimeoutTrackerClockOps.contains(map, clock, "b"));
            if (reference.contains("a")) {
                assertEquals(reference.getItem("a"), TimeoutTrackerClockOps.getItem(map, clock, "a"));
                assertEquals(reference.getRemaining("a"), TimeoutTrackerClockOps.getRemaining(map, clock, "a"), 1e-3F);
            }
            if (reference.contains("b")) {
                assertEquals(reference.getItem("b"), TimeoutTrackerClockOps.getItem(map, clock, "b"));
                assertEquals(reference.getRemaining("b"), TimeoutTrackerClockOps.getRemaining(map, clock, "b"), 1e-3F);
            }
        }
    }

    @Test
    void negativeAdvanceDoesNotResurrectExpiredEntriesAndResetsClock() {
        final Map<String, TimeoutTrackerMap.ItemData<String, String>> map = new LinkedHashMap<>();
        double clock = 0.0;

        TimeoutTrackerClockOps.set(map, clock, "dead", "x", 0.10F);
        TimeoutTrackerClockOps.set(map, clock, "alive", "y", 0.40F);

        clock = TimeoutTrackerClockOps.advance(map, clock, 0.20F);
        clock = TimeoutTrackerClockOps.advance(map, clock, -0.30F);

        assertEquals(0.0, clock);
        assertFalse(TimeoutTrackerClockOps.contains(map, clock, "dead"));
        assertTrue(TimeoutTrackerClockOps.contains(map, clock, "alive"));
        assertEquals(0.50F, TimeoutTrackerClockOps.getRemaining(map, clock, "alive"), 1e-5F);
    }

    @Test
    void clearAndEmptyAdvanceResetClockAndSupportNullKeyValue() {
        final Map<@Nullable String, TimeoutTrackerMap.ItemData<@Nullable String, @Nullable String>> map = new LinkedHashMap<>();
        double clock = 0.0;

        TimeoutTrackerClockOps.add(map, clock, null, null, 0.30F);
        clock = TimeoutTrackerClockOps.advance(map, clock, 0.10F);
        assertTrue(TimeoutTrackerClockOps.contains(map, clock, null));
        assertNull(TimeoutTrackerClockOps.getItem(map, clock, null));

        TimeoutTrackerClockOps.remove(map, null);
        assertFalse(TimeoutTrackerClockOps.contains(map, clock, null));

        clock = TimeoutTrackerClockOps.advance(map, clock, 0.05F);
        assertEquals(0.0, clock);

        TimeoutTrackerClockOps.set(map, clock, "z", "v", 1.0F);
        clock = TimeoutTrackerClockOps.advance(map, clock, 0.20F);
        clock = TimeoutTrackerClockOps.clear(map);
        assertEquals(0.0, clock);
        assertTrue(map.isEmpty());
    }

    @Test
    void flushNormalizesActiveEntriesPurgesExpiredAndResetsClock() {
        final Map<String, TimeoutTrackerMap.ItemData<String, String>> map = new LinkedHashMap<>();
        double clock = 0.0;

        TimeoutTrackerClockOps.set(map, clock, "expired", "e", 0.10F);
        TimeoutTrackerClockOps.set(map, clock, "active", "a", 0.35F);

        clock = TimeoutTrackerClockOps.advance(map, clock, 0.15F);
        assertEquals(2, map.size());
        assertTrue(clock > 0.0);

        clock = TimeoutTrackerClockOps.flush(map, clock);
        assertEquals(0.0, clock);
        assertEquals(1, map.size());
        assertFalse(map.containsKey("expired"));
        final TimeoutTrackerMap.ItemData<String, String> active = map.get("active");
        assertNotNull(active);
        assertEquals(0.20F, active.remaining, 1e-5F);
        assertEquals(0.20F, TimeoutTrackerClockOps.getRemaining(map, clock, "active"), 1e-5F);

        // clock 已为 0 时再次 flush 不应重复扣减。
        clock = TimeoutTrackerClockOps.flush(map, clock);
        assertEquals(0.0, clock);
        final TimeoutTrackerMap.ItemData<String, String> activeAfter = map.get("active");
        assertNotNull(activeAfter);
        assertEquals(0.20F, activeAfter.remaining, 1e-5F);
    }

    @Test
    void nonPositiveRemainingRemovesEntryWithoutFloatRoundingResidue() {
        final Map<String, TimeoutTrackerMap.ItemData<String, String>> map = new LinkedHashMap<>();
        double clock = 0.0;
        TimeoutTrackerClockOps.set(map, clock, "anchor", "keep", 1.0F);
        for (int i = 0; i < 7; i++) {
            clock = TimeoutTrackerClockOps.advance(map, clock, 0.01F);
        }
        assertEquals(7.0 * (double) 0.01F, clock, 1e-12);

        TimeoutTrackerClockOps.set(map, clock, "zeroSet", "v", 0.0F);
        assertFalse(TimeoutTrackerClockOps.contains(map, clock, "zeroSet"));
        assertFalse(map.containsKey("zeroSet"));
        assertEquals(0.0F, TimeoutTrackerClockOps.getRemaining(map, clock, "zeroSet"));

        TimeoutTrackerClockOps.set(map, clock, "negLimited", "v", 0.30F);
        TimeoutTrackerClockOps.add(map, clock, "negLimited", "v", -2.0F, 0.5F);
        assertFalse(TimeoutTrackerClockOps.contains(map, clock, "negLimited"));
        assertFalse(map.containsKey("negLimited"));
        assertEquals(0.0F, TimeoutTrackerClockOps.getRemaining(map, clock, "negLimited"));

        TimeoutTrackerClockOps.set(map, clock, "negUnbounded", "v", 0.20F);
        TimeoutTrackerClockOps.add(map, clock, "negUnbounded", "v", -0.25F);
        assertFalse(TimeoutTrackerClockOps.contains(map, clock, "negUnbounded"));
        assertFalse(map.containsKey("negUnbounded"));

        TimeoutTrackerClockOps.add(map, clock, "zeroAddNew", "v", 0.0F);
        assertFalse(map.containsKey("zeroAddNew"));
        TimeoutTrackerClockOps.add(map, clock, "zeroLimitNew", "v", 0.0F, 0.5F);
        assertFalse(map.containsKey("zeroLimitNew"));
    }

}
