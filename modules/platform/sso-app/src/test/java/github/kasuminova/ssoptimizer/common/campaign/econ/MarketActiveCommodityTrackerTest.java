package github.kasuminova.ssoptimizer.common.campaign.econ;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MarketActiveCommodityTrackerTest {

    private static final class FakeCommodity {

        final String id;
        int          tempModTicksRemaining;
        int          advanceCalls;

        FakeCommodity(final String id, final int tempModTicksRemaining) {
            this.id = id;
            this.tempModTicksRemaining = tempModTicksRemaining;
        }

    }

    @Test
    void initializesOnlyActiveItemsPrunesWhenExpiredAndReActivatesOnMutation() {
        final MarketActiveCommodityTracker<FakeCommodity> tracker = new MarketActiveCommodityTracker<>();
        final FakeCommodity food = new FakeCommodity("food", 2);
        final FakeCommodity ore = new FakeCommodity("ore", 0);
        final FakeCommodity fuel = new FakeCommodity("fuel", 0);
        final List<FakeCommodity> all = List.of(food, ore, fuel);

        final List<String> bound = new ArrayList<>();
        tracker.initialize(all, c -> bound.add(c.id), c -> c.tempModTicksRemaining > 0);

        assertTrue(tracker.isInitializedFor(all));
        assertFalse(tracker.isInitializedFor(List.of(food, ore)));
        assertFalse(tracker.isInitializedFor(List.of(new FakeCommodity("food", 0), ore, fuel)));
        assertEquals(List.of("food", "ore", "fuel"), bound);
        assertEquals(1, tracker.activeCount());

        // 第 1 次推进：仅 food 推进且剩余 1 tick，继续保留
        tracker.advanceActive(c -> {
            c.advanceCalls++;
            if (c.tempModTicksRemaining > 0) {
                c.tempModTicksRemaining--;
            }
        }, c -> c.tempModTicksRemaining > 0);
        assertEquals(1, food.advanceCalls);
        assertEquals(0, ore.advanceCalls);
        assertEquals(1, tracker.activeCount());

        // 第 2 次推进：food 到期归零并自动移出活跃集
        tracker.advanceActive(c -> {
            c.advanceCalls++;
            if (c.tempModTicksRemaining > 0) {
                c.tempModTicksRemaining--;
            }
        }, c -> c.tempModTicksRemaining > 0);
        assertEquals(2, food.advanceCalls);
        assertTrue(tracker.isEmpty());

        // 第 3 次推进：全空快速跳过
        tracker.advanceActive(c -> c.advanceCalls++, c -> c.tempModTicksRemaining > 0);
        assertEquals(2, food.advanceCalls);

        // 外部写入事件重新激活 fuel
        fuel.tempModTicksRemaining = 1;
        tracker.markActive(fuel);
        assertEquals(1, tracker.activeCount());

        tracker.advanceActive(c -> {
            c.advanceCalls++;
            c.tempModTicksRemaining--;
        }, c -> c.tempModTicksRemaining > 0);
        assertEquals(1, fuel.advanceCalls);
        assertTrue(tracker.isEmpty());
    }

}
