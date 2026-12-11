package github.kasuminova.ssoptimizer.common.render.queue;

import github.kasuminova.ssoptimizer.common.render.runtime.RenderThreadMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RenderQueueSequenceTest {

    private RenderQueueImpl queue;

    @AfterEach
    void tearDown() {
        if (queue != null) {
            queue.shutdown();
        }
        RenderThreadMode.resetLoadingFinishedForTesting();
    }

    @Test
    void noSubmissionReportsMinusOne() {
        queue = new RenderQueueImpl();
        assertEquals(-1, queue.lastSubmittedSequence(), "无提交时已提交帧序号为 -1");
    }

    @Test
    void submittedSequenceAdvancesMonotonicallyAcrossFrames() {
        queue = new RenderQueueImpl();
        List<String> events = new CopyOnWriteArrayList<>();

        queue.submit(() -> events.add("cmd-0"));
        queue.swapFrames();
        assertEquals(0, queue.lastSubmittedSequence(), "提交帧 0 后已提交序号为 0");

        queue.submit(() -> events.add("cmd-1"));
        queue.swapFramesAndSync();
        assertEquals(1, queue.lastSubmittedSequence());

        queue.swapFramesAndSync();
        assertEquals(2, queue.lastSubmittedSequence());
        assertEquals(List.of("cmd-0", "cmd-1"), events);
    }
}
