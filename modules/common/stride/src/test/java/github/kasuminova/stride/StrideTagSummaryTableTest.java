package github.kasuminova.stride;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StrideTagSummaryTableTest {

    private record Bucket(int batchCount, long totalTasks, long totalDurationNs, long maxDurationNs, int smallBatchCount) {
    }

    @Test
    void aggregatesByTagAndClearsAfterDrain() {
        final StrideTagSummaryTable table = new StrideTagSummaryTable();
        assertFalse(table.record("combat.ai", 3, 12_000L));
        assertFalse(table.record(new String("combat.ai"), 10, 45_000L));
        assertFalse(table.record(null, 2, -5L));
        assertFalse(table.record("", 4, 8_000L));

        final Map<String, Bucket> drained = new HashMap<>();
        final int buckets = table.drain((tag, count, tasks, dur, max, small) -> drained.put(tag, new Bucket(count, tasks, dur, max, small)));

        assertEquals(2, buckets);
        assertEquals(new Bucket(2, 13L, 57_000L, 45_000L, 1), drained.get("combat.ai"));
        assertEquals(new Bucket(2, 6L, 8_000L, 8_000L, 2), drained.get(JobScheduler.UNTAGGED));

        assertEquals(0, table.drain((tag, count, tasks, dur, max, small) -> {
            throw new AssertionError("second drain must be empty");
        }));
    }

    @Test
    void capsDistinctTagsWithOverflowBucket() {
        final StrideTagSummaryTable table = new StrideTagSummaryTable();
        for (int i = 0; i < StrideTagSummaryTable.MAX_TAGS + 10; i++) {
            table.record("tag-" + i, 8, 1_000L);
        }

        final Map<String, Bucket> drained = new HashMap<>();
        final int buckets = table.drain((tag, count, tasks, dur, max, small) -> drained.put(tag, new Bucket(count, tasks, dur, max, small)));

        assertEquals(StrideTagSummaryTable.MAX_TAGS, buckets);
        final Bucket overflow = drained.get(StrideTagSummaryTable.OVERFLOW_TAG);
        assertNotNull(overflow);
        assertEquals(11, overflow.batchCount());
        assertEquals(88L, overflow.totalTasks());
        assertEquals(11_000L, overflow.totalDurationNs());
    }

    @Test
    void triggersAutoFlushThreshold() {
        final StrideTagSummaryTable table = new StrideTagSummaryTable();
        boolean triggered = false;
        for (int i = 0; i < StrideTagSummaryTable.AUTO_FLUSH_BATCH_THRESHOLD - 1; i++) {
            assertFalse(table.record("render.particle.pack", 16, 100L));
        }
        triggered = table.record("render.particle.pack", 16, 100L);
        assertTrue(triggered);
    }

}
