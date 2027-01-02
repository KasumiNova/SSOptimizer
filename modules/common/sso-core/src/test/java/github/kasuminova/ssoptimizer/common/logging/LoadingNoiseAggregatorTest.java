package github.kasuminova.ssoptimizer.common.logging;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoadingNoiseAggregatorTest {

    @Test
    void aggregatesMatchedMessagesAndPreservesBoundedRingOrder() {
        final List<String> flushed = new ArrayList<>();
        final LoadingNoiseAggregator aggregator = new LoadingNoiseAggregator(flushed::add, 3, () -> true);

        assertTrue(aggregator.decideSuppress("com.fs.starfarer.loading.LoadingUtils", "Loading JSON from [a.json]"));
        assertTrue(aggregator.decideSuppress("com.fs.starfarer.loading.LoadingUtils", "Loading JSON from [b.json]"));
        assertTrue(aggregator.decideSuppress("com.fs.starfarer.loading.LoadingUtils", "Loading JSON from [c.json]"));
        assertTrue(aggregator.decideSuppress("com.fs.starfarer.loading.LoadingUtils", "Loading JSON from [d.json]"));
        assertFalse(aggregator.decideSuppress("com.fs.starfarer.loading.SpecStore", "Loading player faction"));

        aggregator.flush();
        assertEquals(List.of("[SSOptimizer] Loaded 4 JSON files"), flushed);

        final List<String> recent = aggregator.drainCurrentThreadRecent();
        assertEquals(List.of(
                "LoadingUtils: Loading JSON from [b.json]",
                "LoadingUtils: Loading JSON from [c.json]",
                "LoadingUtils: Loading JSON from [d.json]"
        ), recent);
        assertTrue(aggregator.drainCurrentThreadRecent().isEmpty());
    }

    @Test
    void isolatesRecentBuffersAcrossThreadsAndRespectsRetentionFlag() throws InterruptedException {
        final boolean[] retain = {true};
        final LoadingNoiseAggregator aggregator = new LoadingNoiseAggregator(ignored -> {}, 4, () -> retain[0]);

        aggregator.decideSuppress("com.fs.starfarer.loading.LoadingUtils", "Loading JSON from [main.json]");
        final AtomicReference<List<String>> workerDrained = new AtomicReference<>();
        final Thread worker = new Thread(() -> {
            aggregator.decideSuppress("com.fs.starfarer.loading.LoadingUtils", "Loading CSV data from [worker.csv]");
            workerDrained.set(aggregator.drainCurrentThreadRecent());
        });
        worker.start();
        worker.join();

        assertEquals(List.of("LoadingUtils: Loading CSV data from [worker.csv]"), workerDrained.get());
        assertEquals(List.of("LoadingUtils: Loading JSON from [main.json]"), aggregator.drainCurrentThreadRecent());

        retain[0] = false;
        assertTrue(aggregator.decideSuppress("com.fs.starfarer.loading.LoadingUtils", "Loading JSON from [ignored.json]"));
        assertTrue(aggregator.drainCurrentThreadRecent().isEmpty());
    }

}
